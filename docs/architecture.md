# 系统设计

## 对象与模块

| 模块 | 责任 |
| --- | --- |
| `httpapi.Server` | 处理请求格式、Cookie 身份和访问权限，返回 JSON 或 SSE。URL 参数在这一层解析。 |
| `account.Service` | 发送与验证邮箱验证码，首次登录创建账号，签名会话，校验管理权限。 |
| `resume.Service` | 管理简历与不可变版本、批量读取版本页图、分配当前简历的版本号。 |
| `workflow.Service` | 调度页解析和评审，按版本复用段落索引，并行执行审阅并汇总评分。任务和事件在 PostgreSQL 中持久化。 |
| `agent.Engine` | 组装角色的 Skill 和 Eino 工具，调用各角色的模型，记录每次请求结果。 |
| `render.Service` | 保存原件、转换 Office、渲染 PDF、校正图片方向，将 HTML/CSS 静态渲染为 PDF 和页图。 |
| `ocr.Paddle` | 提交飞桨任务，按任务 ID 查询、下载、归一化段落坐标，实现 `workflow.PageParser`。 |
| `postgres` | GORM 记录映射、连接池和首次启动的建表。 |

React 负责上传、版本选择、页图定位、评审进度、对比和后台。Go 在运行任务时读取页图一次，多个审阅角色共享同一批图像的数据，各自独立调用模型。工具参数由业务层校验。文件写入和数据库写入间的失败会清理相应的暂存资产。

## 数据关系

`users` 1:N `resume_documents` 1:N `resume_versions`。同一简历的 `version_no` 唯一，人工上传或 AI 改稿可以保存 `parent_version_id`。每次评审针对一个固定版本，生成稿任务指向一份已完成的评审和自己的输出版本。

| 表 | 字段 | 用途 |
| --- | --- | --- |
| `users` | id, email, role, enabled, created_at | 邮箱唯一。管理权限按 `EMAIL_ADMIN_EMAIL` 判定。 |
| `email_login_codes` | email, digest, sent_at, expires_at, attempts | 按邮箱覆盖旧验证码。只保存 HMAC 摘要和校验状态。 |
| `resume_documents` | id, owner_id, title, created_at, updated_at | 简历归属和最近修改顺序。 |
| `resume_versions` | id, document_id, version_no, parent_version_id, source, original_name, original_key, pdf_key, html_key, css_key, render_id, generated_by_run_id, created_at | 一份简历的版本、来源及持久化文件键。 |
| `resume_pages` | version_id, page_no, image_key, width, height, ocr_status, ocr_job_id, ocr_blocks | 版本和页码组成主键，按页保存状态、任务 ID 和段落 JSONB。 |
| `workflow_runs` | id, version_id, kind, source_review_run_id, review_context, status, scores, error_message, last_event_seq, result_version_id, created_at, started_at, finished_at | 审阅和改稿任务。保存提交的补充信息、结果及事件游标。 |
| `review_findings` | id, run_id, agent, deduct_points, payload, created_at | 每条评审意见或岗位匹配证据。 |
| `run_events` | run_id, seq, event_type, payload, created_at | SSE 推送和断线重放。任务 ID 和序号共同标识一次事件。 |
| `model_calls` | id, run_id, agent, provider, model, status, started_at, latency_ms, error_code, error_message | 记录每次模型请求及安全归纳后的失败原因。 |

模型会话只在当前任务内使用。后续复评由版本页图和保存的补充信息构造一次新任务。改稿读取已保存的评审意见。

## 识别与评审的时序

- 上传接口在写入版本前生成预览。Office 文件由独立配置目录的 LibreOffice 转成 PDF，PDF 用 Poppler 生成长边 1500 像素的 PNG。照片读取 EXIF 方向，长边超过 3000 像素时等比缩小。保留上传原件供下载。
- 新页以 `queued` 入库。工作线程用 `FOR UPDATE SKIP LOCKED` 领取一页并立即提交，随后调用[飞桨异步任务接口](https://ai.baidu.com/ai-doc/AISTUDIO/fml7mozw5)。提交后保存任务 ID，程序重启时用原 ID 查询未完成任务。成功页进入 `succeeded`，失败页进入 `failed`，只允许手动重新提交失败页。
- 每页只上传一张 PNG。设置 `layoutShapeMode=quad`、`layoutUnclipRatio=1.0`。图片开启方向检测和版面形变校正，关闭整页扭曲矫正。若检测出旋转，服务端同步旋转预览图。归一化四边形以校正后的页图左上角为原点。
- 评审任务可以提前入队。该版本仍在解析时不会占用评审线程。页面全部就绪后，评审和改稿共享同一份编号索引和页图。解析失败会给出具体页码，用户可重试失败页并重新发起评审。AI 选定的新版进入同一套页解析流程。
- 发验证码对邮箱主键执行一次带冷却条件的 UPSERT。数据库提交后发邮件，发信失败也保留 60 秒冷却。校验时只锁当前邮箱行，输错增加计数，成功把该码标为已用，验证和首次建号在同一事务内完成。

## API

| 方法与路径 | 用途 |
| --- | --- |
| POST `/api/auth/code` | 提交 `email`，发送 6 位验证码。 |
| POST `/api/auth/login` | 提交 `email` 与 `code`，验证身份并设置会话 Cookie。 |
| POST `/api/auth/logout` | 清除会话 Cookie。 |
| GET `/api/auth/me` | 读取当前身份。 |
| POST `/api/documents` | 上传文档或图片，创建独立简历 V1。表单字段为 `file`、可选 `title`。 |
| GET `/api/documents` | 列出自己的简历及最近版本。 |
| GET `/api/documents/{id}` | 读取一份简历的版本、页面与历史任务。 |
| POST `/api/documents/{id}/versions` | 为简历上传新版本。表单字段为 `file`、可选 `parentVersionId`。 |
| GET `/api/versions/{id}/file` | 用 `pageNo` 读取页图，`original=1` 下载上传原件，`download=1` 下载 PDF。图片版本直接下载原图。 |
| GET `/api/versions/{id}/ocr` | 按页返回 `pageNo`、`width`、`height` 和 `ocrStatus`。 |
| POST `/api/versions/{id}/ocr` | 重新排队该版本失败的页面，返回更新后的页状态。 |
| POST `/api/reviews/run` | 建立评审任务并返回 SSE。 |
| POST `/api/drafts/run` | 根据已完成的评审建立改稿任务并返回 SSE。 |
| GET `/api/runs/{runId}` | 读取任务快照、意见和事件游标。 |
| GET `/api/runs/{runId}/events?after=seq` | 从指定序号之后恢复 SSE。 |
| GET `/api/admin/users` | 筛选、分页查找账号。 |
| PATCH `/api/admin/users/{id}/status` | 启停账号，提交 `enabled` 布尔值。 |
| GET `/api/admin/model-calls` | 按模型、状态、角色或任务 ID 分页查询模型调用。 |

评审和改稿使用 AG-UI RunAgentInput 的 `threadId`（简历 ID）、`runId`（客户端 UUID）与 `forwardedProps`。评审属性为 `versionId` 和 `reviewContext`，改稿属性为 `sourceReviewRunId`。重复提交同一个任务 ID 和相同的输入会重新订阅同一个任务。输入不同会返回 409。

## 工具、评分与事件

| 角色 | 工具 |
| --- | --- |
| 排版审阅 | `add_layout_finding(priority, problem, deductPoints, blockIds?, pageNo?, bbox?)` |
| 内容审阅 | `add_content_finding(priority, problem, deductPoints, suggestion?, blockIds?)` |
| 岗位匹配 | `add_job_match_result(requirement, kind, status, reason, blockIds?, contextQuotes?)` |
| 改稿 | `read_file(name)`、`write_file(name, content)`、`edit_file(name, oldText, newText)`、`render_resume()`、`select_render(renderId)` |

段落保留服务返回的列表顺序，一个编号对应一个段落。工具传 `blockIds`，例如 `["P1-B07","P1-B09"]`。Go 在当前版本索引中获取段落位置，组成 `locations`。一条意见可跨页定位多段，只扣一次分。岗位证据的原文和位置由同一索引提供，`contextQuotes` 只能摘录用户补充的原文，单独标识来源。每条意见或岗位判断最多引用 8 处。仅排版的纯视觉区域可单独使用 `pageNo` 与 `bbox`（x、y、width、height 都为整页比例）。见[提示词与工具说明](../skills/README.md)。

岗位结果以必需 3、常规 2、加分 1 加权，各自按满足 1、部分满足 0.5、证据不足或未满足 0 计价值。只有硬门槛时不显示匹配百分比。新版本复评用相同的上下文计算对比。

SSE 按顺序发出 AG-UI 的 `RUN_STARTED`、角色对应的 `STEP_STARTED` 和 `STEP_FINISHED`，以及最终的 `RUN_FINISHED` 或 `RUN_ERROR`。`CUSTOM` 事件 `resume.finding` 携带已保存的意见，`resume.rendered` 记录渲染页数，`resume.activity` 展示分轮公开回复、模型错误、工具开始和结束、参数摘要、结果与毫秒耗时。文件正文、图片和模型推理字段不进入过程记录。事件与对应状态在一个事务里提交，客户端断开时后台任务继续运行。重连按最后的 `seq` 续读，历史回放从 0 读取相同的记录。 [AG-UI 事件规范](https://docs.ag-ui.com/concepts/events)
