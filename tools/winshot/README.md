# winshot

Small macOS window-only capture helper. It lists on-screen windows, filters by
application or title, and captures a single window with `screencapture -l`.

Requirements:

- macOS Screen Recording permission for the terminal/agent.
- Xcode command-line tools (`swiftc`).

Build:

```sh
./tools/winshot/compile.sh
```

Usage:

```sh
# List regular windows.
tools/winshot/winshot --list

# List all visible windows, including blank-title helper windows.
tools/winshot/winshot --list gpui --all

# Capture the first window owned by an app, optionally filtered by title.
tools/winshot/winshot counter /tmp/counter.png --title Counter

# Capture a specific CGWindowID.
tools/winshot/winshot --id 12345 /tmp/window.png
```

The compiled binary is ignored; only the Swift source and build script are
tracked.

## Linux and Windows

The release verification workflow uses these window-only capture scripts on
the GitHub-hosted runners. Both produce PNG files.

```sh
# Linux with an X11 display, xdotool, and ImageMagick.
bash tools/winshot/winshot-linux.sh '^LMP Client$' /tmp/client.png
```

```powershell
# Windows with an interactive desktop, using the client process ID.
./tools/winshot/winshot-windows.ps1 -ProcessId (Get-Process client).Id -OutputPath client.png
```
