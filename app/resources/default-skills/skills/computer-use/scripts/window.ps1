param(
    [Parameter(Mandatory)][ValidateSet('Windows','Inspect','Invoke','SetValue','ReadValue')][string]$Action,
    [ValidatePattern('^[\w. -]+$')][string]$ProcessName,
    [int]$ProcessId,
    [long]$WindowHandle,
    [string]$ControlKey,
    [AllowEmptyString()][string]$Text,
    [string]$TextFile,
    [ValidateRange(0,10000)][int]$Offset = 0
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
if (-not ('CarbVisibleWindows' -as [type])) {
Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;
public static class CarbVisibleWindows {
    private delegate bool EnumCallback(IntPtr hwnd, IntPtr param);
    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumCallback callback, IntPtr param);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr hwnd);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint processId);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetClassName(IntPtr hwnd, StringBuilder text, int length);
    [DllImport("user32.dll", EntryPoint = "GetWindowLongW")] private static extern int GetStyle(IntPtr hwnd, int index);
    public static bool IsPasswordEdit(int handle) {
        if (handle == 0) return false;
        var hwnd = new IntPtr(handle);
        var name = new StringBuilder(256);
        GetClassName(hwnd, name, name.Capacity);
        return name.ToString().IndexOf("edit", StringComparison.OrdinalIgnoreCase) >= 0 && (GetStyle(hwnd, -16) & 0x20) != 0;
    }
    public static IntPtr[] ForProcess(int id) {
        var result = new List<IntPtr>();
        EnumWindows(delegate(IntPtr hwnd, IntPtr param) {
            uint owner;
            GetWindowThreadProcessId(hwnd, out owner);
            if (owner == id && IsWindowVisible(hwnd)) result.Add(hwnd);
            return true;
        }, IntPtr.Zero);
        return result.ToArray();
    }
}
'@
}

function Get-WindowElements([int]$TargetId) {
    foreach ($handle in [CarbVisibleWindows]::ForProcess($TargetId)) {
        try { [Windows.Automation.AutomationElement]::FromHandle($handle) }
        catch [Windows.Automation.ElementNotAvailableException] { continue }
    }
}

function Get-ControlKey($Element) {
    # Encoded UIA runtime IDs are valid only in the selected window.
    return ($Element.GetRuntimeId() -join '.')
}

function Get-WindowControls($Window) {
    $walker = [Windows.Automation.TreeWalker]::ControlViewWalker
    $queue = [Collections.Generic.Queue[object]]::new()
    $queue.Enqueue($Window)
    $seen = 0
    $visible = 0
    $items = [Collections.Generic.List[object]]::new()
    while ($queue.Count -gt 0 -and $seen -lt 10000) {
        $item = $queue.Dequeue()
        $seen++
        $state = $item.Current
        if ($state.IsPassword -or [CarbVisibleWindows]::IsPasswordEdit($state.NativeWindowHandle)) { continue }
        if (-not $state.IsOffscreen) {
            $key = Get-ControlKey $item
            if ($Action -ne 'Inspect' -and $key -ceq $ControlKey) { return $item }
            if ($Action -eq 'Inspect') {
                if ($visible -ge $Offset + 40) {
                    return @{ controls = $items.ToArray(); nextOffset = $visible }
                }
                if ($visible -ge $Offset) {
                    $actions = @()
                    $valuePattern = $null
                    if ($item.TryGetCurrentPattern([Windows.Automation.ValuePattern]::Pattern, [ref]$valuePattern)) {
                        $actions += 'ReadValue'
                        if ($state.IsEnabled -and -not $valuePattern.Current.IsReadOnly) { $actions += 'SetValue' }
                    }
                    if ($state.IsEnabled -and $item.GetCurrentPropertyValue([Windows.Automation.AutomationElement]::IsInvokePatternAvailableProperty)) { $actions += 'Invoke' }
                    $type = $state.ControlType.ProgrammaticName.Split('.')[-1]
                    # A legacy provider can expose raw edit contents as a generic pane's name.
                    $label = if ($type -in 'Pane','Custom') { '' } else { [string]$state.Name }
                    $items.Add([ordered]@{ key = $key; type = $type; name = $label.Substring(0, [Math]::Min($label.Length, 120)); actions = $actions })
                }
                $visible++
            }
        }
        $child = $walker.GetFirstChild($item)
        while ($null -ne $child -and $seen + $queue.Count -lt 10000) {
            $queue.Enqueue($child)
            $child = $walker.GetNextSibling($child)
        }
    }
    if ($Action -eq 'Inspect') { return @{ controls = $items.ToArray(); searchLimitReached = ($seen -ge 10000) } }
    throw 'The control is no longer available in the selected window. Inspect the window again.'
}

if (-not [Environment]::UserInteractive) { throw 'An interactive Windows desktop is required.' }
if ($Action -eq 'Windows') {
    if (-not $ProcessName) { throw 'Supply the target process name, for example notepad.' }
    $session = (Get-Process -Id $PID).SessionId
    $windows = @(foreach ($process in (Get-Process -Name $ProcessName -ErrorAction SilentlyContinue)) {
        if ($process.SessionId -ne $session) { continue }
        foreach ($item in (Get-WindowElements $process.Id)) {
            $info = $item.Current
            if ($info.NativeWindowHandle -and -not $info.IsOffscreen -and -not $info.IsPassword -and -not [CarbVisibleWindows]::IsPasswordEdit($info.NativeWindowHandle)) {
                [ordered]@{ processId = $process.Id; windowHandle = $info.NativeWindowHandle; title = $info.Name }
            }
        }
    })
    ConvertTo-Json -InputObject $windows -Compress
    return
}
if ($ProcessId -le 0 -or -not $WindowHandle) { throw 'Inspect or act on a processId and windowHandle returned by Windows.' }
$windows = @(Get-WindowElements $ProcessId | Where-Object { $_.Current.NativeWindowHandle -eq $WindowHandle -and -not $_.Current.IsOffscreen })
if ($windows.Count -ne 1) { throw 'The selected window is unavailable. List its windows again.' }
if ($Action -eq 'Inspect') {
    ConvertTo-Json -InputObject (Get-WindowControls $windows[0]) -Compress -Depth 5
    return
}
if (-not $ControlKey) { throw 'Supply a control key from Inspect.' }
$target = Get-WindowControls $windows[0]
$state = $target.Current
if ($state.IsOffscreen -or $state.IsPassword -or [CarbVisibleWindows]::IsPasswordEdit($state.NativeWindowHandle)) { throw 'The selected control is unavailable.' }
if ($Action -ne 'ReadValue' -and -not $state.IsEnabled) { throw 'The selected control is disabled.' }
if ($Action -eq 'Invoke') {
    $target.GetCurrentPattern([Windows.Automation.InvokePattern]::Pattern).Invoke()
} else {
    $pattern = $target.GetCurrentPattern([Windows.Automation.ValuePattern]::Pattern)
    if ($Action -eq 'ReadValue') {
        $value = $pattern.Current.Value
        ConvertTo-Json -InputObject @{ value = $value.Substring(0, [Math]::Min($value.Length, 2000)); length = $value.Length } -Compress
        return
    }
    if ($pattern.Current.IsReadOnly) { throw 'The selected control is read-only.' }
    if ($PSBoundParameters.ContainsKey('Text') -eq $PSBoundParameters.ContainsKey('TextFile')) { throw 'Supply exactly one of Text or TextFile.' }
    if ($TextFile) { $Text = [IO.File]::ReadAllText((Resolve-Path -LiteralPath $TextFile).ProviderPath, [Text.UTF8Encoding]::new($false, $true)) }
    $pattern.SetValue($Text)
}
ConvertTo-Json -InputObject @{ action = $Action; controlKey = $ControlKey; windowHandle = $WindowHandle } -Compress
