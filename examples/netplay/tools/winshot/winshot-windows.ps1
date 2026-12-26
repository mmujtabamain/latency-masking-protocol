param(
    [Parameter(Mandatory = $true)][int] $ProcessId,
    [Parameter(Mandatory = $true)][string] $OutputPath
)

$ErrorActionPreference = 'Stop'
$destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputPath)
$temporary = Join-Path ([System.IO.Path]::GetDirectoryName($destination)) ('.winshot-' + [guid]::NewGuid() + '.png')
Add-Type -AssemblyName System.Drawing, System.Windows.Forms
Add-Type @'
using System;
using System.Runtime.InteropServices;

public static class WindowCapture {
    [StructLayout(LayoutKind.Sequential)]
    public struct Rect {
        public int Left, Top, Right, Bottom;
    }

    [DllImport("user32.dll")]
    public static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")]
    public static extern bool SetWindowPos(IntPtr window, IntPtr insertAfter,
        int x, int y, int width, int height, uint flags);
    [DllImport("user32.dll")]
    public static extern int GetWindowLongW(IntPtr window, int index);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    public static extern bool MoveFileEx(string source, string destination, uint flags);
    [DllImport("dwmapi.dll")]
    public static extern int DwmGetWindowAttribute(IntPtr window, int attribute,
        out Rect bounds, int size);
    [DllImport("dwmapi.dll")]
    public static extern int DwmFlush();
}
'@

[void][WindowCapture]::SetProcessDPIAware()
$process = Get-Process -Id $ProcessId
$deadline = [DateTime]::UtcNow.AddSeconds(20)
do {
    $process.Refresh()
    if ($process.HasExited) { throw "Process $ProcessId exited before its window could be captured." }
    $window = $process.MainWindowHandle
    if ($window -ne [IntPtr]::Zero) { break }
    Start-Sleep -Milliseconds 200
} while ([DateTime]::UtcNow -lt $deadline)
if ($window -eq [IntPtr]::Zero) { throw "Process $ProcessId did not open a window." }

# SWP_NOSIZE | SWP_NOMOVE | SWP_NOACTIVATE. Put the target above other windows.
$flags = 0x13
# GWL_EXSTYLE and WS_EX_TOPMOST identify windows that are already topmost.
$wasTopmost = ([WindowCapture]::GetWindowLongW($window, -20) -band 0x8) -ne 0
if (-not [WindowCapture]::SetWindowPos($window, [IntPtr](-1), 0, 0, 0, 0, $flags)) {
    throw "Could not raise window for process $ProcessId."
}
try {
    [void][WindowCapture]::DwmFlush()
    $bounds = New-Object WindowCapture+Rect
    # DWMWA_EXTENDED_FRAME_BOUNDS excludes the invisible resize borders.
    $result = [WindowCapture]::DwmGetWindowAttribute($window, 9, [ref]$bounds, 16)
    if ($result -ne 0) { throw "DWM could not get the window bounds (HRESULT $result)." }

    $area = [System.Drawing.Rectangle]::FromLTRB($bounds.Left, $bounds.Top, $bounds.Right, $bounds.Bottom)
    $area = [System.Drawing.Rectangle]::Intersect($area, [System.Windows.Forms.SystemInformation]::VirtualScreen)
    if ($area.Width -lt 100 -or $area.Height -lt 100) { throw 'The window is outside the usable desktop.' }

    $bitmap = [System.Drawing.Bitmap]::new($area.Width, $area.Height)
    try {
        $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
        try {
            $graphics.CopyFromScreen($area.Location, [System.Drawing.Point]::Empty, $area.Size)
        } finally {
            $graphics.Dispose()
        }

        $colors = [System.Collections.Generic.HashSet[int]]::new()
        for ($x = 30; $x -lt $bitmap.Width - 30; $x += 7) {
            for ($y = 35; $y -lt $bitmap.Height - 20; $y += 7) {
                [void]$colors.Add($bitmap.GetPixel($x, $y).ToArgb())
            }
        }
        if ($colors.Count -lt 8) { throw "Window capture has only $($colors.Count) sampled colors." }
        $bitmap.Save($temporary, [System.Drawing.Imaging.ImageFormat]::Png)
        # MOVEFILE_REPLACE_EXISTING publishes the validated sibling file.
        if (-not [WindowCapture]::MoveFileEx($temporary, $destination, 1)) {
            throw [System.ComponentModel.Win32Exception]::new([Runtime.InteropServices.Marshal]::GetLastWin32Error())
        }
    } finally {
        $bitmap.Dispose()
    }
} finally {
    if (-not $wasTopmost) {
        [void][WindowCapture]::SetWindowPos($window, [IntPtr](-2), 0, 0, 0, 0, $flags)
    }
    if ([System.IO.File]::Exists($temporary)) { [System.IO.File]::Delete($temporary) }
}
