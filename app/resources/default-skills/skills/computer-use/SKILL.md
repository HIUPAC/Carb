---
name: computer-use
description: 操作用户指定的 Windows 桌面应用窗口，查看控件、填写表单、点击按钮并核实结果。Use for direct interaction with an open desktop application.
---

# Computer use

用户让你操作电脑时，先确认请求涉及的应用、窗口和目标。如果会话已提供适用的电脑操作工具，就用该工具。Windows 普通会话若有 shell 权限，可用本技能附带的辅助功能脚本操作可见窗口。沿用会话当前的权限模式及系统权限。命令被拒绝、控件受保护、窗口不在当前交互会话，或只提供文本回复时，说明具体受阻步骤。

## Windows 窗口操作

脚本位于本技能的 `scripts/window.ps1`。正式版服务的 `HARNESS_DEFAULT_SKILLS_DIR` 指向内置技能包目录。若代理未继承该变量，用技能目录的实际绝对路径。在 Carb API 会话的 `run_command`（cmd.exe）中，下例列出记事本窗口。

```cmd
powershell.exe -NoProfile -NonInteractive -File "%HARNESS_DEFAULT_SKILLS_DIR%\skills\computer-use\scripts\window.ps1" -Action Windows -ProcessName notepad
```

在 PowerShell 会话中可用 `$helper = Join-Path $env:HARNESS_DEFAULT_SKILLS_DIR 'skills/computer-use/scripts/window.ps1'`，然后执行 `& $helper -Action Windows -ProcessName notepad`。若运行的是 PowerShell 7，用 `powershell.exe -NoProfile -NonInteractive -File $helper` 调用 Windows PowerShell 以加载系统自带的 UI Automation。

1. 从返回的窗口标题选定目标，取它的 `processId` 和 `windowHandle`。使用 `-Action Inspect -ProcessId <PID> -WindowHandle <HWND>` 查看这个窗口内可见控件的名称、类型和操作。用 `-Offset 40` 等翻页。
2. 每次操作带上同一进程、窗口和上一步返回的 `-ControlKey <key>`。用 `-Action Invoke` 点击有 Invoke 操作的按钮。`-Action SetValue -Text "示例"` 填写普通文本框，包含 shell 特殊字符或多行的文本可通过 `-TextFile <本地UTF-8文本路径>` 传入。用 `-Action ReadValue` 核实指定控件的值。命令和工具输出会进入聊天记录，密码字段留给用户在应用里填写。
3. 操作后重新检查窗口、状态文本或目标控件的值。弹出的新窗口要重新选择。控件已变化时重新读取当前界面，依据实际结果判断是否需要重试。发消息、购买等对外操作须在请求授权范围内，遇到结果不明时先核实。

该脚本使用 Windows UI Automation。应用自行绘制且未暴露辅助功能的控件可能无法操作。已有的可视化电脑工具可以处理这类界面；若会话中没有此类工具，告知用户需要在哪个控件接手。
