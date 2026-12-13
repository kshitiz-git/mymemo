Add-Type @'
using System;
using System.Text;
using System.Runtime.InteropServices;
public class WinUtil {
    [StructLayout(LayoutKind.Sequential)]
    public struct RECT {
        public int Left; public int Top; public int Right; public int Bottom;
    }
    public delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
    [DllImport("user32.dll")]
    public static extern bool EnumWindows(EnumWindowsProc enumProc, IntPtr lParam);
    [DllImport("user32.dll")]
    public static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("user32.dll")]
    public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [DllImport("user32.dll")]
    public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll")]
    public static extern int GetWindowText(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll")]
    public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")]
    public static extern bool SetForegroundWindow(IntPtr hWnd);
}
'@

$found = 0
[WinUtil]::EnumWindows({ param([IntPtr] $hWnd, [IntPtr] $lParam)
    [uint32] $procId = 0
    [WinUtil]::GetWindowThreadProcessId($hWnd, [ref]$procId)
    $proc = Get-Process -Id $procId -ErrorAction SilentlyContinue
    if ($proc -and ($proc.ProcessName -like '*qemu*' -or $proc.ProcessName -like '*emulator*')) {
        $rect = New-Object WinUtil+RECT
        [WinUtil]::GetWindowRect($hWnd, [ref]$rect)
        $sb = New-Object System.Text.StringBuilder 256
        [WinUtil]::GetWindowText($hWnd, $sb, 256)
        $title = $sb.ToString()
        $width = $rect.Right - $rect.Left
        $height = $rect.Bottom - $rect.Top
        Write-Output "Found: $($proc.ProcessName) (PID $procId) HWND: $hWnd Title: '$title' Pos: [$($rect.Left), $($rect.Top), w=$width, h=$height]"
        
        # If window is off-screen or negative
        if ($rect.Top -lt 0 -or $rect.Left -lt 0 -or $rect.Top -gt 800 -or $rect.Left -gt 1500) {
            Write-Output "-> Repositioning off-screen window to (100, 100)..."
            if ($width -le 50) { $width = 420 }
            if ($height -le 50) { $height = 840 }
            [WinUtil]::SetWindowPos($hWnd, [IntPtr]::Zero, 100, 100, $width, $height, 0x0040)
            [WinUtil]::ShowWindow($hWnd, 5)
            [WinUtil]::SetForegroundWindow($hWnd)
        } else {
            # Make sure it is visible and brought to front
            [WinUtil]::ShowWindow($hWnd, 5)
            [WinUtil]::SetForegroundWindow($hWnd)
        }
    }
    return $true
}, [IntPtr]::Zero)
