# Windows 更新与验证

首次引导或“设置 → 检查更新”可以选择自动更新或手动更新。自动模式在工作台就绪后检查新版本，在没有活动任务且电脑空闲时尝试安装。手动模式由用户发起检查，下载完成后等用户确认重启。可随时点“下载最新版本”打开发行页。

## 从旧版本升级

5.6.15 及沿用旧更新器的客户端只接受 Gitee 对应仓库的发行附件。请先从 [5.7.0 发行页](RELEASE-v5.7.0.md)下载并核对完整安装包，退出 Carb 后覆盖安装。使用 ZIP 时解压到新目录。安装器精确清理已停用的购买脚本、配置和样式，保留个人资料、历史记录和工作目录。

## 卸载与资料保护

安装版和便携版默认会使用同一份个人资料。Windows 卸载器会单独询问是否永久删除资料，默认选择“否”。从托盘启动卸载也会进行这一步确认。常规静默卸载或隐藏所有提示时会保留资料。确认删除前请先备份必要的对话、设置和工作副本。

## 清单与镜像

- 5.7.0 起，客户端读取 Gitee `hiupac/card` 的 `master` 分支 `release/windows-x64-current.json`，并在首选来源不可用、过旧或与当前版本相同时检查 GitHub `HIUPAC/Carb` 的 `main` 分支 `release/windows-x64.json`。必要时回退至 Gitee 原始文件。单个来源的请求上限为 7.5 秒。
- 两边均保存 `release/windows-x64-X.Y.Z.json` 和 `release/artifacts-X.Y.Z.json`。Gitee 上旧客户端专用的 `release/windows-x64.json` 继续指向最后一次在 Gitee 完整提供安装器的 5.6.14。这样旧客户端不会收到无法处理的跨站安装器。
- 只接受正式的三段版本号、Windows x64 平台和固定发布仓库。单文件下载的路径须与版本、标签和文件名一致。Gitee 分卷须按编号连续，分卷和完整安装包均须通过长度与 SHA-256 校验。下载未完成或校验失败时不会运行安装器。
- SHA-256 可用于核对文件一致性。5.7.0 的 Windows 安装器未使用 Authenticode 签名。

## 发布检查

先构建并验证安装包和便携包，上传到发行草稿，核对文件摘要，再发布与对应标签一致的代码和下载清单。发布后从两个仓库重新读取清单，检查发行页和各平台链接。

```powershell
npm run check
npm run check:windows
node .\carb-work\tools\verify-native-update-handoff.mjs
python .\scripts\test-upgrade-idle.py
python .\scripts\test-uninstall-profile.py --iscc $env:ISCC
```

`check:windows` 使用隔离的临时资料目录打开已准备好的实际应用，检查设置入口、版本显示和手动更新偏好。原生交接测试使用独立的 Inno Setup 测试载荷。卸载测试以一次性目录和标记文件验证六种选择及静默行为。
