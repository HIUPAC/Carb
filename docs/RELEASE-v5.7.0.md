# Carb 5.7.0 · 2026-12-15

Carb 5.7.0 移除了应用内的积分购买功能。Windows 提供安装版和便携版，macOS 提供两种处理器的预览版，Android 支持覆盖升级。

## 下载

| 设备 | 官方下载 | 文件大小 |
| --- | --- | ---: |
| Windows x64 安装版 | [Carb-Setup-5.7.0-win-x64.exe](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-Setup-5.7.0-win-x64.exe) | 174.6 MiB |
| Windows x64 便携版 | [Carb-5.7.0-win-x64-portable.zip](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-win-x64-portable.zip) | 220.9 MiB |
| Mac · Apple 芯片（M 系列） | [Carb-5.7.0-mac-arm64.zip](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-mac-arm64.zip) | 211.5 MiB |
| Mac · Intel 处理器 | [Carb-5.7.0-mac-x64.zip](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-mac-x64.zip) | 214.2 MiB |
| Android 8.0 及以上 | [Carb-5.7.0-android.apk](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-android.apk) | 10.1 MiB |

[SHA-256 校验值](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/SHA256SUMS.txt) · [各平台文件清单](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/artifacts-5.7.0.json) · [GitHub 发行页](https://github.com/HIUPAC/Carb/releases/tag/v5.7.0) · [Gitee 发行页](https://gitee.com/hiupac/card/releases/tag/v5.7.0)

## 这次有哪些改进

- 桌面版移除积分购买页面及其网络配置。Windows 安装程序会清理旧版留下的购买脚本和样式。Android 移除充值、买断及支付回跳入口。第三方模型服务仍按各自的规则计费。
- Windows 检查更新时会尝试 Gitee 和 GitHub。更新器核对仓库、版本、文件名、大小及 SHA-256。设置中可切换自动或手动更新，也可以直接打开发行页。
- Android 更换模型服务地址或协议时需要重新输入 API Key。新保存的密钥会绑定对应的连接，切换服务时不会沿用旧连接的密钥。
- Android 支持直接预览、翻页和放大 Carb 生成的 PDF。没有外部阅读器时，点击“打开”也能查看。改进了系统 WebView 异常退出时的提示和旧版 Android 的主题兼容性。

## 安装与升级

- **Windows** 先保存工作并退出 Carb。旧版只识别 Gitee 上的完整更新，首次升至 5.7.0 请手动运行安装包。使用便携版时，请解压到新目录后运行 `Carb.exe`，避免旧脚本残留。卸载程序默认保留资料，永久删除需要单独确认。安装程序未做 Authenticode 签名，下载后请核对摘要。
- **macOS 12 及以上** 在“关于本机”查看芯片类型，下载对应 ZIP 并解压，将 `Carb.app` 放到“应用程序”。预览版采用本地临时签名，尚未通过 Apple 公证，系统可能阻止启动。两份归档已核对处理器架构、签名摘要、资源与可执行权限，尚未进行 Mac 真机启动验证。
- **Android** 使用原发布证书签名，包名 `com.icewheel.carb`，版本号 `50700`。已在 Android 15 模拟器验证从 5.6.17 覆盖安装。若提示签名不一致，请保留原应用和数据，先确认安装包来源。

下载请选上表的应用文件。发行页自动附带的源码压缩包用于开发。

## 文件校验

在下载目录中，Windows 可运行 `Get-FileHash -Algorithm SHA256 -LiteralPath .\Carb-Setup-5.7.0-win-x64.exe`。macOS 可运行 `shasum -a 256 Carb-5.7.0-mac-arm64.zip`，Intel 版请替换文件名。将结果与下列同名文件的摘要逐字比较。

~~~text
29884b987b9a9a0d820b7898e5fd1730c10785d801a8b1f29446689e7255fd3c  Carb-Setup-5.7.0-win-x64.exe
56fb9d9f08b8e9644cc0d2bffb846a6fc1f63cb656f3d81ef4cdedd9fd0316d0  Carb-5.7.0-win-x64-portable.zip
337938226ab06b3e79753dad2fc3bbff745f716d9eeb63dd5c7934b97189d372  Carb-5.7.0-mac-arm64.zip
402c9858674e129c400f9d746861652c04196932f2ffa5679523e6fc36a8c1ee  Carb-5.7.0-mac-x64.zip
e0dda156d196134bbeb2364a4a9f8956795d68584a213844a384329a9b4ddd89  Carb-5.7.0-android.apk
~~~

Android 发布证书的 SHA-256 指纹为 `bd1a18b72e417ef458a56135fbfb07635fa2a43351025e8a87988f33a84e9ea1`。

Windows 构建与升级说明见[构建指南](BUILD.md)和[更新机制](WINDOWS-UPDATES.md)。Android 构建步骤见[移动端说明](../android/README.md)。
