param(
    [Parameter(Mandatory)][string]$KeyStore,
    [Parameter(Mandatory)][string]$PasswordFile,
    [Parameter(Mandatory)][string]$OutputApk,
    [string]$KeyAlias = 'carb-release',
    [string]$AndroidSdk = $env:ANDROID_HOME
)

$ErrorActionPreference = 'Stop'
$unsigned = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'app/build/outputs/apk/release/app-release-unsigned.apk')).Path
$keyStorePath = (Resolve-Path -LiteralPath $KeyStore).Path
$passwordPath = (Resolve-Path -LiteralPath $PasswordFile).Path
$buildTools = Join-Path $AndroidSdk 'build-tools/36.0.0'
$zipalign = Join-Path $buildTools 'zipalign.exe'
$apksigner = Join-Path $buildTools 'apksigner.bat'
$destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputApk)
if (Test-Path -LiteralPath $destination) { throw "APK 已存在：$destination" }
if (Test-Path -LiteralPath "$destination.sha256") { throw "校验文件已存在：$destination.sha256" }
$temporary = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
New-Item -Path $temporary -ItemType Directory | Out-Null
$aligned = Join-Path $temporary 'aligned.apk'
$signed = Join-Path $temporary 'signed.apk'
try {
    & $zipalign -P 16 -f 4 $unsigned $aligned
    if ($LASTEXITCODE -ne 0) { throw 'zipalign 失败。' }
    & $apksigner sign --ks $keyStorePath --ks-key-alias $KeyAlias --ks-pass "file:$passwordPath" --v4-signing-enabled false --out $signed $aligned
    if ($LASTEXITCODE -ne 0) { throw 'APK 签名失败。' }
    & $apksigner verify --verbose --print-certs $signed
    if ($LASTEXITCODE -ne 0) { throw 'APK 签名验证失败。' }
    & $zipalign -c -P 16 4 $signed
    if ($LASTEXITCODE -ne 0) { throw 'APK 对齐验证失败。' }
    [IO.File]::Copy($signed, $destination, $false)
    $hash = (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $([IO.Path]::GetFileName($destination))" | Set-Content -LiteralPath "$destination.sha256" -Encoding ascii
    Write-Output $destination
} finally {
    foreach ($file in @($aligned, $signed)) {
        if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file }
    }
    Remove-Item -LiteralPath $temporary
}
