# 工具用途

这些说明随对应工具的参数结构发送，使用方法见各角色的 SKILL.md。

{{define "tool/add_layout_finding"}}提交一处排版问题。用 blockIds 圈出段落，纯视觉问题用 pageNo 和 bbox。{{end}}

{{define "tool/add_content_finding"}}提交一条内容问题，可附原文段落编号和修改建议。{{end}}

{{define "tool/add_job_match_result"}}提交一条明确岗位要求的核对结果，简历证据用 blockIds，用户补充原文用 contextQuotes。{{end}}

{{define "tool/read_file"}}查看当前工作区的 resume.html 或 resume.css。{{end}}

{{define "tool/write_file"}}用 content 完整写入或覆盖 name 指定的文件。{{end}}

{{define "tool/edit_file"}}将 name 指定文件中只出现一次的 oldText 替换为 newText。{{end}}

{{define "tool/render_resume"}}用当前 HTML 和 CSS 生成 PDF，返回本次 renderId、页数、剩余渲染次数和页图。{{end}}

{{define "tool/select_render"}}核对事实和排版后，从已经查看的渲染结果中提交一个 renderId。{{end}}
