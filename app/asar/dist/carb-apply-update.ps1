#Requires -Version 5.1
param(
    [Parameter(Mandatory)][string]$Installer,
    [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{64}$')][string]$Sha256,
    [Parameter(Mandatory)][string]$Executable,
    [Parameter(Mandatory)][int]$ParentId,
    [string]$ReadyFile,
    [switch]$Bootstrap
)
$ErrorActionPreference = 'Stop'
if ($Bootstrap) {
    # Give the waiting process an independent Windows console lifetime.
    $arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $PSCommandPath +
        '" -Installer "' + $Installer + '" -Sha256 ' + $Sha256 + ' -Executable "' + $Executable +
        '" -ParentId ' + $ParentId + ' -ReadyFile "' + $ReadyFile + '"'
    $worker = Start-Process -FilePath (Join-Path $PSHOME 'powershell.exe') -ArgumentList $arguments -WindowStyle Hidden -PassThru
    $until = [DateTime]::UtcNow.AddSeconds(12)
    while (!$worker.HasExited -and [DateTime]::UtcNow -lt $until) {
        if ([IO.File]::Exists($ReadyFile) -and [IO.File]::ReadAllText($ReadyFile) -eq [string]$worker.Id) { exit 0 }
        Start-Sleep -Milliseconds 100
    }
    if (!$worker.HasExited) { $worker.Kill() }
    exit 1
}
$target = [IO.Path]::GetDirectoryName($Executable)
$log = Join-Path $PSScriptRoot 'install.log'
$exited = $false
$complete = $false
$bundle = $null
try {
    $parent = Get-Process -Id $ParentId -ErrorAction SilentlyContinue
    if ($ReadyFile) { [IO.File]::WriteAllText($ReadyFile, [string]$PID) }
    if ($parent -and [string]::Equals($parent.Path, $Executable, [StringComparison]::OrdinalIgnoreCase)) {
        if (!$parent.WaitForExit(90000)) { throw 'Carb is still running.' }
    }
    $exited = $true
    # Keep the verified bytes read-locked through the Windows installer launch.
    $bundle = [IO.File]::Open($Installer, 'Open', 'Read', 'Read')
    $digest = [Security.Cryptography.SHA256]::Create()
    try { $actual = [BitConverter]::ToString($digest.ComputeHash($bundle)).Replace('-', '') }
    finally { $digest.Dispose() }
    if ($actual -ine $Sha256) { throw 'Installer checksum mismatch.' }
    $arguments = '/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP- /DIR="' + $target + '" /LOG="' + $log + '"'
    if (!(Test-Path -LiteralPath (Join-Path $target 'uninstall-target.txt') -PathType Leaf)) { $arguments += ' /CARBPORTABLE' }
    $process = Start-Process -FilePath $Installer -ArgumentList $arguments -WindowStyle Hidden -PassThru -Wait
    if ($process.ExitCode -ne 0) { throw ('Carb Setup exited with code ' + $process.ExitCode) }
    $complete = $true
} catch {
    [IO.File]::AppendAllText((Join-Path $PSScriptRoot 'apply-errors.log'), [DateTime]::UtcNow.ToString('o') + ' ' + $_.Exception.Message + [Environment]::NewLine)
} finally {
    if ($bundle) { $bundle.Dispose() }
    if ($complete) { [IO.File]::Delete($Installer) }
    if ($exited -and [IO.File]::Exists($Executable)) {
        Start-Process -FilePath $Executable -WorkingDirectory $target -WindowStyle Normal
    }
}
