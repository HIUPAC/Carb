#requires -Version 5.1
[CmdletBinding(DefaultParameterSetName = 'Enable')]
param(
    [Parameter(Mandatory, Position = 0, ParameterSetName = 'Enable')]
    [string] $ServiceOrigin,
    [Parameter(Mandatory, ParameterSetName = 'Disable')]
    [switch] $Disable,
    [string] $InstallDir
)

$ErrorActionPreference = 'Stop'
if (!$InstallDir) { $InstallDir = $PSScriptRoot }
$origin = ''
if (-not $Disable) {
    # Accept exactly one HTTPS origin. No path, credentials, query or fragment.
    if ($ServiceOrigin -notmatch '^https://(?:[a-z0-9.-]+|\[[a-f0-9:]+\])(?::[0-9]{1,5})?/?$') {
        throw 'Enter only the HTTPS origin of the merchant points service.'
    }
    $uri = [uri]$ServiceOrigin
    $origin = $uri.GetLeftPart([UriPartial]::Authority)
}
$directory = (Resolve-Path -LiteralPath $InstallDir).ProviderPath
$indexPath = Join-Path $directory 'resources\web\index.html'
if (!(Test-Path -LiteralPath (Join-Path $directory 'Carb.exe') -PathType Leaf) -or
    !(Test-Path -LiteralPath (Join-Path $directory 'resources\web\assets\carb-points-config.mjs') -PathType Leaf)) {
    throw 'Choose a Carb installation with desktop points support using -InstallDir.'
}
$index = [IO.File]::ReadAllText($indexPath)
$meta = [regex]'<meta name="carb-points-api-origin" content="([^"]*)">'
$connect = [regex]'\bconnect-src ([^";]+)'
if ($meta.Matches($index).Count -ne 1 -or $connect.Matches($index).Count -ne 1) {
    throw 'The installed renderer does not contain the expected points configuration.'
}
$previous = $meta.Match($index).Groups[1].Value
$sources = @($connect.Match($index).Groups[1].Value -split '\s+' | Where-Object { $_ -and $_ -cne $previous })
if ($origin -and $sources -cnotcontains $origin) { $sources += $origin }
$index = $connect.Replace($index, ('connect-src ' + ($sources -join ' ')), 1)
$index = $meta.Replace($index, ('<meta name="carb-points-api-origin" content="' + $origin + '">'), 1)

# Keep the service origin and renderer policy together, even on interrupted writes.
$tempPath = Join-Path (Split-Path -Parent $indexPath) ([IO.Path]::GetRandomFileName())
try {
    [IO.File]::WriteAllText($tempPath, $index, (New-Object Text.UTF8Encoding($false)))
    [IO.File]::Replace($tempPath, $indexPath, [Management.Automation.Language.NullString]::Value)
} finally {
    if (Test-Path -LiteralPath $tempPath -PathType Leaf) { Remove-Item -LiteralPath $tempPath }
}
if ($origin) { Write-Output "Points service set to $origin. Restart Carb to apply." }
else { Write-Output 'Points service disabled. Restart Carb to apply.' }
