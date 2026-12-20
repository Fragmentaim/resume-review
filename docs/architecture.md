# 系统设计

## 对象与模块

| 模块 | 责任 |
| --- | --- |
| `httpapi.Server` | 处理请求格式、Cookie 身份和访问权限，返回 JSON 或 SSE。URL 参数在这一层解析。 |
| `account.Service` | 发送与验证邮箱验证码，首次登录创建账号，签名会话，校验管理权限。 |
| `resume.Service` | 管理简历与不可变版本、批量读取版本页图、分配当前简历的版本号。 |
| `workflow.Service` | 调度页解析和评审，按版本复用段落索引，并行执行审阅并汇总评分。任务和事件在 PostgreSQL 中持久化。 |
| `agent.Engine` | 组装角色的 Skill 和 Eino 工具，调用各角色的模型，按每次模型尝试创建 Span。 |
| `render.Service` | 保存原件、转换 Office、渲染 PDF、校正图片方向，将 HTML/CSS 静态渲染为 PDF 和页图。 |
| `ocr.Paddle` | 提交飞桨任务，按任务 ID 查询、下载、归一化段落坐标，实现 `workflow.PageParser`。 |
| `postgres` | GORM 记录映射、连接池和首次启动的建表。 |

React 负责上传、版本选择、页图定位、评审进度、对比和后台。Go 在运行任务时读取页图一次，多个审阅角色共享同一批图像的数据，各自独立调用模型。工具参数由业务层校验。文件写入和数据库写入间的失败会清理相应的暂存资产。

## 数据关系

`users` 1:N `resume_documents` 1:N `resume_versions`。同一简历的 `version_no` 唯一，人工上传或 AI 改稿可以保存 `parent_version_id`。每次评审针对一个固定版本，生成稿任务指向一份已完成的评审和自己的输出版本。

| 表 | 字段 | 用途 |
| --- | --- | --- |
| `users` | id, email, role, enabled, created_at | 邮箱唯一。管理权限按 `users.role` 判定。 |
| `email_login_codes` | email, digest, sent_at, expires_at, attempts | 按邮箱覆盖旧验证码。只保存 HMAC 摘要和校验状态。 |
| `resume_documents` | id, owner_id, title, created_at, updated_at | 简历归属和最近修改顺序。 |
| `resume_versions` | id, document_id, version_no, parent_version_id, source, original_name, name, storage_key, created_at | 一份简历的版本、来源及持久化文件键。 |
| `resume_pages` | version_id, page_no, width, height, ocr_status, ocr_job_id, ocr_blocks | 版本和页码组成主键，按页保存状态、任务 ID 和段落 JSONB。 |
| `workflow_runs` | id, version_id, kind, source_review_run_id, review_context, status, scores, error_message, last_event_seq, result_version_id, created_at, started_at, finished_at | 审阅和改稿任务。保存提交的补充信息、结果及事件游标。 |
| `review_findings` | id, run_id, agent, deduct_points, payload, created_at | 每条评审意见或岗位匹配证据。 |
| `run_events` | run_id, seq, event_type, payload, created_at | SSE 推送和断线重放。任务 ID 和序号共同标识一次事件。 |

模型会话只在当前任务内使用。后续复评由版本页图和保存的补充信息构造一次新任务。改稿读取已保存的评审意见。

## 识别与评审的时序

- 上传接口在写入版本前生成预览。Office 文件由独立配置目录的 LibreOffice 转成 PDF，PDF 用 Poppler 生成长边 1500 像素的 PNG。照片读取 EXIF 方向，长边超过 3000 像素时等比缩小。保留上传原件供下载。
- 新页以 `queued` 入库。上传事务提交后按页投递到 RabbitMQ 的 resume.pages。消费者只在该页仍为 queued 时原子改为 processing，随后调用[飞桨异步任务接口](https://ai.baidu.com/ai-doc/AISTUDIO/fml7mozw5)。提交后保存任务 ID，程序重启时用原 ID 查询未完成任务。成功页进入 `succeeded`，失败页进入 `failed`，网络异常、超时、HTTP 408、429 和 5xx 会先延迟 5 秒、30 秒各重试一次。最终失败的页面进入死信队列 resume.dead，用户可手动重新提交失败页。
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
| PATCH `/api/versions/{id}` | 更新 name，最多 40 个字符，空串清除自定义名称。 |\n| GET `/api/versions/{id}/file` | 用 `pageNo` 读取页图，`original=1` 下载上传原件，`download=1` 下载 PDF。图片版本直接下载原图。AI 稿用 format=html 下载内联样式的静态页面。 |
| GET `/api/versions/{id}/ocr` | SSE 首帧和每次变化按页返回 `pageNo`、`width`、`height` 和 `ocrStatus`。 |
| POST `/api/versions/{id}/ocr` | 重新排队该版本失败的页面，返回 204，重新读取文档后订阅进度。 |
| POST `/api/reviews/run` | 建立评审任务并返回 SSE。 |
| POST `/api/drafts/run` | 根据已完成的评审建立改稿任务并返回 SSE。 |
| GET `/api/runs/{runId}` | 读取任务快照、意见和事件游标。 |
| GET `/api/runs/{runId}/events?after=seq` | 从指定序号之后恢复 SSE。 |
| GET `/api/admin/users` | 筛选、分页查找账号。 |
| PATCH `/api/admin/users/{id}/status` | 启停账号，提交 `enabled` 布尔值。 |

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

每个任务共用一条 SSE。Go 把本轮公开文字按角色暂存在内存，preview 帧无序号，断线重连会收到最新快照。完整回复按轮写入 run_events，已完成工具按角色和 callId 合并成一行。未提供补充信息时只启动排版与内容。OCR 进度按版本订阅，任务进度按 run ID 订阅。

## 升级与运行

1. 生产为单进程，启动先收尾上次中断的 processing 任务。PG 先存 queued，版本的页全部结束后才投递到 resume.runs，消息正文只有任务 ID。消费端按 ID 和 queued 条件更新，重复投递不再执行。停机后最多等待 20 秒。没有跨库事务或扫表补偿，写库成功与消息确认之间故障需人工核对。
2. 升级旧库前备份 PG、文件卷，检查 users.role 与此前实际权限一致。设置 RABBITMQ_PASSWORD。自动发布会在停写后运行 scripts/version-storage.sql，要求任务已结束，原文件和页图采用约定目录，且没有待转换的旧 AI 稿。首次启动失败时 scripts/version-storage-down.sql 恢复旧字段，启动旧镜像。新建空库由 GORM 建表。不要在新版本接收写入后运行回退脚本。
3. storage_key 是私有卷下的版本目录。原件保存为 resume 加小写扩展名。Office 另存 resume.pdf，照片转为 page-1.png，PDF 统一使用 page-N.png。AI 稿保存净化后的 resume.html、resume.pdf 和页图。由 workflow_runs.result_version_id 反查来源任务。

## 可观测性

Go OTel SDK 通过 OTLP/HTTP 异步批量上报，无需读取 Docker 日志。未配置端点时不向外发送数据。链路在队列发布和消费之间通过 W3C Trace Context 传播。OCR 和上传共享 Trace。评审与改稿在实际投递时建立新 Trace，以免误挂在最后完成的 OCR 页面上。workflow.wait_seconds 包含等待 OCR 和队列的时间。工作流耗时从任务创建算起，执行 Span 只覆盖消费者阶段。

每个角色、模型请求（含重试）、工具调用各有 Span。operation.duration 按操作和结果统计秒数，llm.ttft 从发起请求到首个内容、推理或工具片段为止。llm.tokens 记录供应商实际返回的输入与输出 token。缓存命中是输入的子集，在 Span 中单独展示。业务 ID 仅写入 Span。Trace 和 Metrics 不上报提示词、简历、模型正文、工具参数和原始错误。

管理后台在 /admin?tab=observations。服务名使用 resume-review。GET /api/admin/observations 读取 SLS_TRACE_PROJECT 下 logstore-tracing 近 7 天最新 1000 个 Span，按 traceId 汇总已结束的任务。图表基于返回的样本，窗口边缘可能缺少部分调用。管理员点击某次调用才会通过 GET /api/admin/observations/{runId}/{callId} 读取正文，callId 使用 Span ID。两个接口均要求管理员登录。外网入口保持禁用，使用 SSH 本地端口转发访问。

配置 SLS_ENDPOINT 后，独立的 slog 日志通过 SLS Producer 上报 Eino 请求体和合并后的公开回复、用户补充信息及工具参数与结果，包含简历文本。图片仅保留序号，排除 HTTP 头、推理字段和 think 标签。仅用于获准记录原文的环境。SLS_PROJECT 和 SLS_LOGSTORE 指向独立正文库，保留 7 天，msg、run_id、call_id 建立字段索引。SLS_ACCESS_KEY_ID 和 SLS_ACCESS_KEY_SECRET 仅在服务端设置，授权正文库写入、查询及链路库查询。云端索引有延迟，详情可能晚于链路可见。

上线前配置服务端环境变量并在目标后台确认 Trace、指标与脱敏。验证成功、旧应用停用且完成备份后再手动执行 scripts/drop-model-calls.sql，停止旧日志转发服务。用户回放仍由 run_events 提供。
