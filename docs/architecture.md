# 系统设计

## 模块化单体与模块内分层

[主应用](../src/main/java/cn/byfragments/resume/Application.java)运行在一个 Spring Boot 进程中。按业务划分包，每个包只引入用得上的层。Controller 接收 HTTP 请求，Service 执行业务规则，Mapper 负责 PostgreSQL 查询。外部识别与模型服务通过 Provider 接口接入。Spring 管理对象依赖、事务、HikariCP 连接池和 RabbitMQ 监听容器。

[全部类与字段](classes.md) ｜ [类图](uml/classes.puml) ｜ [上传与评审时序](uml/review-sequence.puml)

| 包 | 主要调用 | 职责 |
|---|---|---|
| account | AccountController → AccountService → UserMapper | 验证码校验与注册共用事务。发邮件在数据库操作之外执行 |
| document | DocumentController、VersionFileController → DocumentWorkflow、DocumentService → DocumentMapper、VersionMapper | 上传、版本管理、文件访问、识别投递和删除清理 |
| render | Renderer → Asset → Page | 将上传文件或草稿转换成 PDF、页图等产物 |
| parsing | PageQueue → OcrProvider、OcrMapper | 按页识别，更新数据库后通知 OcrController |
| team | TeamController → TeamService → TeamSession | 按版本管理会话，SandboxClient 发送指令，TeamCallbackController 接收沙箱回调 |
| revision | Drafts → Renderer、DocumentService | 生成预览、处理候选稿、保存正式版本 |
| observability | ModelProxy → ModelProvider | 转发模型响应，记录调用指标，按配置归档和查询 |
| common、config | RuntimeConfig、WebConfig、GlobalExceptionHandler、SseFeed | 环境配置、请求拦截、错误响应、连接管理 |

简历模块按职责分为五个包。`controller` 接收 HTTP 请求，`service` 中的 DocumentWorkflow 协调渲染、消息投递和清理，DocumentService 管理版本规则与事务。`mapper` 负责读写 PostgreSQL，`entity` 定义 Document 和 Version 的表映射，`dto` 定义列表、详情和上传结果。普通查询从控制器直接进入 DocumentService。

## 从用户动作看调用链

1. 浏览器请求进入 Tomcat。Spring Security 通过 HttpSessionSecurityContextRepository 恢复登录身份和权限，文档查询使用登录用户 ID 限定归属。
2. 上传先渲染文件，释放渲染许可后再调用 DocumentService.create 或 append。Spring 在方法返回调用方前提交事务。写库失败时清理新文件。提交后 PageQueue 先发出各页消息，再逐页检查确认。每页确认从发送后计时，超时 5 秒。队列与数据库不共享事务。渲染并发由 `document.render-concurrency` 设置，单实例默认 3。
3. Spring AMQP 监听器消费页任务，通过飞桨接口取得识别块。PageQueue.Changed 是进程内的刷新通知，OcrController 按版本过滤通知，通过 Reactor Flux 推送最新页状态列表。重连时重新查询，所有页面结束后关闭流。
4. 打开团队面板只读取快照。首次发消息才经 Unix 套接字唤起独立的 [SandboxApplication](../sandbox/src/main/java/cn/byfragments/resume/sandbox/SandboxApplication.java) 进程。主服务的 Tomcat 在 8080 接收用户请求，在 9741 接收凭据认证的团队回调。沙箱独立启动 Tomcat，在 9742 接收指令。CCCC 协调[四个角色](../sandbox/roles/)，[TeamMcp](../src/main/java/cn/byfragments/resume/team/mcp/TeamMcp.java) 用 @McpTool 声明七个工具。TeamProtocol 通过 MCP Java SDK 按角色注册无状态处理器，工具发现和执行使用相同的权限列表。每次回调由 Bearer 凭据绑定版本，角色来自请求路径。History 合并团队消息与执行记录，TeamSession 在首次连接和重连时发送完整快照。之后按团队记录、批注、岗位匹配、OCR 定位、草稿分别刷新，前端按顶层字段替换。慢连接只保留最新待处理通知，序号跳跃时重新读取完整快照。
5. 用户采纳候选稿后可以另存为新版本。保存会追加子版本。若用户已切到其他版本，后台完成的 AI 稿不会切走当前版本。

## 七张业务表

另有两张由 Spring Session JDBC 管理的基础设施表 `spring_session` 和 `spring_session_attributes`。登录时替换旧会话，保存 SecurityContext，其中包含用户和权限。User.getName() 返回用户 UUID，作为 spring_session.principal_name 的索引值。后续鉴权无需查询 users 表。Spring Session 按最近访问时间计算七天超时，WebConfig 为已认证的 API 请求刷新 Cookie。退出登录使当前会话失效。

PostgreSQL 触发器 revoke_user_sessions 在账号停用或角色实际变化时，按该用户 UUID 删除所有会话，直接执行 SQL 改角色同样生效。重新启用账号不会恢复已删除的会话。已建立的 SSE 连接不会被数据库删除动作直接断开，重连时重新鉴权。

| 表 | 主键 | 用途 |
| --- | --- | --- |
| users | id | 邮箱、角色、启停状态 |
| email_login_codes | email | 验证码摘要、发送时间、过期时间和尝试次数 |
| resume_documents | id | 所有者、标题和当前版本 |
| resume_versions | id | 文档、版本号、父版本、来源、显示名、原始文件名和存储目录 |
| resume_pages | version_id, page_no | 页尺寸、识别状态、服务商任务号和 OCR 段落 |
| annotations | id | 版本、提出人、段落编号、问题和忽略状态 |
| job_matches | id | 版本、岗位名和要求列表，每项包括要求、是否符合和理由 |

文件存储由版本的 storage_key 定位。成员直接编辑同一份 HTML 和 CSS，渲染后的候选快照与已采纳的快照分别保存在 draft/candidate 和 draft/current。revision 标识预览和用户确认的快照。审查流程由 Skill 指导，MCP 只向审查员开放提交权限。审查员可直接提交其他成员已渲染的最新稿，提交时校验源文件一致性。用户可继续要求修改，重新渲染成功后新稿替换旧稿，需再次提交，旧修订号无法采纳或拒绝新稿。采纳替换当前草稿，保存新版本才写入版本树并重新投递 OCR。

## API

| 方法与路径 | 行为 |
| --- | --- |
| GET /api/auth/csrf | 首次写操作前获取 XSRF-TOKEN Cookie，写请求通过 X-XSRF-TOKEN 头回传 |
| GET /api/auth/me | 当前登录用户 |
| POST /api/auth/code、/api/auth/login、/api/auth/logout | 邮箱验证与会话 |
| GET、POST /api/documents | 列出、创建简历 |
| GET /api/documents/{id}、POST /api/documents/{id}/versions | 查看简历、上传新版本 |
| PATCH、DELETE /api/documents/{id} | 重命名或删除本人简历及全部版本 |
| DELETE /api/versions/{id} | 保留子版本并上移一层，禁止单独删除最后一个版本 |
| PATCH /api/versions/{id}、PUT /api/versions/{id}/selection | 命名、切换当前版本 |
| GET /api/versions/{id}/pages/{page} | 预览 PNG 页图，页码从 1 开始 |
| GET /api/versions/{id}/pdf | 预览 PDF |
| GET /api/versions/{id}/html | 下载 AI 版本的 HTML |
| GET /api/versions/{id}/original | 下载上传原件 |
| GET、POST /api/versions/{id}/ocr | 识别进度 SSE、失败页重试 |
| GET /api/versions/{id}/team/events、preview | 团队快照与分项更新 SSE、候选页图 |
| POST /api/versions/{id}/team/send、stop | 发送消息或停止团队 |
| POST /api/versions/{id}/team/ignore | 传入批注 id 和布尔值 ignored |
| POST /api/versions/{id}/team/accept、reject、commit | 传入 revision，采纳、拒绝或保存草稿 |

团队任务来自 CCCC 的 `task_list`，随消息、工具活动和成员状态一起更新。顾问对话只显示用户收发的消息，群聊展示成员通信，单个成员的视图保留工具和工作记录。

文档和版本各自使用 MyBatis Plus BaseMapper。追加版本在同一事务内原子递增 last_version_no，写入新版本及页面。切换版本使用含用户归属条件的 UPDATE。只有删除单个版本时显式锁定简历主体。整份删除先按用户删除简历，再删除其所有版本并取回清理所需的文件信息。双向外键在事务提交时检查。

删除版本时在同一个数据库事务中更新父子关系和当前版本，由 PostgreSQL 外键级联移除批注、匹配记录和页面。当前版本被删除后优先回到父版本，否则选剩余版本中编号最大的版本。事务提交后由启动器清理该版本的容器和会话，应用移除文件。文件清理失败会返回提示并记录版本 ID。已上报的云端日志遵循独立的保留策略。

## 升级与运行

合并提交消息含 `[skip deploy]` 时只验证，不发布。生产环境使用 [release.yml](../.github/workflows/release.yml)。Java、前端和 CCCC 沙箱分别构建验证。GitHub Actions 将经过测试的 JAR、运行时和静态文件经 SSH 送到 ECS。ECS 复用 ACR 中按摘要固定的文档处理基础层，经内网推送新镜像，再按摘要部署。沙箱按对应源文件的 Git 索引摘要复用。部署脚本安装 systemd 启动器，更新应用并检查首页。升级时运行中的团队会停止，会话目录保留。

首次启动时，schema.sql 按现存最大版本号初始化 last_version_no，增加当前版本外键，把文档和版本间的外键检查延迟到提交时。迁移前应确认没有失效的当前版本指针，停止旧版本写入。脚本还会将三张子表已有的版本外键改为 ON DELETE CASCADE，已有记录保留。迁移需要表的变更权限，建议在低峰执行。

从旧任务表迁移前备份数据库、文件卷和配置，等待未完成任务结束。部署脚本停止旧服务并执行 teams.sql。验证批注、岗位卡片和新入口后，管理员在 PostgreSQL 执行 retire-runs.sql，并仅在旧队列空闲且无消息时删除 resume.runs。旧运行日志、评分与回放仅保留于备份。删除旧表后如需恢复旧系统，应使用匹配的备份。

## 可观测性

官方 OpenTelemetry Logback Appender 仅采集应用包 ERROR。Collector 在写入 SLS 前保留日志模板、异常类型和日志调用位置，移除参数与异常正文、堆栈。后台直接从日志库读取异常，详情内嵌在列表中，无需生成异常 Span。

配置 SLS 后，Compose 将主服务的 OTLP Logs 发往默认网络上的 jianping-logs:4319，Collector Contrib 通过 alibabacloud_logservice 写入正文库。独立运行主服务时需设置 OTEL_EXPORTER_OTLP_LOGS_ENDPOINT，指向同等过滤配置的 Collector。日志库需启用全文及 service 字段索引。新数据以独立的 lookup 属性检索，按请求标识精确校验。历史分片只读。

通过 OTEL_EXPORTER_OTLP_TRACES_ENDPOINT、OTEL_EXPORTER_OTLP_METRICS_ENDPOINT 和 OTEL_EXPORTER_OTLP_HEADERS 设置服务端上报。部署脚本从同一组环境变量为内部 Collector 配置云端出口。Claude Code 将 Trace、Metrics 发送到内部 collector:4318，沙箱不持有云端密钥。Java 服务继续直接上报 OCR、业务工具、队列、异常和进程事件。Hook 只监听会话生命周期和文件权限，拒绝访问仍上报。

模型代理保持 SSE 原始字节，使用独立 request-id 关联每轮输入、原生 llm_request Span 和 assistant_response 日志。后台使用 first_content_ms 统计首段内容耗时。没有关联 ID 的调用只展示摘要。回复经带团队认证的 /v1/logs 接收，按请求归档公开文本，不启用原始 API 报文采集。仅有工具调用的轮次可能没有回复正文。

管理员在 /admin?tab=observations 查看最近七天的调用。GET /api/admin/observations 从 SLS_TRACE_PROJECT 的 logstore-tracing 读取最新 1000 个相关 Span，正文按调用查询。启用 SLS_ENDPOINT 后，SLS_PROJECT 和 SLS_LOGSTORE 指向正文库，服务端使用 SLS_ACCESS_KEY_ID 和 SLS_ACCESS_KEY_SECRET。模型最近一次用户消息中的文本、公开回复、业务工具参数和文字结果可能包含简历内容。仅在获准记录这些内容的环境启用。图片数据和模型认证头不写入正文库。
