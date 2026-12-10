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

import os
import sys
import types
import unittest
from pathlib import Path
from unittest import mock

_SERVERS_DIR = Path(__file__).resolve().parent
if str(_SERVERS_DIR) not in sys.path:
    sys.path.insert(0, str(_SERVERS_DIR))

import server_config


class ServerConfigTest(unittest.TestCase):

    def setUp(self):
        self.args = types.SimpleNamespace(dist_dir="/tmp/dist")

    def test_windows_skips_sccache_and_runs_find_ps_on_exit(self):
        with (
            mock.patch.object(server_config.platform, "system", return_value="Windows"),
            mock.patch.object(
                server_config.shutil,
                "which",
                return_value=r"C:\prebuilts\sccache.exe",
            ) as mock_which,
            mock.patch.object(server_config, "disable_debug_policy") as mock_disable,
            mock.patch.object(server_config, "run") as mock_run,
            mock.patch.dict(os.environ, {}, clear=True),
        ):
            with server_config.ServerConfig(presubmit=True, args=self.args) as cfg:
                self.assertIsNone(cfg.sccache)
                mock_which.assert_not_called()
                mock_disable.assert_called_once()
                mock_run.assert_not_called()
                for key in cfg.get_env():
                    self.assertFalse(
                        key.startswith("SCCACHE_"),
                        f"Unexpected sccache env var on Windows: {key}",
                    )

            mock_run.assert_called_once()
            cmd = mock_run.call_args.args[0]
            self.assertEqual(cmd[0], sys.executable)
            self.assertTrue(cmd[1].endswith("find_ps.py"))
            self.assertEqual(
                cmd[2:],
                [
                    "--target-dir",
                    "/tmp/dist",
                    os.path.join(server_config.AOSP_ROOT, "prebuilts"),
                ],
            )

    def test_windows_exit_skips_sccache_even_if_sccache_set(self):
        with (
            mock.patch.object(server_config.platform, "system", return_value="Windows"),
            mock.patch.object(server_config, "disable_debug_policy"),
            mock.patch.object(server_config, "run") as mock_run,
            mock.patch.dict(os.environ, {}, clear=True),
        ):
            cfg = server_config.ServerConfig(presubmit=True, args=self.args)
            cfg.sccache = r"C:\prebuilts\sccache.exe"
            cfg.__exit__(None, None, None)

            mock_run.assert_called_once()
            self.assertNotIn("--stop-server", mock_run.call_args.args[0])

    def test_linux_sets_bounded_idle_timeout_and_manages_sccache(self):
        sccache_bin = "/aosp/prebuilts/android-emulator-build/common/sccache/linux-x86_64/sccache"
        with (
            mock.patch.object(server_config.platform, "system", return_value="Linux"),
            mock.patch.object(
                server_config.shutil, "which", return_value=sccache_bin
            ),
            mock.patch.object(
                server_config.ServerConfig, "_ServerConfig__in_gce", return_value=True
            ),
            mock.patch.object(server_config, "run") as mock_run,
            mock.patch.dict(os.environ, {}, clear=True),
        ):
            with server_config.ServerConfig(presubmit=True, args=self.args) as cfg:
                self.assertEqual(cfg.sccache, sccache_bin)
                env = cfg.get_env()
                self.assertEqual(
                    env["SCCACHE_IDLE_TIMEOUT"],
                    server_config.ServerConfig.SCCACHE_IDLE_TIMEOUT_SECONDS,
                )
                self.assertGreater(int(env["SCCACHE_IDLE_TIMEOUT"]), 0)
                self.assertEqual(env["SCCACHE_GCS_BUCKET"], "emu-dev-sccache")
                self.assertEqual(
                    env["SCCACHE_ERROR_LOG"], os.path.join("/tmp/dist", "sccache.log")
                )
                self.assertEqual(
                    [call.args[0] for call in mock_run.call_args_list],
                    [
                        [sccache_bin, "--stop-server"],
                        [sccache_bin, "--start-server"],
                    ],
                )

            self.assertEqual(
                [call.args[0] for call in mock_run.call_args_list],
                [
                    [sccache_bin, "--stop-server"],
                    [sccache_bin, "--start-server"],
                    [sccache_bin, "--stop-server"],
                ],
            )

    def test_darwin_uses_redis_and_bounded_idle_timeout(self):
        sccache_bin = "/aosp/prebuilts/android-emulator-build/common/sccache/darwin-x86_64/sccache"
        with (
            mock.patch.object(server_config.platform, "system", return_value="Darwin"),
            mock.patch.object(
                server_config.shutil, "which", return_value=sccache_bin
            ),
            mock.patch.object(
                server_config.ServerConfig, "_ServerConfig__in_gce", return_value=False
            ),
            mock.patch.object(
                server_config.ServerConfig,
                "_ServerConfig__can_use_redis",
                return_value=True,
            ),
            mock.patch.object(server_config, "run") as mock_run,
            mock.patch.dict(os.environ, {}, clear=True),
        ):
            with server_config.ServerConfig(presubmit=False, args=self.args) as cfg:
                env = cfg.get_env()
                self.assertEqual(
                    env["SCCACHE_IDLE_TIMEOUT"],
                    server_config.ServerConfig.SCCACHE_IDLE_TIMEOUT_SECONDS,
                )
                self.assertIn("SCCACHE_REDIS", env)

            self.assertEqual(
                [call.args[0] for call in mock_run.call_args_list],
                [
                    [sccache_bin, "--stop-server"],
                    [sccache_bin, "--start-server"],
                    [sccache_bin, "--stop-server"],
                ],
            )

    def test_non_windows_without_sccache_binary_skips_server_calls(self):
        with (
            mock.patch.object(server_config.platform, "system", return_value="Linux"),
            mock.patch.object(server_config.shutil, "which", return_value=None),
            mock.patch.object(
                server_config.ServerConfig, "_ServerConfig__in_gce", return_value=False
            ),
            mock.patch.object(
                server_config.ServerConfig,
                "_ServerConfig__can_use_redis",
                return_value=False,
            ),
            mock.patch.object(server_config, "run") as mock_run,
            mock.patch.dict(os.environ, {}, clear=True),
        ):
            with server_config.ServerConfig(presubmit=True, args=self.args) as cfg:
                self.assertIsNone(cfg.sccache)
            mock_run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
