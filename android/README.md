# Carb for Android

这是 Carb 的 Kotlin 和 Jetpack Compose 客户端。包名为 `com.icewheel.carb`，最低运行版本为 Android 8.0（API 26）。工程保留早期 Flair 代码的内部命名空间 `com.flair.personal`、本地数据库和密钥别名，以便已安装用户升级。

## 开始使用

从[发行页](https://github.com/HIUPAC/Carb/releases/tag/v5.7.0)下载 `Carb-5.7.0-android.apk`，并核对[文件摘要](../release/SHA256SUMS.txt)。设置头像、用户名和外观后即可进入应用。选择“模型设置”，添加服务商、HTTPS 地址和 API Key。可选的日历与工作目录授权在使用相应功能时申请。

- 手机端支持文档、笔记、源文件、日历提醒和工作目录。模型请求直接使用用户配置的服务。服务商的额度和费用以各自的账户为准。
- 在“设置 → 设备验证”可在本机生成并检查 Word、Excel 和 PowerPoint 文件。Office 生成器需要支持 Web 消息的系统 WebView。
- 在“文件”中可预览 Carb 生成的 PDF，支持翻页和放大。预览按页读取，文件上限为 32 MiB。外部导入的 PDF 交给兼容阅读器打开。
- 密钥通过 Android Keystore 保护。更换服务地址或协议时需重新输入密钥。应用关闭系统备份，请在卸载或清除应用数据前另存需要的文件。

## 开发

使用支持 Java 21 字节码的 JDK、Android SDK Platform 37、Build Tools 36.0.0 和仓库中的 Gradle 9.3.1 Wrapper。本版使用 Android Studio 随附的 JBR 25 构建。通过 `ANDROID_HOME` 或本地 `local.properties` 指定 SDK 目录。Windows 上如 Gradle 测试进程无法载入 `GradleWorkerMain`，可将 `GRADLE_USER_HOME` 指向仅含英文字符的目录。

在本目录执行下列命令。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintRelease
.\gradlew.bat :app:assembleRelease
```

macOS 和 Linux 下使用 `./gradlew`。调试包名带 `.debug` 后缀，可与发行包同时安装。未签名包在 `app/build/outputs/apk/release/app-release-unsigned.apk`。

## 签名与升级

维护者在本地通过 `Sign-Release.ps1` 指定已有密钥库、密码文件和新的输出路径。脚本会对齐 APK，完成签名后验证证书和 16 KiB 对齐。输出目录需提前创建。密钥库、口令和 SDK 路径都应放在仓库之外。

正式发布证书的 SHA-256 指纹为 `bd1a18b72e417ef458a56135fbfb07635fa2a43351025e8a87988f33a84e9ea1`。覆盖旧版时请保持应用 ID 和证书一致，并递增 `versionCode`。自行构建的版本请使用自己的签名与包名。

## 第三方组件

离线 Office 渲染器和技能资源随 APK 分发。参见[组件声明](app/src/main/assets/licenses/THIRD_PARTY_NOTICES.md)、[许可证文本](app/src/main/assets/licenses/THIRD_PARTY_LICENSES.txt)和各资源子目录的授权文件。
