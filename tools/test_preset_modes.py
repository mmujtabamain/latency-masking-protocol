#!/usr/bin/env python3
"""Run presets start their clients in the LMP mode asked for (run.sh --<preset> [mode])."""

from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / ".dev" / "scripts"))
import run_preset as presets  # noqa: E402


def test_client_arguments_carry_the_mode_and_window():
    assert presets.client_arguments("adaptive") == ["127.0.0.1", "8080", "--connect", "--mode", "adaptive"]
    args = presets.client_arguments("relay", ["--window", "1", "2", "3", "4"])
    assert args[:5] == ["127.0.0.1", "8080", "--connect", "--mode", "relay"]
    assert args[5:] == ["--window", "1", "2", "3", "4"]


def test_lmp_is_on_by_default_and_unknown_modes_are_refused():
    assert presets.DEFAULT_MODE == "adaptive"
    assert set(presets.LMP_MODES) == {"server", "relay", "mesh", "random", "adaptive"}
    try:
        presets.client_arguments("teleport")
    except ValueError as error:
        assert "teleport" in str(error)
    else:
        raise AssertionError("an unknown mode must be refused")


def test_command_line_accepts_a_mode():
    ok = subprocess.run([sys.executable, str(ROOT / ".dev/scripts/run_preset.py"), "server-1x2", "--mode", "adaptive",
                         "--check"], capture_output=True, text=True)
    assert ok.returncode == 0, ok.stderr
    bad = subprocess.run([sys.executable, str(ROOT / ".dev/scripts/run_preset.py"), "server-1x2", "--mode", "teleport",
                          "--check"], capture_output=True, text=True)
    assert bad.returncode != 0 and "invalid choice" in bad.stderr
    off = subprocess.run([sys.executable, str(ROOT / ".dev/scripts/run_preset.py"), "server-1x2", "--no-lmp", "--check"],
                         capture_output=True, text=True)
    assert off.returncode == 0, off.stderr


def test_run_sh_defaults_to_adaptive_and_maps_no_lmp_to_server():
    script = (ROOT / ".dev/scripts/run.sh").read_text()
    assert "lmp_mode=adaptive" in script
    assert "no-lmp|--no-lmp)" in script and "lmp_mode=server" in script


if __name__ == "__main__":
    tests = [value for name, value in sorted(globals().items()) if name.startswith("test_")]
    for test in tests:
        test()
        print(f"ok {test.__name__}")
    print(f"{len(tests)} passed")
