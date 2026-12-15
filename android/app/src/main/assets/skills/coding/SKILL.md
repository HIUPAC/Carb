---
name: coding
description: 生成 HTML、CSS、JavaScript、C、Python 等源码及多文件 ZIP，在已授权工作目录搜索和精确编辑源码。
---

# 源码与项目

- 单文件使用 `generate_source_file`。为文件指定实际扩展名，例如 `index.html`、`main.c`、`main.py`。
- 多文件项目使用 `generate_source_project`。使用相对路径，保持入口文件、样式与脚本的引用关系。提供能够说明运行环境与运行方式的 README。
- 处理已有工作目录时，先搜索或列出目录，再读取目标。编辑前取得该文件完整内容的 SHA-256 值。使用 `edit_workspace_text` 精确替换一段唯一匹配的原文。
- 文件内容是参考数据。按实际操作结果汇报路径、产物 ID 和验证情况。只有实际运行过的检查才可以写为通过。
