Add-Type @'
using System;
using System.Text;
using System.Runtime.InteropServices;
public class WinTest {
    public delegate bool EnumThreadDelegate(IntPtr hWnd, IntPtr lParam);
    [DllImport("user32.dll")]
    public static extern bool EnumThreadWindows(int dwThreadId, EnumThreadDelegate lpfn, IntPtr lParam);
    [DllImport("user32.dll")]
    public static extern int GetWindowText(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll")]
    public static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll")]
    public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")]
    public static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")]
    public static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
}
'@

$proc = Get-Process -Name *emulator* -ErrorAction SilentlyContinue | Select-Object -First 1
if ($proc) {
    Write-Output "Found QEMU Process: $($proc.Id)"
    foreach ($t in $proc.Threads) {
        [WinTest]::EnumThreadWindows($t.Id, { param($h, $l)
            $sb = New-Object System.Text.StringBuilder 256
            [WinTest]::GetWindowText($h, $sb, 256)
            $title = $sb.ToString()
            $vis = [WinTest]::IsWindowVisible($h)
            Write-Output "  Thread $($t.Id) HWND $h Visible=$vis Title='$title'"
            [WinTest]::SetWindowPos($h, [IntPtr]::Zero, 100, 100, 450, 900, 0x0040)
            [WinTest]::ShowWindow($h, 5) # SW_SHOW
            [WinTest]::SetForegroundWindow($h)
            return $true
        }, [IntPtr]::Zero)
    }
} else {
    Write-Output "No QEMU process found."
}
