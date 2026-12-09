# 系统设计

## 对象与模块

| 模块 | 责任 |
| --- | --- |
| `httpapi.Server` | 处理请求格式、Cookie 身份和访问权限，返回 JSON 或 SSE。URL 参数在这一层解析。 |
| `account.Service` | 账号注册和身份验证、会话签名、管理员状态修改。 |
| `resume.Service` | 管理简历与不可变版本、批量读取版本页图、分配当前简历的版本号。 |
| `workflow.Service` | 保持任务状态，分配工作线程，并行执行审阅并汇总评分。任务和事件在 PostgreSQL 中持久化。 |
| `agent.Engine` | 组装角色的 Skill 和 Eino 工具，调用各角色的模型，记录每次请求结果。 |
| `render.Service` | 接收 PDF，生成页图。将 HTML/CSS 静态渲染为 PDF 和页图。 |
| `postgres` | GORM 记录映射、连接池和首次启动的建表。 |

React 负责上传、版本选择、页图定位、评审进度、对比和后台。Go 在运行任务时读取页图一次，多个审阅角色共享同一批图像的数据，各自独立调用模型。工具参数由业务层校验。文件写入和数据库写入间的失败会清理相应的暂存资产。

## 数据关系

`users` 1:N `resume_documents` 1:N `resume_versions`。同一简历的 `version_no` 唯一，人工上传或 AI 改稿可以保存 `parent_version_id`。每次评审针对一个固定版本，生成稿任务指向一份已完成的评审和自己的输出版本。

| 表 | 字段 | 用途 |
| --- | --- | --- |
| `users` | id, email, password_hash, role, enabled, created_at | 登录和角色。email 唯一。 |
| `resume_documents` | id, owner_id, title, created_at, updated_at | 简历归属和最近修改顺序。 |
| `resume_versions` | id, document_id, version_no, parent_version_id, source, pdf_key, html_key, css_key, render_id, generated_by_run_id, created_at | 一份简历的版本、来源及持久化文件键。 |
| `resume_pages` | version_id, page_no, image_key, width, height | 按页预览和坐标定位。版本 ID 和页码共同标识一页。 |
| `workflow_runs` | id, version_id, kind, source_review_run_id, review_context, status, scores, error_message, last_event_seq, result_version_id, created_at, started_at, finished_at | 审阅和改稿任务。保存提交的补充信息、结果及事件游标。 |
| `review_findings` | id, run_id, agent, deduct_points, payload, created_at | 每条评审意见或岗位匹配证据。 |
| `run_events` | run_id, seq, event_type, payload, created_at | SSE 推送和断线重放。任务 ID 和序号共同标识一次事件。 |
| `model_calls` | id, run_id, agent, provider, model, status, started_at, latency_ms, error_code, error_message | 记录每次模型请求及安全归纳后的失败原因。 |

模型会话只在当前任务内使用。后续复评由版本页图和保存的补充信息构造一次新任务。改稿读取已保存的评审意见。

## API

| 方法与路径 | 用途 |
| --- | --- |
| GET `/api/auth/config` | 返回当前登录方式。 |
| POST `/api/auth/register` | 密码模式下注册并设置会话 Cookie。 |
| POST `/api/auth/code` | 邮箱模式下发送一次性验证码。 |
| POST `/api/auth/login` | 使用当前方式验证身份并设置会话 Cookie。 |
| POST `/api/auth/logout` | 清除会话 Cookie。 |
| GET `/api/auth/me` | 读取当前身份。 |
| POST `/api/documents` | 上传 PDF，创建独立简历 V1。表单字段为 `file`、可选 `title`。 |
| GET `/api/documents` | 列出自己的简历及最近版本。 |
| GET `/api/documents/{id}` | 读取一份简历的版本、页面与历史任务。 |
| POST `/api/documents/{id}/versions` | 为简历上传新版本。表单字段为 `file`、可选 `parentVersionId`。 |
| GET `/api/versions/{id}/file` | 读取 PDF，或通过 `pageNo` 读取页图。加 `download=1` 下载。 |
| POST `/api/reviews/run` | 建立评审任务并返回 SSE。 |
| POST `/api/drafts/run` | 根据已完成的评审建立改稿任务并返回 SSE。 |
| GET `/api/runs/{runId}` | 读取任务快照、意见和事件游标。 |
| GET `/api/runs/{runId}/events?after=seq` | 从指定序号之后恢复 SSE。 |
| GET `/api/admin/users` | 筛选、分页查找账号。 |
| PATCH `/api/admin/users/{id}/status` | 启停账号，提交 `enabled` 布尔值。 |
| GET `/api/admin/model-calls` | 按模型、状态、角色或任务 ID 分页查询模型调用。 |

评审和改稿使用 AG-UI RunAgentInput 的 `threadId`（简历 ID）、`runId`（客户端 UUID）与 `forwardedProps`。评审属性为 `versionId` 和 `reviewContext`，改稿属性为 `sourceReviewRunId`。重复提交同一个任务 ID 和相同的输入会重新订阅同一个任务；输入不同会返回 409。

## 工具、评分与事件

| 角色 | 工具 |
| --- | --- |
| 排版审阅 | `add_layout_finding(priority, problem, deductPoints, anchors?, pageNo?, bbox?)` |
| 内容审阅 | `add_content_finding(priority, problem, deductPoints, suggestion?, anchors?, pageNo?, bbox?)` |
| 岗位匹配 | `add_job_match_result(requirement, kind, status, reason, evidence?)` |
| 改稿 | `read_file(name)`、`write_file(name, content)`、`edit_file(name, oldText, newText)`、`render_resume()`、`select_render(renderId)` |

评审开始时，Go 用 Poppler 提取 PDF 文字坐标，按项目符号、缩进和行距合并能确认的续行。Agent 收到页图和带编号的文字索引，通过 `anchors` 选择 `blockId`，也可附上唯一的 `quote` 缩小范围。Go 生成 `locations`，同一条意见可以画多个框并扣分一次。岗位证据可通过 `evidence[].anchor` 定位。视觉区域和未能提取文字的页可使用 `pageNo` 与 `bbox`。页码从 1 开始，`bbox` 包含 `x`、`y`、`width`、`height`，以页面左上角为原点，取页宽和页高的比例。

岗位结果以必需 3、常规 2、加分 1 加权，各自按满足 1、部分满足 0.5、证据不足或未满足 0 计价值。只有硬门槛时不显示匹配百分比。新版本复评用相同的上下文计算对比。

SSE 按顺序发出 AG-UI 的 `RUN_STARTED`、角色对应的 `STEP_STARTED` 和 `STEP_FINISHED`，以及最终的 `RUN_FINISHED` 或 `RUN_ERROR`。`CUSTOM` 事件 `resume.finding` 携带已保存的意见，`resume.rendered` 告知用户工作区已生成一次实际预览。事件与对应状态在一个事务里提交，客户端断开时后台任务继续运行。 [AG-UI 事件规范](https://docs.ag-ui.com/concepts/events)
