#!/usr/bin/env python3
"""Build-independent launcher for multi-window run presets."""

import argparse
import ctypes
import json
import math
import os
from dataclasses import dataclass, field
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import time
from typing import Dict, List, Optional, Tuple


DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 8080
# LMP client modes (examples/netplay/src/game/session.c3). LMP is on by default (adaptive); server is plain
# server-only delivery with no previews, which is what no-lmp selects.
LMP_MODES = ("server", "relay", "mesh", "random", "adaptive")
DEFAULT_MODE = "adaptive"


def client_arguments(mode: str, window_args: Optional[List[str]] = None) -> List[str]:
    """Command line for one preset client: connect at once, in the given LMP mode."""
    if mode not in LMP_MODES:
        raise ValueError(f"unknown LMP mode '{mode}'; choose one of {', '.join(LMP_MODES)}")
    return [DEFAULT_HOST, str(DEFAULT_PORT), "--connect", "--mode", mode] + list(window_args or [])
OUTER_MARGIN = 12
WINDOW_GAP = 8
# GPUI requests a client/content size. The window manager adds decorations
# outside that size, so reserve room for them when deriving a grid cell.
WINDOWS_CHROME_HEIGHT = 40.0
LINUX_CHROME_HEIGHT = 32.0
# Give each window a moment to appear and take focus before opening the next.
CLIENT_LAUNCH_SETTLE_SECONDS = 0.15


@dataclass(frozen=True)
class Preset:
    name: str
    server_visible: bool
    client_columns: int
    client_rows: int

    @property
    def client_count(self) -> int:
        return self.client_columns * self.client_rows

    @property
    def columns(self) -> int:
        return self.client_columns + (1 if self.server_visible else 0)

    def description(self) -> str:
        server = "windowed server" if self.server_visible else "headless server"
        clients = f"{self.client_count} clients ({self.client_columns}x{self.client_rows})"
        if self.server_visible:
            return f"{server} in the left column + {clients}"
        return f"{server} + {clients}"


PRESETS: Dict[str, Preset] = {
    preset.name: preset
    for preset in (
        Preset("2x1", False, 2, 1),
        Preset("2x2", False, 2, 2),
        Preset("3x2", False, 3, 2),
        Preset("server-1x2", True, 1, 2),
        Preset("server-2x2", True, 2, 2),
    )
}


@dataclass(frozen=True)
class Rect:
    x: float
    y: float
    width: float
    height: float

    def as_dict(self) -> Dict[str, float]:
        return {
            "x": round(self.x, 3),
            "y": round(self.y, 3),
            "width": round(self.width, 3),
            "height": round(self.height, 3),
        }


@dataclass(frozen=True)
class WindowSlot:
    name: str
    kind: str
    index: int
    # Geometry passed to --window (logical content pixels).
    x: int
    y: int
    width: int
    height: int
    # Intended outer frame rectangle for tests and placement diagnostics.
    outer: Rect

    def window_dict(self) -> Dict[str, int]:
        return {"x": self.x, "y": self.y, "width": self.width, "height": self.height}


@dataclass(frozen=True)
class Layout:
    preset: Preset
    work_area: Rect
    chrome_height: float
    columns: int
    rows: int
    cell_width: int
    cell_height: int
    windows: Tuple[WindowSlot, ...]

    def client_slots(self) -> List[WindowSlot]:
        return [slot for slot in self.windows if slot.kind == "client"]

    def server_slot(self) -> Optional[WindowSlot]:
        for slot in self.windows:
            if slot.kind == "server":
                return slot
        return None


@dataclass
class Desktop:
    area: Optional[Rect]
    chrome_height: float
    env: Dict[str, str] = field(default_factory=dict)
    warning: Optional[str] = None
    # Ratio between native window coordinates and GPUI logical pixels.
    scale: float = 1.0


@dataclass
class ManagedProcess:
    slot: WindowSlot
    proc: subprocess.Popen
    log_path: Path
    native_window: Optional[str] = None


class StopRequested(Exception):
    def __init__(self, signum: int):
        super().__init__(signum)
        self.signum = signum


_stop_signal: Optional[int] = None


def _signal_handler(signum, _frame):
    global _stop_signal
    if _stop_signal is not None:
        return
    _stop_signal = signum
    raise StopRequested(signum)


def install_signal_handlers():
    handled = [signal.SIGINT, signal.SIGTERM]
    if hasattr(signal, "SIGHUP"):
        handled.append(signal.SIGHUP)
    if hasattr(signal, "SIGBREAK"):
        handled.append(signal.SIGBREAK)
    for signum in handled:
        try:
            signal.signal(signum, _signal_handler)
        except (OSError, ValueError):
            pass


# ---------------------------------------------------------------------------
# Layout


def compute_layout(preset: Preset, area: Rect, chrome_height: float) -> Layout:
    columns = preset.columns
    rows = preset.client_rows
    if area.width <= 0 or area.height <= 0:
        raise ValueError("The usable desktop area is empty.")

    def cell_size(margin: int, gap: int) -> Tuple[int, int]:
        width = math.floor((area.width - 2 * margin - (columns - 1) * gap) / columns)
        height = math.floor((area.height - 2 * margin - (rows - 1) * gap) / rows)
        return width, height

    margin, gap = OUTER_MARGIN, WINDOW_GAP
    cell_width, cell_height = cell_size(margin, gap)
    if cell_width < 300 or cell_height < 240:
        margin, gap = 4, 4
        cell_width, cell_height = cell_size(margin, gap)
    if cell_width < 200 or cell_height < 150:
        margin, gap = 0, 0
        cell_width, cell_height = cell_size(margin, gap)
    if cell_width <= 8 or cell_height <= 8:
        raise ValueError(
            f"A {columns}x{rows} grid does not fit in the usable desktop area "
            f"({area.width:.0f}x{area.height:.0f})."
        )

    grid_width = columns * cell_width + (columns - 1) * gap
    grid_height = rows * cell_height + (rows - 1) * gap
    origin_x = round(area.x + (area.width - grid_width) / 2)
    origin_y = round(area.y + (area.height - grid_height) / 2)

    def slot_from_outer(name: str, kind: str, index: int, outer: Rect) -> WindowSlot:
        # Width is preserved; title-bar height is added by the window manager.
        content_height = max(1, round(outer.height - chrome_height))
        return WindowSlot(
            name=name,
            kind=kind,
            index=index,
            x=round(outer.x),
            y=round(outer.y),
            width=max(1, round(outer.width)),
            height=content_height,
            outer=outer,
        )

    windows: List[WindowSlot] = []
    client_column_offset = 0
    if preset.server_visible:
        server_outer = Rect(
            x=origin_x,
            y=origin_y,
            width=cell_width,
            height=grid_height,
        )
        windows.append(slot_from_outer("server", "server", 0, server_outer))
        client_column_offset = 1

    for row in range(rows):
        for column in range(preset.client_columns):
            outer = Rect(
                x=origin_x + (column + client_column_offset) * (cell_width + gap),
                y=origin_y + row * (cell_height + gap),
                width=cell_width,
                height=cell_height,
            )
            index = len([slot for slot in windows if slot.kind == "client"]) + 1
            windows.append(slot_from_outer(f"client-{index}", "client", index, outer))

    return Layout(
        preset=preset,
        work_area=area,
        chrome_height=chrome_height,
        columns=columns,
        rows=rows,
        cell_width=cell_width,
        cell_height=cell_height,
        windows=tuple(windows),
    )


# ---------------------------------------------------------------------------
# Desktop work-area detection (all rectangles use GPUI logical pixels with a
# top-left origin).


def _run(command: List[str], env: Optional[Dict[str, str]] = None, timeout: float = 10.0) -> subprocess.CompletedProcess:
    return subprocess.run(command, capture_output=True, text=True, timeout=timeout, env=env)


MACOS_DESKTOP_SCRIPT = r"""
ObjC.import('AppKit');
var screens = $.NSScreen.screens;
var primary = screens.objectAtIndex(0);
var screen = $.NSScreen.mainScreen;
if (!screen || screen.isNil()) screen = primary;
var frame = screen.frame;
var visible = screen.visibleFrame;
var primaryHeight = primary.frame.size.height;
var top = primaryHeight - (visible.origin.y + visible.size.height);
var probe = $.NSWindow.frameRectForContentRectStyleMask($.NSMakeRect(0, 0, 100, 100), 15);
JSON.stringify({
    x: visible.origin.x,
    y: top,
    width: visible.size.width,
    height: visible.size.height,
    chrome_height: probe.size.height - 100
});
"""


def macos_desktop() -> Desktop:
    result = _run(["osascript", "-l", "JavaScript", "-e", MACOS_DESKTOP_SCRIPT], timeout=20)
    if result.returncode != 0:
        raise RuntimeError(f"Could not read the macOS desktop area: {result.stderr.strip()}")
    lines = [line for line in result.stdout.splitlines() if line.strip()]
    if not lines:
        raise RuntimeError("Could not read the macOS desktop area: empty response.")
    data = json.loads(lines[-1])
    area = Rect(float(data["x"]), float(data["y"]), float(data["width"]), float(data["height"]))
    if area.width <= 0 or area.height <= 0:
        raise RuntimeError("The active macOS screen has no usable area.")
    return Desktop(area, float(data.get("chrome_height", 0.0)))


def _enable_windows_dpi_awareness():
    try:
        user32 = ctypes.WinDLL("user32", use_last_error=True)
        set_context = user32.SetProcessDpiAwarenessContext
        set_context.argtypes = [ctypes.c_void_p]
        set_context.restype = ctypes.c_int
        per_monitor_aware_v2 = ctypes.c_void_p(ctypes.c_ssize_t(-4).value)
        if set_context(per_monitor_aware_v2):
            return
    except Exception:
        pass
    try:
        shcore = ctypes.WinDLL("shcore", use_last_error=True)
        shcore.SetProcessDpiAwareness(2)
    except Exception:
        try:
            ctypes.windll.user32.SetProcessDPIAware()
        except Exception:
            pass


def windows_desktop() -> Desktop:
    _enable_windows_dpi_awareness()
    from ctypes import wintypes

    user32 = ctypes.WinDLL("user32", use_last_error=True)
    shcore = None
    try:
        shcore = ctypes.WinDLL("shcore", use_last_error=True)
    except OSError:
        pass

    class POINT(ctypes.Structure):
        _fields_ = [("x", wintypes.LONG), ("y", wintypes.LONG)]

    class RECT(ctypes.Structure):
        _fields_ = [
            ("left", wintypes.LONG),
            ("top", wintypes.LONG),
            ("right", wintypes.LONG),
            ("bottom", wintypes.LONG),
        ]

    class MONITORINFO(ctypes.Structure):
        _fields_ = [
            ("cbSize", wintypes.DWORD),
            ("rcMonitor", RECT),
            ("rcWork", RECT),
            ("dwFlags", wintypes.DWORD),
        ]

    MONITOR_DEFAULTTONEAREST = 2
    MONITOR_DEFAULTTOPRIMARY = 1

    user32.GetForegroundWindow.restype = wintypes.HWND
    user32.MonitorFromWindow.argtypes = [wintypes.HWND, wintypes.DWORD]
    user32.MonitorFromWindow.restype = wintypes.HANDLE
    user32.MonitorFromPoint.argtypes = [POINT, wintypes.DWORD]
    user32.MonitorFromPoint.restype = wintypes.HANDLE
    user32.GetCursorPos.argtypes = [ctypes.POINTER(POINT)]
    user32.GetCursorPos.restype = wintypes.BOOL
    user32.GetMonitorInfoW.argtypes = [wintypes.HANDLE, ctypes.POINTER(MONITORINFO)]
    user32.GetMonitorInfoW.restype = wintypes.BOOL
    if shcore is not None:
        shcore.GetDpiForMonitor.argtypes = [
            wintypes.HANDLE,
            ctypes.c_int,
            ctypes.POINTER(ctypes.c_uint),
            ctypes.POINTER(ctypes.c_uint),
        ]
        shcore.GetDpiForMonitor.restype = ctypes.c_long

    monitor = None
    hwnd = user32.GetForegroundWindow()
    if hwnd:
        monitor = user32.MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST)
    if not monitor:
        point = POINT()
        if user32.GetCursorPos(ctypes.byref(point)):
            monitor = user32.MonitorFromPoint(point, MONITOR_DEFAULTTONEAREST)
    if not monitor:
        monitor = user32.MonitorFromPoint(POINT(0, 0), MONITOR_DEFAULTTOPRIMARY)
    if not monitor:
        raise RuntimeError("Could not find the active Windows monitor.")

    info = MONITORINFO()
    info.cbSize = ctypes.sizeof(MONITORINFO)
    if not user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
        raise RuntimeError("Could not read the active Windows monitor work area.")

    scale = 1.0
    if shcore is not None:
        dpi_x = ctypes.c_uint(96)
        dpi_y = ctypes.c_uint(96)
        try:
            if shcore.GetDpiForMonitor(monitor, 0, ctypes.byref(dpi_x), ctypes.byref(dpi_y)) == 0 and dpi_x.value > 0:
                scale = dpi_x.value / 96.0
        except OSError:
            pass

    work = info.rcWork
    width = (work.right - work.left) / scale
    height = (work.bottom - work.top) / scale
    if width <= 0 or height <= 0:
        raise RuntimeError("The active Windows monitor has no usable work area.")
    area = Rect(work.left / scale, work.top / scale, width, height)
    return Desktop(area, WINDOWS_CHROME_HEIGHT, scale=scale)


def _x11_parse_workarea(output: str) -> Optional[Rect]:
    desktop = 0
    values: List[int] = []
    for line in output.splitlines():
        match = re.match(r"\s*(_NET_[A-Z_]+)(?:\([^)]*\))?\s*=\s*(.*)", line)
        if not match:
            continue
        numbers = [int(value) for value in re.findall(r"-?\d+", match.group(2))]
        if match.group(1) == "_NET_CURRENT_DESKTOP" and numbers:
            desktop = numbers[0]
        elif match.group(1) == "_NET_WORKAREA":
            values = numbers
    if len(values) < 4:
        return None
    index = min(max(desktop, 0), len(values) // 4 - 1)
    x, y, width, height = values[index * 4:index * 4 + 4]
    if width <= 0 or height <= 0:
        return None
    return Rect(float(x), float(y), float(width), float(height))


def _x11_display_size(env: Dict[str, str]) -> Optional[Rect]:
    if shutil.which("xwininfo"):
        result = _run(["xwininfo", "-root"], env=env)
        if result.returncode == 0:
            width = re.search(r"Width:\s*(\d+)", result.stdout)
            height = re.search(r"Height:\s*(\d+)", result.stdout)
            if width and height:
                return Rect(0.0, 0.0, float(width.group(1)), float(height.group(1)))
    if shutil.which("xdotool"):
        result = _run(["xdotool", "getdisplaygeometry"], env=env)
        if result.returncode == 0:
            parts = result.stdout.split()
            if len(parts) >= 2 and parts[0].isdigit() and parts[1].isdigit():
                return Rect(0.0, 0.0, float(parts[0]), float(parts[1]))
    return None


def _x11_monitors(env: Dict[str, str]) -> List[Tuple[Rect, bool]]:
    if not shutil.which("xrandr"):
        return []
    try:
        result = _run(["xrandr", "--listmonitors"], env=env)
    except (OSError, subprocess.SubprocessError):
        return []
    if result.returncode != 0:
        return []
    monitors: List[Tuple[Rect, bool]] = []
    pattern = re.compile(
        r"^\s*\d+:\s+([+*]*)(\S+)\s+(\d+)/\d+x(\d+)/\d+([+-]\d+)([+-]\d+)\s+\S+"
    )
    for line in result.stdout.splitlines():
        match = pattern.match(line)
        if not match:
            continue
        flags, _name, width, height, x, y = match.groups()
        monitors.append((Rect(float(x), float(y), float(width), float(height)), "*" in flags))
    return monitors


def _x11_active_point(env: Dict[str, str]) -> Optional[Tuple[int, int]]:
    if not shutil.which("xdotool"):
        return None
    if shutil.which("xprop"):
        result = _run(["xprop", "-root", "-notype", "_NET_ACTIVE_WINDOW"], env=env)
        match = re.search(r"0x[0-9a-fA-F]+", result.stdout)
        if result.returncode == 0 and match and int(match.group(0), 16) != 0:
            geometry = _run(["xdotool", "getwindowgeometry", "--shell", match.group(0)], env=env)
            if geometry.returncode == 0:
                fields = {}
                for line in geometry.stdout.splitlines():
                    if "=" in line:
                        key, value = line.split("=", 1)
                        fields[key.strip()] = value.strip()
                try:
                    return (
                        int(fields["X"]) + int(fields["WIDTH"]) // 2,
                        int(fields["Y"]) + int(fields["HEIGHT"]) // 2,
                    )
                except (KeyError, ValueError):
                    pass
    pointer = _run(["xdotool", "getmouselocation", "--shell"], env=env)
    if pointer.returncode == 0:
        fields = {}
        for line in pointer.stdout.splitlines():
            if "=" in line:
                key, value = line.split("=", 1)
                fields[key.strip()] = value.strip()
        try:
            return int(fields["X"]), int(fields["Y"])
        except (KeyError, ValueError):
            pass
    return None


def _x11_physical_workarea(env: Dict[str, str]) -> Rect:
    rect: Optional[Rect] = None
    if shutil.which("xprop"):
        result = _run(["xprop", "-root", "-notype", "_NET_CURRENT_DESKTOP", "_NET_WORKAREA"], env=env)
        if result.returncode == 0:
            rect = _x11_parse_workarea(result.stdout)
    if rect is None:
        rect = _x11_display_size(env)
    if rect is None:
        raise RuntimeError("Could not read the X11 desktop work area (install xprop or x11-utils).")

    monitors = _x11_monitors(env)
    if len(monitors) > 1:
        point = _x11_active_point(env)
        selected: Optional[Rect] = None
        if point is not None:
            px, py = point
            for monitor, _primary in monitors:
                if monitor.x <= px < monitor.x + monitor.width and monitor.y <= py < monitor.y + monitor.height:
                    selected = monitor
                    break
        if selected is None:
            for monitor, primary in monitors:
                if primary:
                    selected = monitor
                    break
        if selected is None:
            selected = monitors[0][0]
        left = max(rect.x, selected.x)
        top = max(rect.y, selected.y)
        right = min(rect.x + rect.width, selected.x + selected.width)
        bottom = min(rect.y + rect.height, selected.y + selected.height)
        if right > left and bottom > top:
            rect = Rect(left, top, right - left, bottom - top)
    return rect


def _x11_scale(env: Dict[str, str]) -> float:
    configured = os.environ.get("GPUI_X11_SCALE_FACTOR", "").strip()
    if configured:
        try:
            value = float(configured)
            if math.isfinite(value) and value > 0:
                return value
        except ValueError:
            pass
    if shutil.which("xrdb"):
        result = _run(["xrdb", "-query"], env=env)
        if result.returncode == 0:
            match = re.search(r"Xft\.dpi:\s*([0-9]+(?:\.[0-9]+)?)", result.stdout)
            if match:
                value = float(match.group(1)) / 96.0
                if math.isfinite(value) and value > 0:
                    return value
    return 1.0


def linux_desktop() -> Desktop:
    display = os.environ.get("DISPLAY", "")
    wayland = os.environ.get("WAYLAND_DISPLAY", "")
    if not display:
        if wayland:
            return Desktop(
                None,
                LINUX_CHROME_HEIGHT,
                {},
                "Wayland does not let applications position top-level windows; "
                "the compositor will place the client windows.",
            )
        raise RuntimeError("No X11 or Wayland display is available (DISPLAY is not set).")

    env = os.environ.copy()
    # GPUI prefers Wayland whenever WAYLAND_DISPLAY is present. Select X11,
    # including XWayland when the desktop provides it, so initial positions work.
    overrides = {"WAYLAND_DISPLAY": ""}
    env.update(overrides)
    scale = _x11_scale(env)
    overrides["GPUI_X11_SCALE_FACTOR"] = f"{scale:g}"
    physical = _x11_physical_workarea(env)
    area = Rect(
        physical.x / scale,
        physical.y / scale,
        physical.width / scale,
        physical.height / scale,
    )
    return Desktop(area, LINUX_CHROME_HEIGHT, overrides, scale=scale)


def detect_desktop() -> Desktop:
    if sys.platform == "darwin":
        return macos_desktop()
    if sys.platform == "win32":
        return windows_desktop()
    if sys.platform.startswith("linux"):
        return linux_desktop()
    raise RuntimeError(f"Unsupported platform for window presets: {sys.platform}")


# ---------------------------------------------------------------------------
# Window placement and focus

_X11_CLIENT_MESSAGE = 33
_X11_SUBSTRUCTURE_MASK = 0x80000 | 0x100000
_X11_STATIC_GRAVITY = 10
_X11_SOURCE_APPLICATION = 1
_X11_SOURCE_PAGER = 2


class _XClientMessageData(ctypes.Union):
    _fields_ = [
        ("b", ctypes.c_char * 20),
        ("s", ctypes.c_short * 10),
        ("l", ctypes.c_long * 5),
    ]


class _XClientMessageEvent(ctypes.Structure):
    _fields_ = [
        ("type", ctypes.c_int),
        ("serial", ctypes.c_ulong),
        ("send_event", ctypes.c_int),
        ("display", ctypes.c_void_p),
        ("window", ctypes.c_ulong),
        ("message_type", ctypes.c_ulong),
        ("format", ctypes.c_int),
        ("data", _XClientMessageData),
    ]


class _XEvent(ctypes.Union):
    _fields_ = [
        ("type", ctypes.c_int),
        ("xclient", _XClientMessageEvent),
        ("pad", ctypes.c_long * 24),
    ]


def _x11_window_property(window_hex: str, name: str, env: Dict[str, str]) -> str:
    result = _run(["xprop", "-id", window_hex, "-notype", name], env=env)
    if result.returncode != 0 or "=" not in result.stdout:
        return ""
    return result.stdout.split("=", 1)[1].strip()


def _x11_window_pid(window_hex: str, env: Dict[str, str]) -> Optional[int]:
    value = _x11_window_property(window_hex, "_NET_WM_PID", env)
    numbers = re.findall(r"\d+", value)
    return int(numbers[0]) if numbers else None


def _x11_find_window(pid: int, env: Dict[str, str], timeout: float = 10.0) -> int:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = _run(["xprop", "-root", "-notype", "_NET_CLIENT_LIST"], env=env)
        if result.returncode == 0:
            candidates = []
            for window_hex in re.findall(r"0x[0-9a-fA-F]+", result.stdout):
                if _x11_window_pid(window_hex, env) != pid:
                    continue
                # GPUI also owns a small helper window. Prefer the titled main
                # window, then the largest one, so placement never targets the helper.
                title = _x11_window_property(window_hex, "_NET_WM_NAME", env)
                window_id = int(window_hex, 16)
                rect = _x11_outer_rect(window_id, env)
                area = rect.width * rect.height if rect is not None else 0.0
                title_priority = 1 if "LMP Client" in title or "LMP Server" in title else 0
                candidates.append((title_priority, area, window_id))
            if candidates:
                return max(candidates)[2]
        time.sleep(0.05)
    raise RuntimeError(f"Could not find an X11 window for process {pid}.")


def _x11_outer_rect(window_id: int, env: Dict[str, str]) -> Optional[Rect]:
    window_hex = f"0x{window_id:x}"
    info = _run(["xwininfo", "-id", window_hex], env=env)
    if info.returncode != 0:
        return None
    fields = {}
    for label, key in (
        (r"Absolute upper-left X:\s*(-?\d+)", "x"),
        (r"Absolute upper-left Y:\s*(-?\d+)", "y"),
        (r"Width:\s*(\d+)", "width"),
        (r"Height:\s*(\d+)", "height"),
    ):
        match = re.search(label, info.stdout)
        if not match:
            return None
        fields[key] = int(match.group(1))
    left = right = top = bottom = 0
    extent = _run(["xprop", "-id", window_hex, "-notype", "_NET_FRAME_EXTENTS"], env=env)
    if extent.returncode == 0 and "=" in extent.stdout:
        values = [int(value) for value in re.findall(r"-?\d+", extent.stdout.split("=", 1)[1])]
        if len(values) >= 4:
            left, right, top, bottom = values[:4]
    return Rect(
        float(fields["x"] - left),
        float(fields["y"] - top),
        float(fields["width"] + left + right),
        float(fields["height"] + top + bottom),
    )


def _x11_send_client_message(window_id: int, atom_name: str, values: List[int]) -> None:
    library = ctypes.CDLL("libX11.so.6")
    library.XOpenDisplay.argtypes = [ctypes.c_char_p]
    library.XOpenDisplay.restype = ctypes.c_void_p
    library.XDefaultRootWindow.argtypes = [ctypes.c_void_p]
    library.XDefaultRootWindow.restype = ctypes.c_ulong
    library.XInternAtom.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_int]
    library.XInternAtom.restype = ctypes.c_ulong
    library.XSendEvent.argtypes = [
        ctypes.c_void_p,
        ctypes.c_ulong,
        ctypes.c_int,
        ctypes.c_long,
        ctypes.POINTER(_XEvent),
    ]
    library.XSendEvent.restype = ctypes.c_int
    library.XFlush.argtypes = [ctypes.c_void_p]
    library.XCloseDisplay.argtypes = [ctypes.c_void_p]

    display = library.XOpenDisplay(None)
    if not display:
        raise RuntimeError("Could not open the X11 display.")
    try:
        root = library.XDefaultRootWindow(display)
        atom = library.XInternAtom(display, atom_name.encode("ascii"), 0)
        event = _XEvent()
        event.xclient.type = _X11_CLIENT_MESSAGE
        event.xclient.serial = 0
        event.xclient.send_event = 1
        event.xclient.display = display
        event.xclient.window = window_id
        event.xclient.message_type = atom
        event.xclient.format = 32
        for index, value in enumerate(values[:5]):
            event.xclient.data.l[index] = value
        library.XSendEvent(display, root, 0, _X11_SUBSTRUCTURE_MASK, ctypes.byref(event))
        library.XFlush(display)
    finally:
        library.XCloseDisplay(display)


def _x11_request_moveresize(window_id: int, values: List[int]) -> None:
    # StaticGravity is the EWMH way to resize and position the complete frame.
    flags = _X11_STATIC_GRAVITY | (0xF << 8) | (_X11_SOURCE_APPLICATION << 12)
    _x11_send_client_message(window_id, "_NET_MOVERESIZE_WINDOW", [flags, *values])


def _x11_request_focus(window_id: int) -> None:
    _x11_send_client_message(window_id, "_NET_ACTIVE_WINDOW", [_X11_SOURCE_PAGER, 0, 0])


def _rects_close(first: Rect, second: Rect, tolerance: float = 2.0) -> bool:
    return (
        abs(first.x - second.x) <= tolerance
        and abs(first.y - second.y) <= tolerance
        and abs(first.width - second.width) <= tolerance
        and abs(first.height - second.height) <= tolerance
    )


def _x11_place_window(
    pid: int,
    outer: Rect,
    scale: float,
    env: Dict[str, str],
    timeout: float = 10.0,
) -> Tuple[int, Rect]:
    window_id = _x11_find_window(pid, env, timeout=timeout)
    target = Rect(outer.x * scale, outer.y * scale, outer.width * scale, outer.height * scale)
    # Window managers disagree on whether StaticGravity applies to the client
    # or the frame (Openbox uses the client area). Measure the actual outer
    # frame after each request and feed the error back into the next request.
    request = [
        round(target.x),
        round(target.y),
        round(target.width),
        round(target.height),
    ]
    deadline = time.monotonic() + min(timeout, 6.0)
    actual: Optional[Rect] = None
    while time.monotonic() < deadline:
        _x11_request_moveresize(window_id, request)
        time.sleep(0.16)
        actual = _x11_outer_rect(window_id, env)
        if actual is None:
            continue
        error = [
            target.x - actual.x,
            target.y - actual.y,
            target.width - actual.width,
            target.height - actual.height,
        ]
        if all(abs(value) <= 1.5 for value in error):
            return window_id, actual
        request = [
            round(request[0] + error[0]),
            round(request[1] + error[1]),
            max(1, round(request[2] + error[2])),
            max(1, round(request[3] + error[3])),
        ]
    if actual is not None:
        raise RuntimeError(
            f"X11 window for process {pid} did not reach the requested position: "
            f"wanted ({target.x:.0f},{target.y:.0f} {target.width:.0f}x{target.height:.0f}), "
            f"got ({actual.x:.0f},{actual.y:.0f} {actual.width:.0f}x{actual.height:.0f}) "
            f"using request x={request[0]} y={request[1]} {request[2]}x{request[3]}."
        )
    raise RuntimeError(f"X11 window for process {pid} did not become measurable.")


class _WindowsWindowOps:
    def __init__(self):
        _enable_windows_dpi_awareness()
        from ctypes import wintypes

        self.wintypes = wintypes
        self.user32 = ctypes.WinDLL("user32", use_last_error=True)
        self.dwmapi = ctypes.WinDLL("dwmapi", use_last_error=True)

        class RECT(ctypes.Structure):
            _fields_ = [
                ("left", wintypes.LONG),
                ("top", wintypes.LONG),
                ("right", wintypes.LONG),
                ("bottom", wintypes.LONG),
            ]

        self.RECT = RECT
        u = self.user32
        d = self.dwmapi
        self.enum_proc_type = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)
        u.EnumWindows.argtypes = [self.enum_proc_type, wintypes.LPARAM]
        u.EnumWindows.restype = wintypes.BOOL
        u.IsWindowVisible.argtypes = [wintypes.HWND]
        u.IsWindowVisible.restype = wintypes.BOOL
        u.IsIconic.argtypes = [wintypes.HWND]
        u.IsIconic.restype = wintypes.BOOL
        u.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.DWORD)]
        u.GetWindowThreadProcessId.restype = wintypes.DWORD
        u.GetWindowRect.argtypes = [wintypes.HWND, ctypes.POINTER(RECT)]
        u.GetWindowRect.restype = wintypes.BOOL
        u.GetWindowLongW.argtypes = [wintypes.HWND, ctypes.c_int]
        u.GetWindowLongW.restype = wintypes.LONG
        u.SetWindowPos.argtypes = [
            wintypes.HWND,
            wintypes.HWND,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            wintypes.UINT,
        ]
        u.SetWindowPos.restype = wintypes.BOOL
        u.ShowWindow.argtypes = [wintypes.HWND, ctypes.c_int]
        u.ShowWindow.restype = wintypes.BOOL
        u.SetForegroundWindow.argtypes = [wintypes.HWND]
        u.SetForegroundWindow.restype = wintypes.BOOL
        u.BringWindowToTop.argtypes = [wintypes.HWND]
        u.BringWindowToTop.restype = wintypes.BOOL
        u.SetFocus.argtypes = [wintypes.HWND]
        u.SetFocus.restype = wintypes.HWND
        d.DwmGetWindowAttribute.argtypes = [wintypes.HWND, wintypes.DWORD, ctypes.c_void_p, wintypes.DWORD]
        d.DwmGetWindowAttribute.restype = ctypes.c_long

    def _window_rect(self, hwnd) -> "self.RECT":
        rect = self.RECT()
        if not self.user32.GetWindowRect(hwnd, ctypes.byref(rect)):
            raise RuntimeError("Could not read the Windows window rectangle.")
        return rect

    def _visible_rect(self, hwnd) -> "self.RECT":
        rect = self.RECT()
        # DWMWA_EXTENDED_FRAME_BOUNDS = 9
        if self.dwmapi.DwmGetWindowAttribute(hwnd, 9, ctypes.byref(rect), ctypes.sizeof(rect)) == 0:
            return rect
        return self._window_rect(hwnd)

    def find_window(self, pid: int, timeout: float = 10.0):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            found = []

            def callback(hwnd, _lparam):
                if not self.user32.IsWindowVisible(hwnd):
                    return True
                window_pid = self.wintypes.DWORD()
                self.user32.GetWindowThreadProcessId(hwnd, ctypes.byref(window_pid))
                if window_pid.value != pid:
                    return True
                if self.user32.GetWindowLongW(hwnd, -20) & 0x80:  # WS_EX_TOOLWINDOW
                    return True
                rect = self.RECT()
                if self.user32.GetWindowRect(hwnd, ctypes.byref(rect)):
                    found.append(((rect.right - rect.left) * (rect.bottom - rect.top), int(hwnd)))
                return True

            self.user32.EnumWindows(self.enum_proc_type(callback), 0)
            if found:
                return max(found)[1]
            time.sleep(0.05)
        raise RuntimeError(f"Could not find a Windows top-level window for process {pid}.")

    def place_window(self, hwnd, outer: Rect, scale: float, focus: bool = False, timeout: float = 6.0) -> Rect:
        desired = (
            round(outer.x * scale),
            round(outer.y * scale),
            round(outer.width * scale),
            round(outer.height * scale),
        )
        SWP_NOZORDER = 0x0004
        SWP_NOACTIVATE = 0x0010
        deadline = time.monotonic() + timeout
        actual = None
        while time.monotonic() < deadline:
            window_rect = self._window_rect(hwnd)
            visible = self._visible_rect(hwnd)
            left = desired[0] - (visible.left - window_rect.left)
            top = desired[1] - (visible.top - window_rect.top)
            right = desired[0] + desired[2] + (window_rect.right - visible.right)
            bottom = desired[1] + desired[3] + (window_rect.bottom - visible.bottom)
            flags = 0 if focus else SWP_NOZORDER | SWP_NOACTIVATE
            if not self.user32.SetWindowPos(hwnd, 0, left, top, right - left, bottom - top, flags):
                raise RuntimeError("SetWindowPos failed while placing a preset window.")
            time.sleep(0.1)
            visible = self._visible_rect(hwnd)
            actual = Rect(
                float(visible.left),
                float(visible.top),
                float(visible.right - visible.left),
                float(visible.bottom - visible.top),
            )
            target = Rect(float(desired[0]), float(desired[1]), float(desired[2]), float(desired[3]))
            if _rects_close(actual, target):
                return actual
        raise RuntimeError(
            f"Windows window {hwnd} did not reach the requested position: "
            f"wanted ({desired[0]},{desired[1]} {desired[2]}x{desired[3]}), "
            f"got ({actual.x:.0f},{actual.y:.0f} {actual.width:.0f}x{actual.height:.0f})."
        )

    def focus_window(self, hwnd) -> None:
        u = self.user32
        if u.IsIconic(hwnd):
            u.ShowWindow(hwnd, 9)  # SW_RESTORE
        SWP_NOSIZE = 0x0001
        SWP_NOMOVE = 0x0002
        SWP_SHOWWINDOW = 0x0040
        # A topmost/not-topmost round trip lets a background launcher hand focus
        # to its last client even when Windows foreground locks are active.
        u.SetWindowPos(hwnd, ctypes.c_void_p(-1), 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW)
        u.SetWindowPos(hwnd, ctypes.c_void_p(-2), 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW)
        u.SetForegroundWindow(hwnd)
        u.BringWindowToTop(hwnd)
        u.SetFocus(hwnd)


# ---------------------------------------------------------------------------
# Process supervision


def _read_text(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def _tail(path: Path, lines: int = 12) -> str:
    content = _read_text(path).splitlines()
    return "\n".join(content[-lines:])


def _atomic_write_json(path: Path, data) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(data, indent=2), encoding="utf-8")
    # On Windows a concurrent reader (tests poll state.json) can briefly make
    # the destination un-replaceable; retry briefly instead of failing startup.
    for attempt in range(40):
        try:
            os.replace(temporary, path)
            return
        except PermissionError:
            if attempt == 39:
                raise
            time.sleep(0.025)


def _terminate_processes(processes: List[ManagedProcess]) -> None:
    alive = [item for item in processes if item.proc.poll() is None]
    for item in alive:
        try:
            item.proc.terminate()
        except OSError:
            pass
    deadline = time.monotonic() + 3.0
    for item in alive:
        remaining = max(0.0, deadline - time.monotonic())
        try:
            item.proc.wait(timeout=remaining)
        except subprocess.TimeoutExpired:
            pass
    for item in processes:
        if item.proc.poll() is None:
            try:
                item.proc.kill()
            except OSError:
                pass
            try:
                item.proc.wait(timeout=2.0)
            except subprocess.TimeoutExpired:
                pass


def _macos_activate_pid(pid: int) -> None:
    script = (
        "ObjC.import('AppKit');"
        f"var app = $.NSRunningApplication.runningApplicationWithProcessIdentifier({pid});"
        "if (app && !app.isNil()) app.activateWithOptions(3);"
    )
    try:
        _run(["osascript", "-l", "JavaScript", "-e", script], timeout=10)
    except (OSError, subprocess.SubprocessError):
        pass


class PresetRunner:
    def __init__(self, root: Path, preset: Preset, build_preset: str, mode: str = DEFAULT_MODE, spatial: bool = False):
        self.root = root.resolve()
        self.preset = preset
        self.build_preset = build_preset
        self.mode = mode
        self.spatial = spatial
        self.bin_dir = self.root / "build" / build_preset
        self.log_dir = self.root / ".tmp" / "presets" / preset.name
        self.state_path = self.log_dir / "state.json"
        self.server: Optional[ManagedProcess] = None
        self.clients: List[ManagedProcess] = []
        self.desktop = detect_desktop()
        self.layout: Optional[Layout] = None
        self.windows_ops: Optional[_WindowsWindowOps] = None
        self.native_handles: Dict[str, object] = {}
        if sys.platform == "win32" and self.desktop.area is not None:
            self.windows_ops = _WindowsWindowOps()

    def cleanup(self) -> None:
        # Clients first so the server can observe disconnects before it closes.
        _terminate_processes(list(reversed(self.clients)) + ([self.server] if self.server else []))

    def _spawn(self, slot: WindowSlot, executable: str, args: List[str], log_name: str) -> ManagedProcess:
        suffix = ".exe" if sys.platform == "win32" else ""
        program = self.bin_dir / f"{executable}{suffix}"
        if not program.exists():
            raise RuntimeError(f"Built executable not found at {program}.")
        log_path = self.log_dir / log_name
        env = os.environ.copy()
        env.update(self.desktop.env)
        creationflags = subprocess.CREATE_NO_WINDOW if sys.platform == "win32" else 0
        with log_path.open("wb") as output:
            proc = subprocess.Popen(
                [str(program), *args],
                cwd=str(self.bin_dir),
                env=env,
                stdout=output,
                stderr=subprocess.STDOUT,
                creationflags=creationflags,
                start_new_session=sys.platform != "win32",
            )
        return ManagedProcess(slot=slot, proc=proc, log_path=log_path)

    def _window_args(self, slot: WindowSlot) -> List[str]:
        if self.layout is None:
            return []
        return [
            "--window",
            str(slot.x),
            str(slot.y),
            str(slot.width),
            str(slot.height),
        ]

    def _state(self, all_connected: bool) -> dict:
        def process_state(item: Optional[ManagedProcess]) -> Optional[dict]:
            if item is None:
                return None
            has_window = self.layout is not None and not (
                item.slot.kind == "server" and not self.preset.server_visible
            )
            return {
                "name": item.slot.name,
                "kind": item.slot.kind,
                "index": item.slot.index,
                "pid": item.proc.pid,
                "log": str(item.log_path),
                "window": item.slot.window_dict() if has_window else None,
                "outer": item.slot.outer.as_dict() if has_window else None,
                "native_window": item.native_window,
            }

        return {
            "preset": self.preset.name,
            "build_preset": self.build_preset,
            "server_visible": self.preset.server_visible,
            "placed": self.layout is not None,
            "work_area": self.layout.work_area.as_dict() if self.layout else None,
            "chrome_height": self.layout.chrome_height if self.layout else None,
            "cell_width": self.layout.cell_width if self.layout else None,
            "cell_height": self.layout.cell_height if self.layout else None,
            "all_connected": all_connected,
            "logs_dir": str(self.log_dir),
            "server": process_state(self.server),
            "clients": [process_state(item) for item in self.clients],
        }

    def _write_state(self, all_connected: bool) -> None:
        _atomic_write_json(self.state_path, self._state(all_connected))

    def _place_window(self, item: ManagedProcess) -> None:
        if self.layout is None:
            return
        scale = self.desktop.scale or 1.0
        if sys.platform == "win32" and self.windows_ops is not None:
            hwnd = self.windows_ops.find_window(item.proc.pid)
            self.windows_ops.place_window(hwnd, item.slot.outer, scale)
            self.native_handles[item.slot.name] = hwnd
            item.native_window = f"0x{int(hwnd):x}"
        elif sys.platform.startswith("linux"):
            env = os.environ.copy()
            env.update(self.desktop.env)
            window_id, _actual = _x11_place_window(
                item.proc.pid, item.slot.outer, scale, env
            )
            self.native_handles[item.slot.name] = window_id
            item.native_window = f"0x{window_id:x}"

    def _focus_window(self, item: ManagedProcess) -> None:
        if self.layout is None:
            return
        if sys.platform == "win32" and self.windows_ops is not None:
            hwnd = self.native_handles.get(item.slot.name)
            if hwnd is not None:
                self.windows_ops.focus_window(hwnd)
        elif sys.platform.startswith("linux"):
            window_id = self.native_handles.get(item.slot.name)
            if isinstance(window_id, int):
                _x11_request_focus(window_id)
        elif sys.platform == "darwin":
            _macos_activate_pid(item.proc.pid)

    def _wait_for_server(self, timeout: float = 20.0) -> None:
        assert self.server is not None
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.server.proc.poll() is not None:
                raise RuntimeError(
                    f"Server exited with status {self.server.proc.returncode} before listening.\n"
                    f"{_tail(self.server.log_path)}"
                )
            if "ENet listening on" in _read_text(self.server.log_path):
                return
            time.sleep(0.05)
        raise RuntimeError(
            f"Timed out waiting for the server to listen.\n{_tail(self.server.log_path)}"
        )

    def _wait_for_client(self, client: ManagedProcess, timeout: float = 20.0) -> None:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if client.proc.poll() is not None:
                raise RuntimeError(
                    f"{client.slot.name} exited with status {client.proc.returncode} before joining.\n"
                    f"{_tail(client.log_path)}"
                )
            if "Joined ENet world" in _read_text(client.log_path):
                return
            time.sleep(0.05)
        raise RuntimeError(
            f"Timed out waiting for {client.slot.name} to join.\n{_tail(client.log_path)}"
        )

    def run(self) -> int:
        if self.log_dir.exists():
            shutil.rmtree(self.log_dir)
        self.log_dir.mkdir(parents=True)

        if self.desktop.area is not None:
            self.layout = compute_layout(self.preset, self.desktop.area, self.desktop.chrome_height)
        if self.desktop.warning:
            print(f"-- Warning: {self.desktop.warning}", flush=True)

        server_slot = self.layout.server_slot() if self.layout else None
        if server_slot is None:
            server_slot = WindowSlot("server", "server", 0, 0, 0, 720, 730, Rect(0, 0, 720, 730))

        server_args = [
            "--bind",
            DEFAULT_HOST,
            "--port",
            str(DEFAULT_PORT),
        ]
        if self.spatial:
            server_args.append("--spatial")
        if not self.preset.server_visible:
            server_args.append("--headless")
        elif self.layout is not None:
            server_args += self._window_args(server_slot)

        self.server = self._spawn(server_slot, "server", server_args, "server.log")
        self._wait_for_server()
        if self.preset.server_visible:
            self._place_window(self.server)
            self._write_state(False)

        client_slots = (
            self.layout.client_slots()
            if self.layout
            else [
                WindowSlot(f"client-{index}", "client", index, 0, 0, 900, 600, Rect(0, 0, 900, 600))
                for index in range(1, self.preset.client_count + 1)
            ]
        )
        for slot in client_slots:
            args = client_arguments(self.mode, self._window_args(slot) if self.layout is not None else None)
            client = self._spawn(slot, "client", args, f"{slot.name}.log")
            self.clients.append(client)
            self._write_state(False)
            self._wait_for_client(client)
            self._place_window(client)
            # Sequential admission keeps join order and window focus
            # deterministic; the last client opened ends up focused.
            time.sleep(CLIENT_LAUNCH_SETTLE_SECONDS)

        self._focus_window(self.clients[-1])
        time.sleep(CLIENT_LAUNCH_SETTLE_SECONDS)
        self._write_state(True)

        if self.layout is not None:
            area = self.layout.work_area
            print(
                "-- Desktop area: "
                f"x={area.x:.0f} y={area.y:.0f} {area.width:.0f}x{area.height:.0f}; "
                f"cells {self.layout.cell_width}x{self.layout.cell_height}",
                flush=True,
            )
        mode = "windowed" if self.preset.server_visible else "headless"
        print(
            f"-- Preset {self.preset.name} ({self.build_preset}): {mode} server + "
            f"{self.preset.client_count} clients connected in {self.mode} mode",
            flush=True,
        )
        print(f"-- Logs: {self.log_dir}", flush=True)
        print("-- Close all client windows or press Ctrl-C to stop.", flush=True)

        stop_path = self.log_dir / "stop"
        while True:
            if stop_path.exists():
                print("-- Stop requested.", flush=True)
                return 0
            status = self.server.proc.poll()
            if status is not None:
                if self.preset.server_visible and status == 0:
                    print("-- Server window closed.", flush=True)
                    return 0
                print(
                    f"Error: Server exited with status {status}.\n{_tail(self.server.log_path)}",
                    file=sys.stderr,
                    flush=True,
                )
                return 1
            if all(item.proc.poll() is not None for item in self.clients):
                print("-- All client windows closed.", flush=True)
                return 0
            time.sleep(0.1)


def print_desktop(preset: Optional[Preset]) -> int:
    desktop = detect_desktop()
    data = {
        "area": desktop.area.as_dict() if desktop.area else None,
        "chrome_height": desktop.chrome_height,
        "scale": desktop.scale,
        "env": desktop.env,
        "warning": desktop.warning,
    }
    if preset is not None and desktop.area is not None:
        layout = compute_layout(preset, desktop.area, desktop.chrome_height)
        data["windows"] = [
            {
                "name": slot.name,
                "kind": slot.kind,
                "window": slot.window_dict(),
                "outer": slot.outer.as_dict(),
            }
            for slot in layout.windows
        ]
    print(json.dumps(data, indent=2))
    return 0


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("preset", nargs="?", help="Preset name, for example 2x2 or server-2x2")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--build-preset", choices=("debug", "release"), default="debug")
    parser.add_argument("--mode", choices=LMP_MODES, default=DEFAULT_MODE,
                        help="LMP mode of every client (default: adaptive; server turns LMP off)")
    parser.add_argument("--spatial", action="store_true", help="Assign server interest cells from player positions")
    parser.add_argument("--no-lmp", action="store_true", help="Clients run server-only (same as --mode server)")
    parser.add_argument("--list", action="store_true", help="List available presets")
    parser.add_argument("--check", action="store_true", help="Validate a preset name without launching")
    parser.add_argument("--print-desktop", action="store_true", help="Print desktop and slot geometry without launching")
    args = parser.parse_args(argv)

    if args.list:
        for preset in PRESETS.values():
            print(f"--{preset.name:<12} {preset.description()}")
        return 0
    if not args.preset:
        parser.error("a preset is required (use --list to see presets)")
    preset = PRESETS.get(args.preset)
    if preset is None:
        names = ", ".join(f"--{name}" for name in PRESETS)
        print(f"Error: Unknown preset '{args.preset}'. Choose one of: {names}", file=sys.stderr)
        return 2
    if args.check:
        return 0
    if args.print_desktop:
        try:
            return print_desktop(preset)
        except Exception as error:
            print(f"Error: {error}", file=sys.stderr)
            return 1

    install_signal_handlers()
    runner: Optional[PresetRunner] = None
    try:
        runner = PresetRunner(args.root, preset, args.build_preset, "server" if args.no_lmp else args.mode, spatial=args.spatial)
        return runner.run()
    except StopRequested as stop:
        return 128 + stop.signum
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as error:
        print(f"Error: {error}", file=sys.stderr, flush=True)
        return 1
    finally:
        if runner is not None:
            runner.cleanup()


if __name__ == "__main__":
    sys.exit(main())
