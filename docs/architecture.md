# 系统设计

## 模块与调用方向

主服务和沙箱各有一个 Java 入口。主服务采用模块化单体，业务模块共享 PostgreSQL 事务和文件存储。只有需要隔离 Agent 文件访问和网络权限的部分才单独运行。源码在 [cn.byfragments.resume](../src/main/java/cn/byfragments/resume)。

| 用户动作 | 调用方向 | 责任边界 |
| --- | --- | --- |
| 邮箱登录 | Accounts → Sessions、LoginMail | Accounts 验证凭据与账号状态，Sessions 负责签名，LoginMail 负责投递 |
| 上传 | Documents → Renderer → ResumeStore → PageQueue | 文件渲染成功再提交事务，事务提交后按页投递 |
| 提问 | Teams → TeamSession → TeamGateway → Sandbox | 从登录用户和版本确定会话，网关只连接该版本的 Unix socket |
| 提交批注 | Sandbox → TeamGateway → TeamMcp → TeamData | 工具按角色授权，段落只能来自已绑定的版本 |
| 改稿 | TeamMcp → Drafts → Renderer | 渲染后由审查员核验，用户决定是否采纳，保存时再追加版本 |
| 查询调用 | Telemetry → Archive | 观测记录与业务库分离，管理接口查 SLS |

Application 显式组装对象。Sandbox 负责容器内的控制接口，Cccc 负责守护进程命令，History 根据文件变化合并 CCCC 和 Transcript 的记录。业务服务不执行模型提供的任意命令。

## 请求链路

1. React 调用 Java HTTP 服务。登录校验后，文档按 owner_id 过滤，版本通过所属文档确认归属。
2. 上传文件经 render 转成页图。ResumeStore 在同一事务内保存文档、版本和页面并更新当前版本。PageQueue 按页投递 RabbitMQ，消费者将识别状态、飞桨任务 ID 和文字块写回页面。只有暂时性失败才进入 5 秒和 30 秒的延时队列。
3. 打开版本时浏览器订阅 OCR 和团队两条 SSE。监听团队快照只读取数据库和持久化文件。首次发送消息时 Java 才通过私有 Unix socket 请求启动器创建对应版本的沙箱。
4. CCCC 托管四个角色。Claude Code 的模型请求由 Java 代理，业务 MCP 只访问启动时绑定的版本。角色指令见 [roles](../sandbox/roles/)，授权和参数检查在 [TeamMcp.java](../src/main/java/cn/byfragments/resume/TeamMcp.java)。
5. 文件变更触发沙箱更新 history.json 并通知 Java。浏览器重连时读取最新快照。聊天取最近 200 条，工具活动从成员 JSONL 提取。用户切换版本时重新订阅，已运行的工作不改变目标。

## 七张业务表

| 表 | 主键 | 用途 |
| --- | --- | --- |
| users | id | 邮箱、角色、启停状态 |
| email_login_codes | email | 验证码摘要、发送时间、过期时间和尝试次数 |
| resume_documents | id | 所有者、标题和当前版本 |
| resume_versions | id | 文档、版本号、父版本、来源、显示名、原始文件名和存储目录 |
| resume_pages | version_id, page_no | 页尺寸、识别状态、服务商任务号和 OCR 段落 |
| annotations | id | 版本、提出人、段落编号、问题和忽略状态 |
| job_matches | id | 版本、岗位名和要求列表，每项包括要求、是否符合和理由 |

文件存储由版本的 storage_key 定位。成员直接编辑同一份 HTML 和 CSS，渲染后的候选快照与已采纳的快照分别保存在 draft/candidate 和 draft/current。revision 只用于标识预览、审查和用户确认的快照。设计师创建布局，编辑师修改已有文字，审查员检查实际渲染页后提交。采纳替换当前草稿，保存新版本才写入版本树并重新投递 OCR。

## API

| 方法与路径 | 行为 |
| --- | --- |
| POST /api/auth/code、/api/auth/login、/api/auth/logout | 邮箱验证与会话 |
| GET、POST /api/documents | 列出、创建简历 |
| GET /api/documents/{id}、POST /api/documents/{id}/versions | 查看简历、上传新版本 |
| PATCH、DELETE /api/documents/{id} | 重命名或删除本人简历及全部版本 |
| DELETE /api/versions/{id} | 保留子版本并上移一层，禁止单独删除最后一个版本 |
| PATCH /api/versions/{id}、PUT /api/versions/{id}/selection | 命名、切换当前版本 |
| GET /api/versions/{id}/file | 获取原件或渲染文件 |
| GET、POST /api/versions/{id}/ocr | 识别进度 SSE、失败页重试 |
| GET /api/versions/{id}/team/events、preview | 团队快照 SSE、候选页图 |
| POST /api/versions/{id}/team/{action} | send、stop、ignore、accept、reject、commit |

团队任务来自 CCCC 的 `task_list`，随现有 SSE 快照更新。顾问对话只显示用户收发的消息，群聊展示成员通信，单个成员的视图保留工具和工作记录。

删除版本时在同一个数据库事务中更新父子关系和当前版本，移除批注、匹配记录和页面。当前版本被删除后优先回到父版本，否则选剩余版本中编号最大的版本。事务提交后由启动器清理该版本的容器和会话，应用移除文件。文件清理失败会返回提示并记录版本 ID。已上报的云端日志遵循独立的保留策略。

## 升级与运行

生产环境使用 [release.yml](../.github/workflows/release.yml)。Java、前端和 CCCC 沙箱分别构建验证。GitHub Actions 将经过测试的 JAR、运行时和静态文件经 SSH 送到 ECS。ECS 复用 ACR 中按摘要固定的文档处理基础层，经内网推送新镜像，再按摘要部署。沙箱按对应源文件的 Git 索引摘要复用。部署脚本安装 systemd 启动器，更新应用并检查首页。升级时运行中的团队会停止，会话目录保留。

从旧任务表迁移前备份数据库、文件卷和配置，等待未完成任务结束。部署脚本停止旧服务并执行 teams.sql。验证批注、岗位卡片和新入口后，管理员在 PostgreSQL 执行 retire-runs.sql，并仅在旧队列空闲且无消息时删除 resume.runs。旧运行日志、评分与回放仅保留于备份。删除旧表后如需恢复旧系统，应使用匹配的备份。

## 可观测性

通过 OTEL_EXPORTER_OTLP_TRACES_ENDPOINT、OTEL_EXPORTER_OTLP_METRICS_ENDPOINT 和 OTEL_EXPORTER_OTLP_HEADERS 设置服务端上报。每次模型请求或业务工具调用单独记录耗时、版本和成员。模型请求额外记录返回的用量和首个增量耗时。

管理员在 /admin?tab=observations 查看最近七天的调用。GET /api/admin/observations 从 SLS_TRACE_PROJECT 的 logstore-tracing 读取最新 1000 个相关 Span，正文按调用查询。启用 SLS_ENDPOINT 后，SLS_PROJECT 和 SLS_LOGSTORE 指向正文库，服务端使用 SLS_ACCESS_KEY_ID 和 SLS_ACCESS_KEY_SECRET。模型最近一次用户消息中的文本、公开回复、业务工具参数和文字结果可能包含简历内容。仅在获准记录这些内容的环境启用。图片数据和模型认证头不写入正文库。
