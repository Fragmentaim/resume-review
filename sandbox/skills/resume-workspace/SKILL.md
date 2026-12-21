---
name: resume-workspace
description: 需要核对简评工作区中的原始页图、候选稿或同事刚完成的修改时使用。
---

原始页图在 `/work/original/page-1.png` 等文件中。核对原文时使用 view_resume 查看原始页面，使用 get_ocr_blocks 定位段落。

候选稿由四位成员共享。用 Read 打开 `/work/draft/resume.html` 和 `/work/draft/resume.css` 查看当前文件。收到同事的修改通知后，重新读取相关文件。检查排版时用 render_draft 查看实际渲染结果。

临时文件放在 `/work/tmp`，不要把它当作候选稿提交。
