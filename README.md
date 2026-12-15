# Carb

**把 AI 带进你的桌面工作。**
联系方式：QQ：3537963521  WX：IUPAC2816
Carb 是可以连接自选模型的 AI 工作台。在电脑上打开项目、处理文件并审查改动，也可以在 Android 手机上生成文档、整理笔记和设置提醒。

<p align="left">
  <a href="https://github.com/HIUPAC/Carb/releases"><strong>查看所有版本与安装包 →</strong></a>
  &nbsp;·&nbsp;
  <a href="https://houpac.top/">产品与联系</a>
</p>

## 下载 Carb 5.7.0

本版移除了应用内积分购买功能。模型服务由你自行选择，费用和额度由相应服务商管理。

| 平台 | 应用下载 |
| --- | --- |
| Windows x64 | [安装版 · EXE](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-Setup-5.7.0-win-x64.exe) · [便携版 · ZIP](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-win-x64-portable.zip) |
| macOS 12 及以上 · 预览版 | [Apple 芯片](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-mac-arm64.zip) · [Intel 处理器](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-mac-x64.zip) |
| Android 8.0 及以上 | [APK 安装包](https://github.com/HIUPAC/Carb/releases/download/v5.7.0/Carb-5.7.0-android.apk) |

[5.7.0 安装与升级说明](docs/RELEASE-v5.7.0.md) · [SHA-256 文件校验](release/SHA256SUMS.txt) · [提交反馈](https://github.com/HIUPAC/Carb/issues)

## Carb 能做什么

- **围绕本地项目工作**：打开一个文件夹，在对话、文件查看、终端和变更审查之间保持同一项目上下文。
- **连接你选择的模型**：使用支持的 API 协议或独立 CLI；服务、账号、密钥、用量及网络由用户自行配置。
- **让任务产生实际文件**：按任务读取资料、修改项目文件、运行工具，并检查输出位置和内容。
- **查看过程与改动**：检查任务进度和文件差异，按提示处理命令或文件操作授权。
- **按需要扩展流程**：使用内置技能，或导入本地技能文件夹和 ZIP；也可配置受支持的 MCP 服务。

Carb 不附带通用大模型或模型额度。可用能力取决于所选服务、CLI、技能和 MCP 配置。

## 版本与推送记录

历史推送时间取自 GitHub 的公开发行记录，统一显示为北京时间（UTC+8）。

| 版本 | 推送时间（北京时间） | 本次修改 | 文件与下载 |
| --- | --- | --- | --- |
| 5.7.0 | 2026-12-15 | 移除积分购买，完善桌面更新和卸载保护，新增两种 Mac 预览版与 Android 本地 PDF 预览 | [查看 5.7.0 发行](https://github.com/HIUPAC/Carb/releases/tag/v5.7.0) |
| 5.6.15 | 见发行页 | 合并并发检查点，减少技能与模型目录的重复读取，加快流式回复处理 | [查看 5.6.15 附件](https://github.com/HIUPAC/Carb/releases/tag/v5.6.15) |
| 5.6.14 | 2026-11-24 23:59:20 | 修复窗口启动失败与渲染进程崩溃后的恢复，完善本地核心服务启动重试 | [查看 5.6.14 附件](https://github.com/HIUPAC/Carb/releases/tag/v5.6.14) |
| 5.6.13 | 2026-11-17 16:01:53 | 设置新增「联系我们」和「检查更新」网页入口，支持中文、日文和英文；同步 5.6.13 应用快照与发布资料 | [查看 5.6.13 附件](https://github.com/HIUPAC/Carb/releases/tag/v5.6.13) |
| 5.6.12 | 2026-11-17 16:00:55 | 首次整理发布 Carb Windows x64 安装版与便携包，附 SHA-256 校验值、发行清单和许可资料 | [查看 5.6.12 附件](https://github.com/HIUPAC/Carb/releases/tag/v5.6.12) |

各版本说明中列出对应的下载方式与校验资料。

- [5.7.0 发行说明](docs/RELEASE-v5.7.0.md)
- [5.6.15 发行说明](docs/RELEASE-v5.6.15.md)
- [5.6.14 发行说明](docs/RELEASE-v5.6.14.md)
- [5.6.13 发行说明](docs/RELEASE-v5.6.13.md)
- [5.6.12 发行说明](docs/RELEASE-v5.6.12.md)
- [完整修改记录](CHANGELOG.md)

## 安装

- **Windows** 先保存工作并退出 Carb。旧版首次升级请手动运行安装程序，或把便携包解压到新目录后运行 `Carb.exe`。安装器未做数字签名。两个版本共用当前用户的资料目录。卸载时默认保留资料，确认永久删除前请先备份。
- **Mac** 在“关于本机”查看处理器类型，解压对应版本并将 `Carb.app` 移到“应用程序”。两种构建均采用本地临时签名，尚未进行 Apple 公证或 Mac 真机启动验证。
- **Android** 下载安装 APK，旧版可使用同一证书的应用覆盖升级。首次启动可先设置资料和外观，随后在设置中连接模型。查看 [Android 使用和构建说明](android/README.md)。

## 仓库内容

仓库包含 Android 客户端工程、桌面端 JavaScript 与资源快照、运行载荷准备工具和发布资料。桌面端的完整 Electron 运行时、原生模块和第三方依赖随发行包提供。原始 TypeScript／TSX 工作区未包含在此快照中。

| 路径 | 内容 |
| --- | --- |
| `android/` | Kotlin 和 Jetpack Compose 客户端、单元测试及签名脚本 |
| `app/` | 发布快照、内置资源及文件指纹 |
| `carb-work/overlay/` | 当前维护覆盖代码和资源 |
| `carb-work/tools/`、`scripts/` | 快照校验、载荷准备及维护工具 |
| `release/` | 当前版本元数据、摘要和安装器清单 |
| `docs/` | 使用说明、构建说明、发行说明与产品页 |
| `licenses/`、`THIRD_PARTY_NOTICES.md` | 开源许可和第三方声明 |

## 校验仓库

使用 Node.js 22 或更新版本，在仓库根目录运行。

```powershell
npm run check
```

该命令核对快照指纹、应用版本、发行摘要、下载地址和文档链接，并执行更新器与购买入口移除检查。平台构建、桌面实测和运行载荷准备步骤见[构建说明](docs/BUILD.md)。

## 许可

主程序沿用 Apache-2.0 并保留上游 NOTICE。第三方组件、商业 SDK、字体与内置技能可能适用各自的许可或使用条款。使用或分发前，请阅读 [许可说明](docs/LICENSING.md)、[第三方声明](THIRD_PARTY_NOTICES.md)和随发布包提供的许可文件。

## 问题与联系

使用问题或缺陷请提交[问题反馈](https://github.com/HIUPAC/Carb/issues)，并提供 Carb 版本、Windows 版本、复现步骤和相关日志；提交前请移除密钥、凭据及个人资料。
