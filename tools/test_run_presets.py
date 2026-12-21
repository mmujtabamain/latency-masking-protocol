#!/usr/bin/env python3
"""Run every window preset and check placement, connection and cleanup."""

from __future__ import annotations

import argparse
import ctypes
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import time
from typing import Dict, List, Optional, Tuple

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / ".dev" / "scripts"))
import run_preset as presets  # noqa: E402

WINDOWS = sys.platform == "win32"
MACOS = sys.platform == "darwin"
LINUX = sys.platform.startswith("linux")
STATE_ROOT = ROOT / ".tmp" / "presets"

# The platform window manager adds decorations around the content size passed
# to --window. The launcher reserves chrome_height for them; these tolerances
# cover window-manager-specific positioning and rounding.
POSITION_TOLERANCE = 24.0
SIZE_TOLERANCE = 32.0
WORK_AREA_TOLERANCE = 2.0
OVERLAP_TOLERANCE = 1.0
# Windows must keep the same geometry and focus for this long before checking.
SETTLE_SECONDS = 1.2


class PresetFailure(RuntimeError):
    pass


def _tail(path: Path, lines: int = 25) -> str:
    try:
        content = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return ""
    return "\n".join(content[-lines:])


def _log_text(path: str) -> str:
    try:
        return Path(path).read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def _pid_alive(pid: int) -> bool:
    if WINDOWS:
        from ctypes import wintypes

        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel32.OpenProcess.restype = wintypes.HANDLE
        kernel32.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
        kernel32.GetExitCodeProcess.restype = wintypes.BOOL
        kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
        process = kernel32.OpenProcess(0x1000, False, pid)
        if not process:
            return False
        exit_code = wintypes.DWORD()
        try:
            if not kernel32.GetExitCodeProcess(process, ctypes.byref(exit_code)):
                return False
            return exit_code.value == 259  # STILL_ACTIVE
        finally:
            kernel32.CloseHandle(process)
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


def _bash() -> str:
    bash = shutil.which("bash")
    if not bash:
        raise PresetFailure("bash is required to run run.sh")
    return bash


MACOS_WINDOWS_SCRIPT = r"""
ObjC.import('AppKit');
ObjC.import('CoreGraphics');
ObjC.import('Foundation');
var raw = $.CGWindowListCopyWindowInfo(
    $.kCGWindowListOptionOnScreenOnly | $.kCGWindowListExcludeDesktopElements,
    $.kCGNullWindowID
);
var list = ObjC.castRefToObject(raw);
var windows = [];
for (var i = 0; i < list.count; i++) {
    var window = list.objectAtIndex(i);
    if (ObjC.unwrap(window.objectForKey('kCGWindowLayer')) !== 0) continue;
    var alpha = ObjC.unwrap(window.objectForKey('kCGWindowAlpha'));
    if (alpha !== undefined && alpha !== null && alpha <= 0.01) continue;
    var onscreen = ObjC.unwrap(window.objectForKey('kCGWindowIsOnscreen'));
    if (onscreen !== undefined && onscreen !== null && onscreen === 0) continue;
    var bounds = ObjC.deepUnwrap(window.objectForKey('kCGWindowBounds'));
    windows.push({
        pid: ObjC.unwrap(window.objectForKey('kCGWindowOwnerPID')),
        x: bounds.X,
        y: bounds.Y,
        width: bounds.Width,
        height: bounds.Height
    });
}
var front = $.NSWorkspace.sharedWorkspace.frontmostApplication;
var frontmost_pid = front && !front.isNil() ? ObjC.unwrap(front.processIdentifier) : null;
JSON.stringify({ frontmost_pid: frontmost_pid, windows: windows });
"""


def _choose_largest(rects: Dict[int, presets.Rect], pid: int, rect: presets.Rect) -> None:
    previous = rects.get(pid)
    if previous is None or rect.width * rect.height > previous.width * previous.height:
        rects[pid] = rect


def _macos_windows(pids) -> Tuple[Dict[int, presets.Rect], Optional[int]]:
    result = subprocess.run(
        ["osascript", "-l", "JavaScript", "-e", MACOS_WINDOWS_SCRIPT],
        capture_output=True,
        text=True,
        timeout=20,
    )
    if result.returncode != 0:
        raise PresetFailure(f"Could not list macOS windows: {result.stderr.strip()}")
    lines = [line for line in result.stdout.splitlines() if line.strip()]
    if not lines:
        return {}, None
    data = json.loads(lines[-1])
    rects: Dict[int, presets.Rect] = {}
    for item in data["windows"]:
        pid = int(item["pid"])
        if pid not in pids:
            continue
        _choose_largest(
            rects,
            pid,
            presets.Rect(float(item["x"]), float(item["y"]), float(item["width"]), float(item["height"])),
        )
    focused = data.get("frontmost_pid")
    return rects, int(focused) if focused is not None else None


def _windows_windows(pids) -> Tuple[Dict[int, presets.Rect], Optional[int]]:
    from ctypes import wintypes

    presets._enable_windows_dpi_awareness()
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    dwmapi = ctypes.WinDLL("dwmapi", use_last_error=True)

    class RECT(ctypes.Structure):
        _fields_ = [
            ("left", wintypes.LONG),
            ("top", wintypes.LONG),
            ("right", wintypes.LONG),
            ("bottom", wintypes.LONG),
        ]

    enum_proc_type = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
    user32.EnumWindows.argtypes = [enum_proc_type, wintypes.LPARAM]
    user32.EnumWindows.restype = wintypes.BOOL
    user32.IsWindowVisible.argtypes = [wintypes.HWND]
    user32.IsWindowVisible.restype = wintypes.BOOL
    user32.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.DWORD)]
    user32.GetWindowThreadProcessId.restype = wintypes.DWORD
    user32.GetWindowRect.argtypes = [wintypes.HWND, ctypes.POINTER(RECT)]
    user32.GetWindowRect.restype = wintypes.BOOL
    user32.IsIconic.argtypes = [wintypes.HWND]
    user32.IsIconic.restype = wintypes.BOOL
    user32.GetForegroundWindow.restype = wintypes.HWND
    dwmapi.DwmGetWindowAttribute.argtypes = [wintypes.HWND, wintypes.DWORD, ctypes.c_void_p, wintypes.DWORD]
    dwmapi.DwmGetWindowAttribute.restype = ctypes.c_long

    rects: Dict[int, presets.Rect] = {}

    def callback(hwnd, _lparam):
        if not user32.IsWindowVisible(hwnd) or user32.IsIconic(hwnd):
            return True
        pid = wintypes.DWORD()
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        if pid.value not in pids:
            return True
        cloaked = wintypes.DWORD(0)
        # DWMWA_CLOAKED = 14: hidden on another virtual desktop or suspended.
        if dwmapi.DwmGetWindowAttribute(hwnd, 14, ctypes.byref(cloaked), ctypes.sizeof(cloaked)) == 0 and cloaked.value:
            return True
        rect = RECT()
        # DWMWA_EXTENDED_FRAME_BOUNDS = 9: the visible outer frame without the
        # invisible resize border included in GetWindowRect.
        status = dwmapi.DwmGetWindowAttribute(hwnd, 9, ctypes.byref(rect), ctypes.sizeof(rect))
        if status != 0 and not user32.GetWindowRect(hwnd, ctypes.byref(rect)):
            return True
        _choose_largest(
            rects,
            pid.value,
            presets.Rect(
                float(rect.left),
                float(rect.top),
                float(rect.right - rect.left),
                float(rect.bottom - rect.top),
            ),
        )
        return True

    user32.EnumWindows(enum_proc_type(callback), 0)
    focused_pid = None
    foreground = user32.GetForegroundWindow()
    if foreground:
        pid = wintypes.DWORD()
        user32.GetWindowThreadProcessId(foreground, ctypes.byref(pid))
        focused_pid = pid.value or None
    return rects, focused_pid


def _linux_windows(pids, env: Dict[str, str]) -> Tuple[Dict[int, presets.Rect], Optional[int]]:
    rects: Dict[int, presets.Rect] = {}
    for pid in pids:
        search = subprocess.run(
            ["xdotool", "search", "--onlyvisible", "--pid", str(pid)],
            capture_output=True,
            text=True,
            env=env,
            timeout=10,
        )
        if search.returncode != 0:
            continue
        for window_id in [line.strip() for line in search.stdout.splitlines() if line.strip()]:
            state = subprocess.run(
                ["xprop", "-id", window_id, "_NET_WM_STATE"],
                capture_output=True,
                text=True,
                env=env,
                timeout=10,
            )
            if state.returncode == 0 and "_NET_WM_STATE_HIDDEN" in state.stdout:
                continue
            geometry = subprocess.run(
                ["xdotool", "getwindowgeometry", "--shell", window_id],
                capture_output=True,
                text=True,
                env=env,
                timeout=10,
            )
            info = subprocess.run(
                ["xwininfo", "-id", window_id],
                capture_output=True,
                text=True,
                env=env,
                timeout=10,
            )
            # Prefer xwininfo's absolute root coordinates and geometry; this is
            # the same measurement the launcher uses to verify placement.
            abs_x = re.search(r"Absolute upper-left X:\s*(-?\d+)", info.stdout)
            abs_y = re.search(r"Absolute upper-left Y:\s*(-?\d+)", info.stdout)
            win_w = re.search(r"Width:\s*(\d+)", info.stdout)
            win_h = re.search(r"Height:\s*(\d+)", info.stdout)
            if abs_x and abs_y and win_w and win_h:
                x, y, width, height = (
                    int(abs_x.group(1)),
                    int(abs_y.group(1)),
                    int(win_w.group(1)),
                    int(win_h.group(1)),
                )
            else:
                fields = {}
                for line in geometry.stdout.splitlines():
                    if "=" in line:
                        key, value = line.split("=", 1)
                        fields[key.strip()] = value.strip()
                try:
                    x = int(fields["X"])
                    y = int(fields["Y"])
                    width = int(fields["WIDTH"])
                    height = int(fields["HEIGHT"])
                except (KeyError, ValueError):
                    continue
            left = right = top = bottom = 0
            frame = subprocess.run(
                ["xprop", "-id", window_id, "_NET_FRAME_EXTENTS"],
                capture_output=True,
                text=True,
                env=env,
                timeout=10,
            )
            if frame.returncode == 0 and "=" in frame.stdout:
                values = [int(value) for value in re.findall(r"-?\d+", frame.stdout.split("=", 1)[1])]
                if len(values) >= 4:
                    left, right, top, bottom = values[:4]
            _choose_largest(
                rects,
                pid,
                presets.Rect(
                    float(x - left),
                    float(y - top),
                    float(width + left + right),
                    float(height + top + bottom),
                ),
            )

    focused_pid = None
    active = subprocess.run(
        ["xprop", "-root", "-notype", "_NET_ACTIVE_WINDOW"],
        capture_output=True,
        text=True,
        env=env,
        timeout=10,
    )
    match = re.search(r"0x[0-9a-fA-F]+", active.stdout)
    if active.returncode == 0 and match:
        window_prop = subprocess.run(
            ["xprop", "-id", match.group(0), "-notype", "_NET_WM_PID"],
            capture_output=True,
            text=True,
            env=env,
            timeout=10,
        )
        if window_prop.returncode == 0 and "=" in window_prop.stdout:
            values = re.findall(r"\d+", window_prop.stdout.split("=", 1)[1])
            if values:
                focused_pid = int(values[0])
        if focused_pid is None:
            pid_result = subprocess.run(
                ["xdotool", "getwindowpid", match.group(0)],
                capture_output=True,
                text=True,
                env=env,
                timeout=10,
            )
            if pid_result.returncode == 0 and pid_result.stdout.strip().isdigit():
                focused_pid = int(pid_result.stdout.strip())
    return rects, focused_pid


def _physical_windows(pids, desktop: presets.Desktop) -> Tuple[Dict[int, presets.Rect], Optional[int]]:
    if MACOS:
        return _macos_windows(pids)
    if WINDOWS:
        return _windows_windows(pids)
    if LINUX:
        env = os.environ.copy()
        env.update(desktop.env)
        return _linux_windows(pids, env)
    raise PresetFailure(f"Unsupported platform for window checks: {sys.platform}")


def wait_for(
    description: str,
    condition,
    timeout: float,
    process: Optional[subprocess.Popen] = None,
    log_path: Optional[Path] = None,
    context=None,
):
    def extra_text() -> str:
        parts = []
        if context is not None:
            try:
                detail = context()
                if detail:
                    parts.append(str(detail))
            except Exception as error:  # diagnostics must never mask the real failure
                parts.append(f"could not collect wait context: {error}")
        if log_path:
            tail = _tail(log_path)
            if tail:
                parts.append(tail)
        return ("\n" + "\n".join(parts)) if parts else ""

    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = condition()
        if value:
            return value
        if process is not None and process.poll() is not None:
            raise PresetFailure(
                f"Launcher exited with status {process.returncode} while waiting for {description}.{extra_text()}"
            )
        time.sleep(0.15)
    raise PresetFailure(f"Timed out waiting for {description}.{extra_text()}")


def read_state(state_path: Path) -> Optional[dict]:
    try:
        return json.loads(state_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return None


def intervals_overlap(a_start: float, a_size: float, b_start: float, b_size: float) -> float:
    return min(a_start + a_size, b_start + b_size) - max(a_start, b_start)


def verify_layout(
    preset: presets.Preset,
    desktop: presets.Desktop,
    state: dict,
    actual: Dict[int, presets.Rect],
    focused_pid: Optional[int],
) -> dict:
    if desktop.area is None:
        raise PresetFailure("The desktop work area is unavailable; window placement cannot be verified.")
    if not state.get("placed"):
        raise PresetFailure("The launcher did not place the windows.")
    layout = presets.compute_layout(preset, desktop.area, desktop.chrome_height)

    expected_windows: List[Tuple[presets.WindowSlot, int]] = []
    if preset.server_visible:
        server = state.get("server")
        if not server:
            raise PresetFailure("The visible server process is missing from state.json.")
        expected_windows.append((layout.server_slot(), int(server["pid"])))
    clients = state.get("clients", [])
    if len(clients) != preset.client_count:
        raise PresetFailure(f"Expected {preset.client_count} clients, found {len(clients)}.")
    client_slots = layout.client_slots()
    for slot, client in zip(client_slots, clients):
        expected_windows.append((slot, int(client["pid"])))

    missing = [f"{slot.name} (pid {pid})" for slot, pid in expected_windows if pid not in actual]
    if missing:
        raise PresetFailure("No visible window found for: " + ", ".join(missing))
    if len(actual) != len(expected_windows):
        raise PresetFailure(f"Expected {len(expected_windows)} windows, found {len(actual)}.")

    area = layout.work_area
    report_windows = []
    for slot, pid in expected_windows:
        rect = actual[pid]
        expected = slot.outer
        problems = []
        if (
            rect.x < area.x - WORK_AREA_TOLERANCE
            or rect.y < area.y - WORK_AREA_TOLERANCE
            or rect.x + rect.width > area.x + area.width + WORK_AREA_TOLERANCE
            or rect.y + rect.height > area.y + area.height + WORK_AREA_TOLERANCE
        ):
            problems.append(
                f"outside work area ({area.x:.0f},{area.y:.0f} {area.width:.0f}x{area.height:.0f}), "
                f"got ({rect.x:.0f},{rect.y:.0f} {rect.width:.0f}x{rect.height:.0f})"
            )
        if (
            abs(rect.x - expected.x) > POSITION_TOLERANCE
            or abs(rect.y - expected.y) > POSITION_TOLERANCE
            or abs(rect.width - expected.width) > SIZE_TOLERANCE
            or abs(rect.height - expected.height) > SIZE_TOLERANCE
        ):
            problems.append(
                f"expected slot ({expected.x:.0f},{expected.y:.0f} {expected.width:.0f}x{expected.height:.0f}), "
                f"got ({rect.x:.0f},{rect.y:.0f} {rect.width:.0f}x{rect.height:.0f})"
            )
        if slot.kind == "server" and rect.height < layout.cell_height * 1.5:
            problems.append("server window does not span the client rows")
        report_windows.append(
            {
                "name": slot.name,
                "kind": slot.kind,
                "pid": pid,
                "expected_outer": expected.as_dict(),
                "actual_outer": rect.as_dict(),
                "window_request": slot.window_dict(),
                "problems": problems,
            }
        )
        if problems:
            raise PresetFailure(f"{slot.name} window placement: " + "; ".join(problems))

    for index, first in enumerate(expected_windows):
        first_rect = actual[first[1]]
        for second in expected_windows[index + 1:]:
            second_rect = actual[second[1]]
            overlap_x = intervals_overlap(first_rect.x, first_rect.width, second_rect.x, second_rect.width)
            overlap_y = intervals_overlap(first_rect.y, first_rect.height, second_rect.y, second_rect.height)
            if overlap_x > OVERLAP_TOLERANCE and overlap_y > OVERLAP_TOLERANCE:
                raise PresetFailure(
                    f"{first[0].name} and {second[0].name} overlap by {overlap_x:.0f}x{overlap_y:.0f}."
                )

    for client in clients:
        log_text = _log_text(client["log"])
        if "Joined ENet world as player" not in log_text:
            raise PresetFailure(f"{client['name']} did not report joining the server.")

    expected_focus_pid = int(clients[-1]["pid"])
    expected_focus_name = clients[-1]["name"]
    names_by_pid = {pid: slot.name for slot, pid in expected_windows}
    if focused_pid != expected_focus_pid:
        focused_name = names_by_pid.get(focused_pid, f"pid {focused_pid}")
        raise PresetFailure(
            f"Focus check: expected {expected_focus_name} (pid {expected_focus_pid}) to be focused, "
            f"but the focused process is {focused_name}."
        )

    return {
        "work_area": area.as_dict(),
        "cell": [layout.cell_width, layout.cell_height],
        "windows": report_windows,
        "focused": {"name": expected_focus_name, "pid": focused_pid},
    }


def stop_launcher(process: subprocess.Popen, state_dir: Path, log_path: Path) -> int:
    if process.poll() is None:
        (state_dir / "stop").write_text("stop\n", encoding="utf-8")
        try:
            process.wait(timeout=20)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)
            raise PresetFailure(f"Launcher did not stop after cleanup was requested.\n{_tail(log_path)}")
    return process.returncode


def test_preset(preset: presets.Preset) -> dict:
    print(f"\n=== {preset.name}: {preset.description()} ===", flush=True)
    desktop = presets.detect_desktop()
    if desktop.area is None:
        raise PresetFailure(desktop.warning or "The desktop work area is unavailable.")
    if desktop.warning:
        print(f"warning: {desktop.warning}", flush=True)
    presets.compute_layout(preset, desktop.area, desktop.chrome_height)

    state_dir = STATE_ROOT / preset.name
    shutil.rmtree(state_dir, ignore_errors=True)
    state_path = state_dir / "state.json"
    launcher_log = STATE_ROOT / f"{preset.name}-launcher.log"
    launcher_log.parent.mkdir(parents=True, exist_ok=True)
    command = [_bash(), str(ROOT / "run.sh"), f"--{preset.name}"]
    print("$ " + " ".join(command), flush=True)

    with launcher_log.open("wb") as output:
        process = subprocess.Popen(
            command,
            cwd=str(ROOT),
            stdout=output,
            stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW if WINDOWS else 0,
            start_new_session=not WINDOWS,
        )
        pids: List[int] = []
        try:
            state = wait_for(
                f"{preset.name} clients to connect",
                lambda: (lambda value: value if value and value.get("all_connected") and value.get("placed") else None)(read_state(state_path)),
                timeout=150,
                process=process,
                log_path=launcher_log,
            )
            pids = [int(client["pid"]) for client in state["clients"]]
            if preset.server_visible:
                if not state.get("server"):
                    raise PresetFailure("Visible server process missing from state.json.")
                pids.append(int(state["server"]["pid"]))

            expected_focus_pid = int(state["clients"][-1]["pid"])
            stability = {"rects": None, "since": 0.0, "focused": None}

            def settled_windows():
                rects, focused_pid = _physical_windows(set(pids), desktop)
                stability["focused"] = focused_pid
                if len(rects) != len(pids):
                    stability["rects"] = None
                    return None
                now = time.monotonic()
                if stability["rects"] == rects:
                    if now - stability["since"] >= SETTLE_SECONDS and focused_pid == expected_focus_pid:
                        return ((rects, focused_pid), now - stability["since"])
                else:
                    stability["rects"] = rects
                    stability["since"] = now
                return None

            (physical, focused_pid), settled_for = wait_for(
                f"{len(pids)} settled visible windows with {expected_focus_pid} focused",
                settled_windows,
                timeout=30,
                process=process,
                log_path=launcher_log,
                context=lambda: (
                    f"last focus pid: {stability['focused']} (expected {expected_focus_pid}); "
                    f"visible target windows: {len(stability['rects'] or {})}/{len(pids)}"
                ),
            )
            print(
                f"  observed after settling {settled_for:.1f}s: "
                + ", ".join(f"pid {pid} at ({rect.x:.0f},{rect.y:.0f} {rect.width:.0f}x{rect.height:.0f})" for pid, rect in physical.items())
                + f"; focused pid {focused_pid}",
                flush=True,
            )
            scale = desktop.scale or 1.0
            logical = {
                pid: presets.Rect(rect.x / scale, rect.y / scale, rect.width / scale, rect.height / scale)
                for pid, rect in physical.items()
            }
            details = verify_layout(preset, desktop, state, logical, focused_pid)
            details["settled_seconds"] = round(settled_for, 2)
            details["scale"] = desktop.scale
            details["chrome_height"] = desktop.chrome_height
            if process.poll() is not None:
                raise PresetFailure(f"Launcher exited early with status {process.returncode}.")

            (state_dir / "stop").write_text("stop\n", encoding="utf-8")
            try:
                exit_code = process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
                raise PresetFailure("Launcher did not stop after cleanup was requested.")
            if exit_code != 0:
                raise PresetFailure(f"Launcher exited with status {exit_code} after a stop request.\n{_tail(launcher_log)}")

            deadline = time.monotonic() + 6.0
            remaining = [pid for pid in pids if _pid_alive(pid)]
            while remaining and time.monotonic() < deadline:
                time.sleep(0.15)
                remaining = [pid for pid in pids if _pid_alive(pid)]
            if remaining:
                raise PresetFailure("Processes still running after preset shutdown: " + ", ".join(map(str, remaining)))
            print(
                f"PASS {preset.name}: {len(pids)} windows, cell {details['cell'][0]}x{details['cell'][1]}, cleanup complete",
                flush=True,
            )
            return {"preset": preset.name, "status": "passed", **details}
        except Exception:
            if process.poll() is None:
                try:
                    state_dir.mkdir(parents=True, exist_ok=True)
                    (state_dir / "stop").write_text("stop\n", encoding="utf-8")
                    process.wait(timeout=8)
                except Exception:
                    try:
                        process.terminate()
                        process.wait(timeout=5)
                    except Exception:
                        process.kill()
                        process.wait(timeout=5)
            state = read_state(state_path)
            if state:
                for item in [state.get("server")] + list(state.get("clients", [])):
                    if not item:
                        continue
                    pid = int(item["pid"])
                    if _pid_alive(pid):
                        try:
                            os.kill(pid, signal.SIGTERM)
                        except OSError:
                            pass
            raise


def collect_diagnostics(preset_name: str, error: Exception) -> dict:
    state_dir = STATE_ROOT / preset_name
    launcher_log = STATE_ROOT / f"{preset_name}-launcher.log"
    state = read_state(state_dir / "state.json")
    logs: Dict[str, str] = {}
    for log_name in ["server.log"] + [f"client-{index}.log" for index in range(1, 10)]:
        path = state_dir / log_name
        if path.exists():
            logs[log_name] = _tail(path, 20)
    environment = {
        key: os.environ[key]
        for key in ("DISPLAY", "WAYLAND_DISPLAY", "XDG_SESSION_TYPE", "GPUI_X11_SCALE_FACTOR", "GITHUB_ACTIONS")
        if key in os.environ
    }
    return {
        "preset": preset_name,
        "error": str(error) or type(error).__name__,
        "environment": environment,
        "state": state,
        "launcher_log": _tail(launcher_log, 60),
        "process_logs": logs,
    }


def failure_annotation(preset_name: str, message: str, diagnostics: dict) -> str:
    parts = [message]
    state = diagnostics.get("state")
    if state:
        processes = []
        if state.get("server"):
            processes.append(f"server pid {state['server']['pid']}")
        for client in state.get("clients", []):
            processes.append(f"{client['name']} pid {client['pid']}")
        parts.append("processes: " + ", ".join(processes))
    else:
        parts.append("state.json was not written")
    launcher_tail = diagnostics.get("launcher_log", "").strip()
    if launcher_tail:
        parts.append("launcher log tail:\n" + "\n".join(launcher_tail.splitlines()[-10:]))
    for log_name, content in diagnostics.get("process_logs", {}).items():
        tail = content.strip().splitlines()[-4:]
        if tail:
            parts.append(f"{log_name} tail:\n" + "\n".join(tail))
    text = "\n".join(parts)
    if len(text) > 3500:
        text = text[:3500] + "\n... (truncated; see uploaded presets-<platform> artifact)"
    return text


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("presets", nargs="*", help="Preset names to test (default: all)")
    parser.add_argument("--output", type=Path, default=STATE_ROOT / "report.json")
    args = parser.parse_args(argv)

    selected_names = args.presets or list(presets.PRESETS)
    for name in selected_names:
        if name not in presets.PRESETS:
            print(f"Error: Unknown preset '{name}'.", file=sys.stderr)
            return 2

    report = {
        "platform": sys.platform,
        "started_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "results": [],
    }
    try:
        desktop = presets.detect_desktop()
        report["desktop"] = {
            "area": desktop.area.as_dict() if desktop.area else None,
            "chrome_height": desktop.chrome_height,
            "scale": desktop.scale,
            "env": desktop.env,
            "warning": desktop.warning,
        }
    except Exception as error:
        report["desktop"] = {"error": str(error) or type(error).__name__}
    failed = False
    for name in selected_names:
        preset = presets.PRESETS[name]
        try:
            result = test_preset(preset)
            report["results"].append(result)
        except Exception as error:
            failed = True
            message = str(error) or type(error).__name__
            diagnostics = collect_diagnostics(name, error)
            print(f"FAIL {name}: {message}", file=sys.stderr, flush=True)
            print("DIAGNOSTICS:\n" + json.dumps(diagnostics, indent=2), flush=True)
            if os.environ.get("GITHUB_ACTIONS") == "true":
                annotation = failure_annotation(name, message, diagnostics)
                escaped = annotation.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
                print(f"::error title=Preset {name} failed on {sys.platform}::{escaped}", flush=True)
            report["results"].append(
                {"preset": name, "status": "failed", "error": message, "diagnostics": diagnostics}
            )
            break
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"\nReport: {args.output}", flush=True)
    if failed:
        return 1
    print(f"All {len(report['results'])} presets passed.", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
