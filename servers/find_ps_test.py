# Copyright 2026 - The Android Open Source Project
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

import contextlib
import io
import os
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest import mock

_SERVERS_DIR = Path(__file__).resolve().parent
if str(_SERVERS_DIR) not in sys.path:
    sys.path.insert(0, str(_SERVERS_DIR))

import find_ps


class _FakeNoSuchProcess(Exception):

    def __init__(self, pid=None, name=None):
        super().__init__(f"no such process {pid} ({name})")
        self.pid = pid
        self.name = name


class _FakeAccessDenied(Exception):
    pass


class _FakeProcess:

    def __init__(
        self,
        pid,
        name,
        *,
        running=True,
        exe="",
        cwd="/",
        open_files=(),
        exe_error=None,
        cwd_error=None,
        open_files_error=None,
        kill_error=None,
    ):
        self.pid = pid
        self._name = name
        self._running = running
        self._exe = exe
        self._cwd = cwd
        self._open_files = open_files
        self._exe_error = exe_error
        self._cwd_error = cwd_error
        self._open_files_error = open_files_error
        self._kill_error = kill_error
        self.kill_count = 0

    def name(self):
        return self._name

    def is_running(self):
        return self._running

    def exe(self):
        if self._exe_error is not None:
            raise self._exe_error
        return self._exe

    def cwd(self):
        if self._cwd_error is not None:
            raise self._cwd_error
        return self._cwd

    def open_files(self):
        if self._open_files_error is not None:
            raise self._open_files_error
        return [types.SimpleNamespace(path=p) for p in self._open_files]

    def kill(self):
        if self._kill_error is not None:
            raise self._kill_error
        self.kill_count += 1


class _FakeAncestorNode:

    def __init__(self, pid, parent_node=None, parent_error=None):
        self.pid = pid
        self._parent_node = parent_node
        self._parent_error = parent_error

    def parent(self):
        if self._parent_error is not None:
            raise self._parent_error
        return self._parent_node


def _fake_psutil(procs, ancestor_chain=None):
    if ancestor_chain is None:
        root_node = _FakeAncestorNode(os.getpid())
    else:
        root_node = ancestor_chain

    return types.SimpleNamespace(
        NoSuchProcess=_FakeNoSuchProcess,
        AccessDenied=_FakeAccessDenied,
        Process=lambda: root_node,
        process_iter=lambda attrs=None: list(procs),
    )


class FindPsTest(unittest.TestCase):

    def test_setup_and_run_passes_all_target_dirs_under_single_flag(self):
        calls = []

        def fake_check_call(cmd):
            calls.append(cmd)

        with mock.patch.object(
            find_ps.subprocess, "check_call", side_effect=fake_check_call
        ):
            find_ps.setup_and_run(["/build/dist", "/build/prebuilts"])

        self.assertEqual(len(calls), 3)
        rerun_cmd = calls[2]
        self.assertEqual(rerun_cmd[1], find_ps.__file__)
        self.assertEqual(
            rerun_cmd[2:],
            ["--target-dir", "/build/dist", "/build/prebuilts", "--run"],
        )

        # Verify the re-launched command parses back to both target directories.
        with (
            mock.patch.object(sys, "argv", ["find_ps.py"] + rerun_cmd[2:]),
            mock.patch.object(find_ps, "find_and_kill_processes") as mock_kill,
        ):
            find_ps.main()
        mock_kill.assert_called_once_with(["/build/dist", "/build/prebuilts"])

    def test_main_accepts_repeated_target_dir_flags(self):
        with (
            mock.patch.object(
                sys,
                "argv",
                [
                    "find_ps.py",
                    "--target-dir",
                    "/build/dist",
                    "--target-dir",
                    "/build/prebuilts",
                    "--run",
                ],
            ),
            mock.patch.object(find_ps, "find_and_kill_processes") as mock_kill,
        ):
            find_ps.main()
        mock_kill.assert_called_once_with(["/build/dist", "/build/prebuilts"])

    def test_kills_process_matched_by_exe_cwd_and_open_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            dist_dir = root / "dist"
            prebuilts_dir = root / "prebuilts"
            sibling_dir = root / "prebuilts_other"
            outside_dir = root / "outside"
            for d in (dist_dir, prebuilts_dir, sibling_dir, outside_dir):
                d.mkdir()

            sccache_exe = (
                prebuilts_dir
                / "android-emulator-build"
                / "common"
                / "sccache"
                / "sccache.exe"
            )
            sccache_proc = _FakeProcess(
                10001,
                "sccache.exe",
                exe=str(sccache_exe),
                cwd=str(outside_dir),
                open_files=(),
            )
            cwd_sub_proc = _FakeProcess(
                10002,
                "cmd.exe",
                exe="/usr/bin/cmd",
                cwd=str(dist_dir / "sub"),
                open_files=(),
            )
            cwd_exact_proc = _FakeProcess(
                10003,
                "shell.exe",
                exe="/usr/bin/sh",
                cwd=str(dist_dir),
                open_files=(),
            )
            handle_proc = _FakeProcess(
                10004,
                "java.exe",
                exe="/usr/bin/java",
                cwd=str(outside_dir),
                open_files=("[eventpoll]", str(dist_dir / "sccache.log")),
            )
            prefix_trap_proc = _FakeProcess(
                10005,
                "unrelated.exe",
                exe=str(sibling_dir / "tool.exe"),
                cwd=str(sibling_dir),
                open_files=(str(sibling_dir / "file.txt"),),
            )
            empty_exe_proc = _FakeProcess(
                10006,
                "kernel",
                exe="",
                cwd=str(outside_dir),
                open_files=(),
            )
            stopped_proc = _FakeProcess(
                10007,
                "exited.exe",
                running=False,
                exe=str(sccache_exe),
                cwd=str(dist_dir),
            )

            fake_mod = _fake_psutil(
                [
                    sccache_proc,
                    cwd_sub_proc,
                    cwd_exact_proc,
                    handle_proc,
                    prefix_trap_proc,
                    empty_exe_proc,
                    stopped_proc,
                ]
            )
            with mock.patch.dict(sys.modules, {"psutil": fake_mod}):
                find_ps.find_and_kill_processes([str(dist_dir), str(prebuilts_dir)])

            self.assertEqual(sccache_proc.kill_count, 1)
            self.assertEqual(cwd_sub_proc.kill_count, 1)
            self.assertEqual(cwd_exact_proc.kill_count, 1)
            self.assertEqual(handle_proc.kill_count, 1)
            self.assertEqual(prefix_trap_proc.kill_count, 0)
            self.assertEqual(empty_exe_proc.kill_count, 0)
            self.assertEqual(stopped_proc.kill_count, 0)

    def test_non_absolute_paths_do_not_match_when_cwd_is_target_dir(self):
        with tempfile.TemporaryDirectory() as tmp:
            dist_dir = (Path(tmp) / "dist").resolve()
            dist_dir.mkdir()

            proc = _FakeProcess(
                10008,
                "relative.exe",
                exe="relative/sccache.exe",
                cwd="relative/subdir",
                open_files=("relative.log", "[eventpoll]"),
            )
            fake_mod = _fake_psutil([proc])
            prev_cwd = os.getcwd()
            try:
                os.chdir(dist_dir)
                with mock.patch.dict(sys.modules, {"psutil": fake_mod}):
                    find_ps.find_and_kill_processes([str(dist_dir)])
            finally:
                os.chdir(prev_cwd)

            self.assertEqual(proc.kill_count, 0)

    def test_matches_non_ascii_utf8_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            utf8_dir = root / "dist_täst_中文_🚀"
            outside_dir = root / "outside"
            utf8_dir.mkdir()
            outside_dir.mkdir()

            exe_proc = _FakeProcess(
                10009,
                "sccache_中文.exe",
                exe=str(utf8_dir / "bin_ä" / "sccache_🚀.exe"),
                cwd=str(outside_dir),
            )
            file_proc = _FakeProcess(
                10011,
                "logger.exe",
                exe="/usr/bin/logger",
                cwd=str(outside_dir),
                open_files=(str(utf8_dir / "über_日志_🔥.log"),),
            )
            fake_mod = _fake_psutil([exe_proc, file_proc])
            with mock.patch.dict(sys.modules, {"psutil": fake_mod}):
                find_ps.find_and_kill_processes([str(utf8_dir)])

            self.assertEqual(exe_proc.kill_count, 1)
            self.assertEqual(file_proc.kill_count, 1)

    def test_does_not_double_kill_when_exe_and_open_file_both_match(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            dist_dir = root / "dist"
            prebuilts_dir = root / "prebuilts"
            dist_dir.mkdir()
            prebuilts_dir.mkdir()

            proc = _FakeProcess(
                10010,
                "sccache.exe",
                exe=str(prebuilts_dir / "sccache.exe"),
                cwd=str(prebuilts_dir),
                open_files=(str(dist_dir / "sccache.log"),),
            )
            fake_mod = _fake_psutil([proc])
            with mock.patch.dict(sys.modules, {"psutil": fake_mod}):
                find_ps.find_and_kill_processes([str(dist_dir), str(prebuilts_dir)])

            self.assertEqual(proc.kill_count, 1)

    def test_access_denied_on_exe_or_cwd_falls_through_and_logs_kill_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            dist_dir = root / "dist"
            dist_dir.mkdir()

            cwd_fallback_proc = _FakeProcess(
                10019,
                "cwd_worker.exe",
                exe_error=_FakeAccessDenied("no exe access"),
                cwd=str(dist_dir),
            )
            open_file_proc = _FakeProcess(
                10020,
                "worker.exe",
                exe_error=_FakeAccessDenied("no exe access"),
                cwd_error=_FakeAccessDenied("no cwd access"),
                open_files=(str(dist_dir / "locked.log"),),
            )
            vanished = _FakeProcess(
                10021,
                "gone.exe",
                exe_error=_FakeNoSuchProcess(10021, "gone.exe"),
            )
            unkillable = _FakeProcess(
                10022,
                "elevated.exe",
                exe=str(dist_dir / "elevated.exe"),
                kill_error=_FakeAccessDenied("access is denied"),
            )
            trailing_proc = _FakeProcess(
                10023,
                "after.exe",
                exe=str(dist_dir / "after.exe"),
            )
            fake_mod = _fake_psutil(
                [vanished, cwd_fallback_proc, open_file_proc, unkillable, trailing_proc]
            )
            buf = io.StringIO()
            with (
                mock.patch.dict(sys.modules, {"psutil": fake_mod}),
                contextlib.redirect_stdout(buf),
            ):
                find_ps.find_and_kill_processes([str(dist_dir)])

            self.assertEqual(vanished.kill_count, 0)
            self.assertEqual(cwd_fallback_proc.kill_count, 1)
            self.assertEqual(open_file_proc.kill_count, 1)
            self.assertEqual(unkillable.kill_count, 0)
            self.assertEqual(trailing_proc.kill_count, 1)
            self.assertIn(
                "Failed to kill process elevated.exe (10022): access is denied",
                buf.getvalue(),
            )

    def test_skips_self_and_reachable_ancestors_when_higher_ancestor_denies_access(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            prebuilts_dir = root / "prebuilts"
            prebuilts_dir.mkdir()

            parent_pid = os.getppid()
            grandparent_pid = 999998
            great_grandparent_pid = 999999

            # Walk: self -> parent (os.getppid()) -> grandparent -> great_grandparent
            # -> privileged service manager raises AccessDenied.
            great_grandparent_node = _FakeAncestorNode(
                great_grandparent_pid,
                parent_error=_FakeAccessDenied("service manager access denied"),
            )
            grandparent_node = _FakeAncestorNode(
                grandparent_pid, parent_node=great_grandparent_node
            )
            parent_node = _FakeAncestorNode(parent_pid, parent_node=grandparent_node)
            self_node = _FakeAncestorNode(os.getpid(), parent_node=parent_node)

            self_proc = _FakeProcess(
                os.getpid(),
                "python",
                exe=str(prebuilts_dir / "python"),
                cwd=str(prebuilts_dir),
            )
            parent_proc = _FakeProcess(
                parent_pid,
                "find_ps_outer",
                exe=str(prebuilts_dir / "python"),
                cwd=str(prebuilts_dir),
            )
            grandparent_proc = _FakeProcess(
                grandparent_pid,
                "build_tools",
                exe=str(prebuilts_dir / "python"),
                cwd=str(prebuilts_dir),
            )
            great_grandparent_proc = _FakeProcess(
                great_grandparent_pid,
                "buildbot",
                exe=str(prebuilts_dir / "python"),
                cwd=str(prebuilts_dir),
            )
            unrelated_proc = _FakeProcess(
                10050,
                "sccache.exe",
                exe=str(prebuilts_dir / "sccache.exe"),
            )
            fake_mod = _fake_psutil(
                [
                    self_proc,
                    parent_proc,
                    grandparent_proc,
                    great_grandparent_proc,
                    unrelated_proc,
                ],
                ancestor_chain=self_node,
            )
            with mock.patch.dict(sys.modules, {"psutil": fake_mod}):
                find_ps.find_and_kill_processes([str(prebuilts_dir)])

            self.assertEqual(self_proc.kill_count, 0)
            self.assertEqual(parent_proc.kill_count, 0)
            self.assertEqual(grandparent_proc.kill_count, 0)
            self.assertEqual(great_grandparent_proc.kill_count, 0)
            self.assertEqual(unrelated_proc.kill_count, 1)

    def test_ancestor_walk_breaks_on_cycle(self):
        with tempfile.TemporaryDirectory() as tmp:
            prebuilts_dir = (Path(tmp) / "prebuilts").resolve()
            prebuilts_dir.mkdir()

            parent_node = _FakeAncestorNode(os.getppid())
            grandparent_node = _FakeAncestorNode(888888, parent_node=parent_node)
            parent_node._parent_node = grandparent_node
            self_node = _FakeAncestorNode(os.getpid(), parent_node=parent_node)

            grandparent_proc = _FakeProcess(
                888888, "cyclic_parent", exe=str(prebuilts_dir / "python")
            )
            fake_mod = _fake_psutil([grandparent_proc], ancestor_chain=self_node)
            with mock.patch.dict(sys.modules, {"psutil": fake_mod}):
                find_ps.find_and_kill_processes([str(prebuilts_dir)])

            self.assertEqual(grandparent_proc.kill_count, 0)


if __name__ == "__main__":
    unittest.main()
