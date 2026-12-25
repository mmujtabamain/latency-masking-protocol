# winshot

Winshot lists and captures windows on macOS. It can also run a timed JSON script
against a window or display while recording video. The Linux and Windows helpers
capture still images for release checks.

## macOS

Build with the Xcode command-line tools:

```sh
./tools/winshot/compile.sh
tools/winshot/winshot --help
```

Grant the terminal Screen Recording permission to capture windows or displays.
Recording requires macOS 12.3 or later. Grant Accessibility permission to drive
an app or change its window geometry. The compiled binary is ignored by Git.

```sh
tools/winshot/winshot --list
tools/winshot/winshot --list counter --all
tools/winshot/winshot counter /tmp/counter.png --title Counter
tools/winshot/winshot --id 12345 /tmp/window.png --shadow
```

List filters match the owner or title, case-insensitively. App selection uses
the first matching owner, with an optional title substring. Use the window ID
when several windows match. `--all` includes additional windows such as
untitled helpers. Still images omit the shadow by default.

### Drive a window and record video

Save this as `actions.json`:

```json
{
  "coordSpace": "normalized",
  "padding": 0.5,
  "actions": [
    { "type": "move", "t": 0, "x": 0.5, "y": 0.4 },
    { "type": "move", "t": 0.8, "x": 0.7, "y": 0.6, "easing": "easeInOutCubic" },
    { "type": "annotation", "t": 0.8, "duration": 1.4, "text": "Preview" }
  ]
}
```

```sh
tools/winshot/winshot counter /tmp/demo.mp4 --script actions.json --dry-run
tools/winshot/winshot counter /tmp/demo.mp4 --script actions.json --virtual-only
tools/winshot/winshot --screen 0 /tmp/display.mp4 --script actions.json --separate-layers
```

Dry-run resolves the target through ScreenCaptureKit and prints the planned
timeline without running the actions or writing video. Coordinates are window
points by default. Use `normalized` for fractions of the capture rectangle or
`screen` for absolute screen points. Times are seconds. Use `t` for an absolute
time or `dt` for a delay after the preceding scheduled end. Duration and action
defaults vary by action. Actions run serially, so an overlapping action can
start later than its planned time.

Window automation posts events to the selected app by default and leaves the
physical pointer in place. `--ax-click` tries Accessibility actions before
posting eligible clicks. With `--foreground`, the tool can activate the target
and post desktop-wide input. For a display, the default is virtual input only.
`--virtual-only` keeps script actions in the recording. It skips posted input,
focus changes, window geometry changes, clipboard writes, screenshot actions,
and shell commands. Opt in with `--allow-clipboard` to let a nonvirtual script
write the system pasteboard, or `--allow-shell` to let it start local commands.
Use trusted scripts with those options.

The default video includes a synthetic pointer and key display. Use
`--no-overlay` for a clean recording. `--separate-layers` writes
`<base>_app.mov`, `<base>_overlay.mov`, and `<base>_telemetry.json`. The
overlay uses HEVC with alpha by default. Select `--overlay-codec prores4444`
for ProRes 4444. Use `--fps` and `--scale` to set the recording frame rate
and pixel scale. Review recordings and telemetry before sharing them. They can
contain window content, typed text, and script annotations.

## Linux and Windows

```sh
# Linux, with X11, xdotool, xwininfo, GNU timeout, and ImageMagick.
bash tools/winshot/winshot-linux.sh '^LMP Client$' /tmp/client.png
```

```powershell
# Windows PowerShell, from an interactive desktop.
./tools/winshot/winshot-windows.ps1 -ProcessId (Get-Process client).Id -OutputPath client.png
```

The Linux helper activates the first visible title match and crops the root
window. The Windows helper waits for the process's main window, raises it
temporarily, clips its bounds to the desktop, and copies screen pixels.
Keep the target visible and avoid overlapping it with other windows while
capturing. Both helpers reject captures with fewer than eight measured colors.

A successful still capture replaces the requested output. Linux and Windows
validate a temporary PNG first, so an empty or rejected capture preserves the
previous output. The macOS recorder also stages its output beside the
destination. Force-killing the recorder can leave a private `.winshot-*`
directory beside the output.
