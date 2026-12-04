# Carb 5.6.15 · Windows x64

Carb 缩短了多个任务同时启动时的等待。同一目录下同时提交 8 个任务，开工检查点所需的 Git 进程由 40 个降到 4 个，每个任务各自保存恢复点。

- 外接模型可以并行读取独立文件，按需打开指定技能。模型目录在同一连接内短时复用，手动刷新可立即重新获取。
- 流式回复在首段文字到达时显示，后续内容增量解析。4 个任务并发读取技能并接收流式回复时，同机优化前后的完成时间中位数由 452 毫秒降到 296 毫秒。测试使用本地模拟模型，线上耗时取决于网络与服务商。
- Windows 会话支持本地听写、文件预览和独立 Codex CLI 检测。外部写入冲突解除后，等待的 Codex 任务可继续执行。

## 下载与校验

| 文件 | 字节数 | SHA-256 |
| --- | ---: | --- |
| [Windows 安装包](https://github.com/HIUPAC/Carb/releases/download/v5.6.15/Carb-Setup-5.6.15-win-x64.exe) | 183150147 | `e2362455000a04b46239c77ed99e3d4c6e5f124fb276817f37d4e2306afdfecb` |
| [Windows 便携包](https://github.com/HIUPAC/Carb/releases/download/v5.6.15/Carb-5.6.15-win-x64-portable.zip) | 231713345 | `5871097d03a46a2923b5e9d0883dc1876283fc35aad52a3134c7b04ce0de8dd5` |

在 PowerShell 中使用 `Get-FileHash -Algorithm SHA256 -LiteralPath <文件路径>` 核对下载文件。安装包未签名。已有安装版可先从系统托盘退出 Carb，再运行安装包覆盖原目录。便携版请完整解压后运行 `Carb.exe`。两种版本均沿用 `%APPDATA%\CarbData` 用户资料目录。

安装包与便携包中的 14,052 个文件已逐一核验，隔离目录中的覆盖安装模拟也已通过。
