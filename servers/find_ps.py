"""
A utility script to find and kill processes whose executable, open file handles,
or current working directory are inside a specified directory or any of its
subdirectories.

This script is designed to solve issues where builds or other processes fail because
files or directories are locked by other processes.

The script operates in two modes:
1. Setup and Run Mode (default):
   - Creates a temporary virtual environment.
   - Installs the 'psutil' dependency from a local repository.
   - Re-launches itself within the virtual environment to execute the process killing logic.
   This mode ensures that the script has the necessary dependencies without polluting
   the global Python environment.

2. Run Mode (--run flag):
   - This mode is intended to be called from the setup and run mode.
   - It directly executes the logic to find and kill processes.
"""
import os
import sys
import subprocess
import tempfile
from pathlib import Path
from typing import List, Optional


def setup_and_run(target_dirs: List[str]) -> None:
    """
    Sets up a virtual environment, installs dependencies, and runs the main logic.

    This function creates a temporary virtual environment, installs the 'psutil'
    library from a local repository, and then re-launches this script within that
    environment to perform the actual process scanning and killing.

    This two-step process ensures that the script runs with the necessary
    dependencies without requiring them to be installed globally.

    Args:
        target_dirs: A list of directory paths to scan for process handles.
    """
    # Create a virtual environment in a temporary directory
    with tempfile.TemporaryDirectory() as venv_dir_str:
        venv_dir = Path(venv_dir_str)
        print(f"Creating virtual environment in {venv_dir}...")
        subprocess.check_call([sys.executable, "-m", "venv", str(venv_dir)])

        # Determine executable paths based on platform
        if sys.platform == "win32":
            pip_executable = venv_dir / "Scripts" / "pip.exe"
            python_executable = venv_dir / "Scripts" / "python.exe"
        else:
            pip_executable = venv_dir / "bin" / "pip"
            python_executable = venv_dir / "bin" / "python"

        # Install psutil from the local repository. This is necessary because this
        # script might be run in an environment where psutil is not installed.
        repo_path = (
            Path(__file__).parent.parent.parent.parent
            / "external"
            / "adt-infra"
            / "devpi"
            / "repo"
            / "simple"
        ).resolve()
        print(f"Installing psutil from {repo_path}...")
        subprocess.check_call(
            [str(pip_executable), "install", f"--find-links={repo_path}", "psutil"]
        )

        # Run the main logic in the virtual environment
        print(f"Re-running script to kill processes related to: {target_dirs}")
        cmd = [str(python_executable), __file__, "--target-dir", *target_dirs, "--run"]
        subprocess.check_call(cmd)


def _matching_target_dir(
    raw_path: Optional[str], target_dirs: List[Path]
) -> Optional[Path]:
    """Returns the target directory containing raw_path, or None."""
    if not raw_path:
        return None
    try:
        path = Path(raw_path)
    except (OSError, ValueError):
        return None
    if not path.is_absolute():
        return None
    try:
        path = path.resolve()
    except (OSError, ValueError):
        pass
    for target_dir in target_dirs:
        if path == target_dir or target_dir in path.parents:
            return target_dir
    return None


def _collect_protected_pids(psutil_mod) -> set:
    """Returns current, parent, and reachable ancestor PIDs."""
    current_pid = os.getpid()
    protected_pids = {current_pid, os.getppid()}
    seen = {current_pid}
    try:
        proc = psutil_mod.Process()
    except (
        AttributeError,
        psutil_mod.NoSuchProcess,
        psutil_mod.AccessDenied,
        OSError,
    ):
        return protected_pids

    while True:
        try:
            parent = proc.parent()
        except (
            AttributeError,
            psutil_mod.NoSuchProcess,
            psutil_mod.AccessDenied,
            OSError,
        ):
            break
        if parent is None:
            break
        parent_pid = parent.pid
        if parent_pid in seen:
            break
        seen.add(parent_pid)
        protected_pids.add(parent_pid)
        proc = parent

    return protected_pids


def _match_process_reason(
    proc, target_dirs: List[Path], psutil_mod
) -> Optional[str]:
    """Returns a match reason if proc uses target_dirs, else None."""
    try:
        exe = proc.exe()
    except (psutil_mod.AccessDenied, OSError, ValueError):
        exe = None
    target_dir = _matching_target_dir(exe, target_dirs)
    if target_dir is not None:
        return f"with executable: {exe} in {target_dir}"

    try:
        cwd = proc.cwd()
    except (psutil_mod.AccessDenied, OSError, ValueError):
        cwd = None
    target_dir = _matching_target_dir(cwd, target_dirs)
    if target_dir is not None:
        return f"with CWD: {cwd} in {target_dir}"

    try:
        open_files = proc.open_files()
    except (psutil_mod.AccessDenied, OSError, ValueError):
        open_files = ()
    for file in open_files:
        target_dir = _matching_target_dir(file.path, target_dirs)
        if target_dir is not None:
            return f"holding handle on {file.path}"

    return None


def _kill_process(proc, reason: str, psutil_mod) -> None:
    """Logs and terminates proc, surfacing AccessDenied failures in logs."""
    name = proc.name()
    print(f"Killing process {name} ({proc.pid}) {reason}")
    try:
        proc.kill()
    except psutil_mod.AccessDenied as err:
        print(f"Failed to kill process {name} ({proc.pid}): {err}")


def _inspect_and_kill_process(
    proc, protected_pids: set, target_dirs: List[Path], psutil_mod
) -> None:
    """Inspects a single process and terminates it if it matches target_dirs."""
    try:
        if proc.pid in protected_pids or not proc.is_running():
            return
        reason = _match_process_reason(proc, target_dirs, psutil_mod)
        if reason is not None:
            _kill_process(proc, reason, psutil_mod)
    except (psutil_mod.NoSuchProcess, psutil_mod.AccessDenied):
        # NoSuchProcess is raised if the process terminates during
        # inspection; AccessDenied is raised if we cannot inspect it.
        return


def find_and_kill_processes(target_dir_strs: List[str]) -> None:
    """
    Finds and kills all processes whose executable, current working directory,
    or open file handles are within any of the given directories or their
    subdirectories.

    It iterates through all running processes and checks three conditions:
    1. If the process's executable path is within any of the target directories.
    2. If the process's current working directory is within any of the target directories.
    3. If the process has any file open that is within any of the target directories.

    If any condition is met, the process is terminated.

    Args:
        target_dir_strs: A list of directory paths to scan.
    """
    import psutil

    target_dirs = [Path(d).resolve() for d in target_dir_strs]
    protected_pids = _collect_protected_pids(psutil)

    for proc in psutil.process_iter(["pid", "name"]):
        _inspect_and_kill_process(proc, protected_pids, target_dirs, psutil)


def main():
    """
    Parses command-line arguments and orchestrates the script's execution flow.

    If the '--run' flag is present, it proceeds to find and kill processes.
    Otherwise, it initiates the setup process which creates a virtual
    environment and re-launches the script.
    """
    import argparse

    parser = argparse.ArgumentParser(
        description="Find and kill processes holding locks in specified directories."
    )
    parser.add_argument(
        "--target-dir",
        required=True,
        action="extend",
        nargs="+",
        help="One or more directories to scan for open handles.",
    )
    parser.add_argument(
        "--run",
        action="store_true",
        help="Internal flag to indicate that the script is running in the virtual environment.",
    )
    args = parser.parse_args()

    if args.run:
        # This branch is executed inside the virtual environment
        find_and_kill_processes(args.target_dir)
    else:
        # This is the entry point when run directly
        print("Starting setup and run process...")
        setup_and_run(args.target_dir)


if __name__ == "__main__":
    main()