# Install a verified local release after the running desktop is idle, then reopen it.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$InstallDirectory,
    [string]$DataDirectory,
    [string]$Installer
)
$ErrorActionPreference = 'Stop'
$repository = Split-Path -Parent $PSScriptRoot
if (!$Installer) {
    $version = (Get-Content -Raw -LiteralPath (Join-Path $repository 'package.json') | ConvertFrom-Json).version
    $Installer = Join-Path $repository "dist\v$version\Carb-Setup-$version-win-x64.exe"
}
$setup = (Resolve-Path -LiteralPath $Installer).Path
$directory = (Resolve-Path -LiteralPath $InstallDirectory).Path
$executable = (Resolve-Path -LiteralPath (Join-Path $directory 'Carb.exe')).Path
$expected = ((Get-Content -Raw -LiteralPath ($setup + '.sha256')).Trim() -split '\s+')[0]
if ($expected -notmatch '^[a-f0-9]{64}$' -or (Get-FileHash -Algorithm SHA256 -LiteralPath $setup).Hash -ne $expected) {
    throw 'The installer does not match its SHA-256 file.'
}
function Get-CarbInstance {
    Get-Process -Name Carb -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $executable }
}
if (Get-CarbInstance) {
    $deviceLogin = Get-CimInstance Win32_Process -Filter "Name='gh.exe'" |
        Where-Object { $_.CommandLine -match '\bauth\s+login\b' }
    if ($deviceLogin) {
        Write-Output 'GitHub sign-in is active. Carb is still open.'
        exit 10
    }
    $checkArgs = @((Join-Path $PSScriptRoot 'check-upgrade-idle.py'))
    if ($DataDirectory) { $checkArgs += @('--data-dir', $DataDirectory) }
    $state = & python @checkArgs
    $status = $LASTEXITCODE
    if ($status -ne 0) {
        Write-Output $state
        Write-Output 'The upgrade was deferred. Carb is still open.'
        exit $status
    }
    if (($state | ConvertFrom-Json).status -ne 'idle') { throw 'Could not establish that Carb is idle.' }
    # Older installations only recognize the second switch. New desktops also
    # check their current workbench state when the request reaches the main process.
    $quotedExecutable = '"' + $executable + '"'
    Start-Process -FilePath $executable -WorkingDirectory $directory -WindowStyle Hidden -ArgumentList @(
        '--carb-quit-for-upgrade', $quotedExecutable, '--carb-quit-for-uninstall', $quotedExecutable
    )
    $deadline = [DateTime]::UtcNow.AddSeconds(40)
    while ((Get-CarbInstance) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 300 }
    if (Get-CarbInstance) {
        Write-Output 'Carb is still open. The upgrade was deferred.'
        exit 10
    }
}
$arguments = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-', ('/DIR="' + $directory + '"'))
$result = Start-Process -FilePath $setup -ArgumentList $arguments -Wait -PassThru -WindowStyle Hidden
if ($result.ExitCode -ne 0) { throw "Installer exited with code $($result.ExitCode)." }
Start-Process -FilePath $executable -WorkingDirectory $directory -WindowStyle Normal
Write-Output 'The installer completed and Carb was launched.'
