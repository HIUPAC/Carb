# 构建、运行与验证 Carb 5.7.0

各平台用法和文件摘要见[发行说明](RELEASE-v5.7.0.md)。Android 的 Kotlin 工程可用 Gradle 直接构建。桌面端采用已发布的 Electron 应用快照，需要完整运行载荷和对应平台的原生组件。

## 运行已发布的 Windows 版

从仓库根目录用 PowerShell 7 运行准备脚本。脚本从官方 GitHub 获取便携包，核对 SHA-256、文件名和路径，解压到新的 `.build/Carb-5.7.0`，已有同名目录时停止。

```powershell
pwsh -File .\scripts\prepare-payload.ps1
& .\.build\Carb-5.7.0\Carb.exe
```

已有便携包时使用 `pwsh -File .\scripts\prepare-payload.ps1 -ArchivePath .\Carb-5.7.0-win-x64-portable.zip`。另可用 `-ReleaseVersion 5.6.14` 准备性能对照版本。准备脚本只需要 Windows x64 和 PowerShell 7。

## 仓库与性能检查

使用 Node.js 22 或更新版本，在仓库根目录运行。`npm run check` 读取应用成员指纹、安装清单、下载链接、文件摘要和文档，同时验证购买功能移除规则及更新器行为。

```powershell
npm run check
npm run check:stability
npm run check:performance
npm run check:windows
```

性能检查需要当前 Windows 运行载荷和 `.build/Carb-5.6.14/resources/app.asar` 对照文件，支持的路径覆盖参数见各测试脚本。`check:windows` 会启动隔离的 Carb 实例，可在命令末尾加 `-- <运行目录>` 指定另一份载荷。更新交接测试见 [Windows 更新说明](WINDOWS-UPDATES.md)。

## 从 5.6.15 重建 Windows 版

请使用独立的干净目录，与上面的运行示例分开操作。准备 Python 3.11 或更新版本、Node.js 22 或更新版本、Inno Setup 6 及适配该版本的 innounp。安装器模板需要中、英、日语言文件。将 `ISCC` 和 `INNOUNP` 环境变量分别设为这两个工具的完整路径。

1. 从 [5.6.15 发行页](https://github.com/HIUPAC/Carb/releases/tag/v5.6.15)获取 `Carb-5.6.15-win-x64-portable.zip`，放到仓库根目录。
2. 运行下列命令。首个脚本依据仓库中对应的公开 SHA-256 验证 ZIP 并准备新的运行目录。第二个脚本应用 `app/` 下的改动并重建 ASAR 和 Electron 完整性资源。
3. 打包工具将便携包和安装器解压后的每个文件与载荷比对，并模拟旧版升级。输出到新的 `dist/windows-5.7.0` 目录。

```powershell
npm ci --ignore-scripts
$previous = '.\Carb-5.6.15-win-x64-portable.zip'
python maintenance/upgrade-windows-runtime.py $previous 5.7.0
python maintenance/apply-desktop-snapshot.py .build/Carb-5.7.0
python maintenance/package-windows.py 5.7.0 --previous-zip $previous --iscc $env:ISCC --innounp $env:INNOUNP --output dist/windows-5.7.0
```

维护新快照时，将版本同步到根目录和应用的 `package.json`、安装器模板及移动端配置。确认输入目录后，可向 `apply-desktop-snapshot.py` 添加 `--record` 更新 `app/snapshot-manifest.json`。`pe-library` 和 `resedit` 的版本及摘要由 `package-lock.json` 固定。安装器与压缩包包含时间和工具生成的元数据，请为每次构建重新计算摘要。

`app/asar/` 以应用实际运行的 JavaScript 和资源为准，`app/resources/` 保存界面与技能等文件。第三方运行时及原生绑定来自完整载荷。桌面维护覆盖文件位于 `carb-work/overlay/`，同一处功能修改应与快照同步。旧基包流程见 [carb-work 说明](../carb-work/README.md)。

## macOS 两种处理器

使用上一步准备好的桌面载荷，在 Windows 上为两个架构分别打包。`build-mac.py` 会核对下载依赖的摘要，替换终端和钥匙串组件、重建 ASAR、签名并检查原生程序。将 `RCODESIGN` 环境变量设为 `rcodesign` 可执行文件的完整路径。本版使用 apple-codesign 0.29.0。

将下列文件放入 `.build/mac-deps/`。依赖版本与摘要固定在构建脚本中。

- 来自 [Electron 43.4.0](https://github.com/electron/electron/releases/tag/v43.4.0) 的 `electron-v43.4.0-darwin-arm64.zip` 和 `electron-v43.4.0-darwin-x64.zip`。
- 使用 `npm pack --ignore-scripts --pack-destination .build/mac-deps node-pty@1.2.0-beta.15 @napi-rs/keyring-darwin-arm64@1.3.0 @napi-rs/keyring-darwin-x64@1.3.0` 取得三个 npm 归档。

```powershell
foreach ($cpu in @('arm64', 'x64')) {
    python carb-work/tools/build-mac.py .build/Carb-5.7.0 .build/mac-deps ".build/mac-$cpu" "dist/mac-5.7.0/Carb-5.7.0-mac-$cpu.zip" $env:RCODESIGN --arch $cpu
    if ($LASTEXITCODE) { throw "macOS $cpu build failed" }
}
python scripts/verify-mac-release.py dist/mac-5.7.0
```

验证脚本会重新打开两个 ZIP，依次检查软链接、执行权限、Mach-O 架构、代码页、资源签名记录、ASAR 头和每个成员的内容。产物采用临时签名。Apple Developer ID 签名、公证和真机验证仍需在具备相应条件的环境完成。

## Android

构建步骤、包名、工具版本、证书指纹和离线文档测试见 [Android 说明](../android/README.md)。发布前应对签名后的 APK 运行 `apksigner verify --verbose --print-certs` 和 `zipalign -c -P 16 4`，并分别验证旧版覆盖安装和全新安装。
