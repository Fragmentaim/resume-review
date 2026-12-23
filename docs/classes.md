# Java 类型与字段索引

索引覆盖主服务和沙箱。不计测试、匿名类、继承字段和框架生成的代理。

[调用链](architecture.md) ｜ [类图](uml/classes.puml) ｜ [时序图](uml/review-sequence.puml)

## 对象如何创建

Spring 管理主服务中的控制器、服务、Mapper 代理和基础设施。每次请求产生自己的数据对象。TeamService 按版本缓存 TeamSession，一个版本的多个浏览器连接共享会话，每个连接独立订阅 Reactor 变更流。沙箱拥有独立 JVM，静态字段只在各自进程中共享。

文档 ID 标识整份简历。版本 ID 关联页面和团队。Asset.id 对应文件目录，保存后写入 Version.storageKey。Draft.revision 用来确认用户操作的草稿。版本号只用于同一份简历内的排序与展示。

下表列出源码显式声明的字段，格式为字段名与 Java 类型。实例字段随对象存在，静态字段由类共享。

## 入口

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [Application](../backend/src/main/java/cn/byfragments/resume/Application.java) | 初始化观测并启动 Spring Boot。 | — | — |

## document

### controller

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [DocumentController](../backend/src/main/java/cn/byfragments/resume/document/controller/DocumentController.java) | 管理简历及版本。 | `store:DocumentService`<br>`workflow:DocumentWorkflow` | — |
| [DocumentController.DocumentTitle](../backend/src/main/java/cn/byfragments/resume/document/controller/DocumentController.java) | 重命名简历。 | `title:String` | — |
| [DocumentController.VersionName](../backend/src/main/java/cn/byfragments/resume/document/controller/DocumentController.java) | 重命名版本。 | `name:String` | — |
| [VersionFileController](../backend/src/main/java/cn/byfragments/resume/document/controller/VersionFileController.java) | 提供页图、PDF、HTML 和原件，校验文件访问权限。 | `store:DocumentService`<br>`renderer:Renderer` | — |

### service

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [DocumentService](../backend/src/main/java/cn/byfragments/resume/document/service/DocumentService.java) | 以一次业务操作为事务边界，决定怎样追加、选中、删除版本。 | `documents:DocumentMapper`<br>`versions:VersionMapper` | — |
| [DocumentWorkflow](../backend/src/main/java/cn/byfragments/resume/document/service/DocumentWorkflow.java) | 协调上传和删除。uploads 仅限制渲染并发，删除后分别清理团队及版本文件。 | `store:DocumentService`<br>`renderer:Renderer`<br>`queue:PageQueue`<br>`teams:TeamService`<br>`uploads:Semaphore`<br>`telemetry:Telemetry` | — |

### mapper

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [DocumentMapper](../backend/src/main/java/cn/byfragments/resume/document/mapper/DocumentMapper.java) | 管理简历、分配版本号和切换当前版本。 | — | `DOCUMENT:String` |
| [VersionMapper](../backend/src/main/java/cn/byfragments/resume/document/mapper/VersionMapper.java) | 读写版本、批量写入页信息和计算删除回退目标。 | — | `VERSION:String` |
| [VersionMapper.Removal](../backend/src/main/java/cn/byfragments/resume/document/mapper/VersionMapper.java) | 删除时所需的版本、父版本及回退目标。 | `id:UUID`<br>`parent:UUID`<br>`fallback:UUID` | — |

### entity

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [Document](../backend/src/main/java/cn/byfragments/resume/document/entity/Document.java) | 文档基本信息，不包含版本统计。 | `id:UUID`<br>`title:String`<br>`currentVersionId:UUID`<br>`createdAt:Instant`<br>`updatedAt:Instant` | — |
| [Version](../backend/src/main/java/cn/byfragments/resume/document/entity/Version.java) | 一份正式版本。parentVersionId 记录来源，storageKey 指向文件目录，不返回给浏览器。 | `id:UUID`<br>`documentId:UUID`<br>`storageKey:String`<br>`originalName:String`<br>`source:String`<br>`versionNo:int`<br>`parentVersionId:UUID`<br>`name:String`<br>`createdAt:Instant` | — |

### dto

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [DocumentDetail](../backend/src/main/java/cn/byfragments/resume/document/dto/DocumentDetail.java) | 打开简历时返回的摘要和所有版本，含各版页信息。 | `document:Document`<br>`versions:List<SavedVersion>` | — |
| [DocumentSummary](../backend/src/main/java/cn/byfragments/resume/document/dto/DocumentSummary.java) | 列表或新建结果。id 指文档，currentVersionId 指当前版本。 | `id:UUID`<br>`title:String`<br>`currentVersionId:UUID`<br>`createdAt:Instant`<br>`updatedAt:Instant`<br>`versionCount:Integer` | — |
| [PageInfo](../backend/src/main/java/cn/byfragments/resume/document/dto/PageInfo.java) | 一页的尺寸和识别进度，随版本返回，前端据此预留空间。 | `versionId:UUID`<br>`pageNo:int`<br>`width:int`<br>`height:int`<br>`ocrStatus:String` | — |
| [SavedVersion](../backend/src/main/java/cn/byfragments/resume/document/dto/SavedVersion.java) | 一个版本及其各页。Jackson 在返回时把版本字段展开到顶层。 | `version:Version`<br>`pages:List<PageInfo>` | — |
| [UploadResult](../backend/src/main/java/cn/byfragments/resume/document/dto/UploadResult.java) | 限定上传的两种返回类型，统一取得本次新版本 ID 用于投递 OCR。 | — | — |

## render

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [Asset](../backend/src/main/java/cn/byfragments/resume/render/Asset.java) | 一次渲染产生的目录标识、原文件名与页面清单。 | `id:String`<br>`originalName:String`<br>`pages:List<Page>` | — |
| [Page](../backend/src/main/java/cn/byfragments/resume/render/Page.java) | 渲染完成的一页，只包含页码和尺寸。 | `no:int`<br>`width:int`<br>`height:int` | — |
| [Renderer](../backend/src/main/java/cn/byfragments/resume/render/Renderer.java) | 在文件根目录内转换上传文件、渲染 HTML、管理页图。 | `root:Path`<br>`chrome:String`<br>`tika:Tika`<br>`office:LocalOfficeManager`<br>`playwright:Playwright`<br>`browser:Browser` | `FORMATS:Map<String, String>`<br>`ALLOWED:Safelist` |

## parsing

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [OcrController](../backend/src/main/java/cn/byfragments/resume/parsing/OcrController.java) | 检查版本归属，按版本管理订阅，收到变更后读取最新页状态。 | `documents:DocumentService`<br>`queue:PageQueue`<br>`pages:OcrMapper`<br>`changes:Sinks.Many<String>` | — |
| [OcrMapper](../backend/src/main/java/cn/byfragments/resume/parsing/OcrMapper.java) | 读写页级任务、识别结果及失败状态。 | — | — |
| [OcrMapper.State](../backend/src/main/java/cn/byfragments/resume/parsing/OcrMapper.java) | 供进度订阅使用的单页快照，版本由订阅确定。 | `pageNo:int`<br>`width:int`<br>`height:int`<br>`ocrStatus:String` | — |
| [OcrMapper.Task](../backend/src/main/java/cn/byfragments/resume/parsing/OcrMapper.java) | 消费一页时读取的文件信息、远端任务号及页面尺寸。 | `storageKey:String`<br>`originalName:String`<br>`ocrJobId:String`<br>`width:int`<br>`height:int` | — |
| [OcrProvider](../backend/src/main/java/cn/byfragments/resume/parsing/OcrProvider.java) | 定义提交与查询识别任务的接口。 | — | — |
| [OcrProvider.Block](../backend/src/main/java/cn/byfragments/resume/parsing/OcrProvider.java) | 一段识别结果，包含定位编号、类别、文字、顺序和四边形顶点。 | `id:String`<br>`label:String`<br>`text:String`<br>`order:Integer`<br>`quad:double[][]` | — |
| [OcrProvider.Result](../backend/src/main/java/cn/byfragments/resume/parsing/OcrProvider.java) | 一页的方向角及识别块。 | `angle:int`<br>`blocks:List<Block>` | — |
| [OcrProvider.Temporary](../backend/src/main/java/cn/byfragments/resume/parsing/OcrProvider.java) | 标识可进入延迟重试的暂时性异常。 | — | — |
| [OcrProperties](../backend/src/main/java/cn/byfragments/resume/parsing/OcrProperties.java) | 飞桨接口、模型、凭据和时间配置。 | `url:String`<br>`model:String`<br>`token:String`<br>`attemptTimeout:Duration`<br>`requestTimeout:Duration`<br>`pollInterval:Duration` | — |
| [PaddleOcrProvider](../backend/src/main/java/cn/byfragments/resume/parsing/PaddleOcrProvider.java) | 通过 HTTP 访问飞桨任务接口并解析结果。 | `config:OcrProperties`<br>`client:RestClient` | — |
| [PageQueue](../backend/src/main/java/cn/byfragments/resume/parsing/PageQueue.java) | 发送和消费页任务，调用识别服务、更新页面并发布本地变更事件。 | `pages:OcrMapper`<br>`renderer:Renderer`<br>`provider:OcrProvider`<br>`ocr:OcrProperties`<br>`rabbit:RabbitTemplate`<br>`events:ApplicationEventPublisher`<br>`telemetry:Telemetry` | `PAGES:String`<br>`ROUTES:String[]` |
| [PageQueue.Job](../backend/src/main/java/cn/byfragments/resume/parsing/PageQueue.java) | RabbitMQ 单页消息，携带版本、页码和尝试次数。 | `versionId:String`<br>`pageNo:int`<br>`attempt:int` | — |
| [PageQueue.Changed](../backend/src/main/java/cn/byfragments/resume/parsing/PageQueue.java) | 通知当前进程刷新指定版本的 OCR 进度。 | `versionId:String` | — |

## team

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [TeamController](../backend/src/main/java/cn/byfragments/resume/team/controller/TeamController.java) | 按版本加载用户的团队会话，绑定请求并返回结果。 | `teams:TeamService` | — |
| [TeamController.Ignore](../backend/src/main/java/cn/byfragments/resume/team/controller/TeamController.java) | 更改批注状态。 | `id:UUID`<br>`ignored:Boolean` | — |
| [TeamController.Revision](../backend/src/main/java/cn/byfragments/resume/team/controller/TeamController.java) | 采纳、拒绝或保存的修订号。 | `revision:String` | — |
| [TeamData](../backend/src/main/java/cn/byfragments/resume/team/data/TeamData.java) | 绑定一个版本，使用 mapper 读写批注、识别块与岗位匹配。 | `mapper:TeamMapper`<br>`version:String` | — |
| [TeamData.Annotation](../backend/src/main/java/cn/byfragments/resume/team/data/TeamData.java) | 一条批注及其引用的 OCR 段落。 | `block_ids:List<String>`<br>`problem:String` | — |
| [TeamData.Requirement](../backend/src/main/java/cn/byfragments/resume/team/data/TeamData.java) | 单项岗位要求、判断依据与匹配结果。 | `requirement:String`<br>`reason:String`<br>`matched:boolean` | — |
| [SandboxClient](../backend/src/main/java/cn/byfragments/resume/team/sandbox/SandboxClient.java) | 唤起沙箱、注册回调凭据和发送指令。 | `client:RestClient`<br>`sessions:ConcurrentMap<String, TeamSession>`<br>`deadlines:ScheduledExecutorService` | — |
| [SandboxHttpConfig](../backend/src/main/java/cn/byfragments/resume/team/sandbox/SandboxHttpConfig.java) | 配置内部端口和独立的 Spring Security 认证规则。 | `connector:Connector` | — |
| [TeamCallbackController](../backend/src/main/java/cn/byfragments/resume/team/controller/TeamCallbackController.java) | 处理状态更新、运行事件、MCP 和模型调用。 | `protocol:TeamProtocol`<br>`telemetry:Telemetry`<br>`proxy:ModelProxy` | — |
| [TeamMapper](../backend/src/main/java/cn/byfragments/resume/team/data/TeamMapper.java) | 执行团队业务数据的 SQL。 | — | — |
| [TeamMcp](../backend/src/main/java/cn/byfragments/resume/team/mcp/TeamMcp.java) | 七个注解工具从请求上下文取当前会话，变更后通知前端。 | — | — |
| [TeamProtocol](../backend/src/main/java/cn/byfragments/resume/team/mcp/TeamProtocol.java) | 按角色注册无状态 MCP 处理器，检查工具参数并记录调用。 | `handlers:Map<String, McpStatelessServerHandler>`<br>`validator:DefaultJsonSchemaValidator`<br>`telemetry:Telemetry` | `ROLES:Set<String>` |
| [TeamService](../backend/src/main/java/cn/byfragments/resume/team/service/TeamService.java) | 校验版本归属，管理会话，保存版本后投递 OCR。 | `store:DocumentService`<br>`mapper:TeamMapper`<br>`renderer:Renderer`<br>`sandbox:SandboxClient`<br>`queue:PageQueue`<br>`root:Path`<br>`sessions:Map<String, TeamSession>` | — |
| [TeamSession](../backend/src/main/java/cn/byfragments/resume/team/service/TeamSession.java) | 单个版本的工作目录、数据、草稿、原稿路径、网关注册与 SSE 订阅。 | `token:String`<br>`dir:Path`<br>`data:TeamData`<br>`drafts:Drafts`<br>`original:Path`<br>`sandbox:SandboxClient`<br>`closed:boolean`<br>`registration:Runnable`<br>`changes:Sinks.Many<Change>`<br>`sequence:long`<br>`requests:int`<br>`lastRequest:long` | — |
| [TeamSession.Message](../backend/src/main/java/cn/byfragments/resume/team/service/TeamSession.java) | 用户消息、引用或选项答复。 | `role:String`<br>`text:String`<br>`reply:String`<br>`option:String` | — |
| [TeamSession.Part](../backend/src/main/java/cn/byfragments/resume/team/service/TeamSession.java) | 需要刷新的数据类别。 | — | `HISTORY`、`ANNOTATIONS`、`JOBS`、`LOCATIONS`、`DRAFT` |
| [TeamSession.Change](../backend/src/main/java/cn/byfragments/resume/team/service/TeamSession.java) | 记录会话内的变更顺序和类别。 | `number:long`<br>`part:Part` | — |

## revision

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [Draft](../backend/src/main/java/cn/byfragments/resume/revision/Draft.java) | 一次草稿快照。revision 标识内容版本，preview 指向渲染产物，submitted 表示已提交候选稿。 | `html:String`<br>`css:String`<br>`revision:String`<br>`preview:Asset`<br>`submitted:boolean` | — |
| [Draft.Source](../backend/src/main/java/cn/byfragments/resume/revision/Draft.java) | 一对待渲染的 HTML 与 CSS 源文件。 | `html:String`<br>`css:String` | — |
| [Drafts](../backend/src/main/java/cn/byfragments/resume/revision/Drafts.java) | 每个团队会话持有一份，管理草稿文件、共享目录和正式保存。 | `version:Version`<br>`renderer:Renderer`<br>`store:DocumentService`<br>`bridge:Path` | — |

## sandbox

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [CallbackClient](../sandbox/src/main/java/cn/byfragments/resume/sandbox/CallbackClient.java) | 向主服务通知历史变化与上报运行事件。 | `client:RestClient` | `log:Logger` |
| [Cccc](../sandbox/src/main/java/cn/byfragments/resume/sandbox/Cccc.java) | 管理沙箱内 CCCC 的工作目录、群组、通信地址和超时调度。 | `deadlines:ScheduledExecutorService`<br>`address:UnixDomainSocketAddress`<br>`home:Path`<br>`group:String` | `JSON:ObjectMapper`<br>`ROLES:List<String>`<br>`TITLES:List<String>` |
| [History](../sandbox/src/main/java/cn/byfragments/resume/sandbox/History.java) | 汇总 CCCC 消息和成员执行记录，生成会话历史。 | `c:Cccc`<br>`transcript:Transcript`<br>`callbacks:CallbackClient`<br>`settings:TeamSettings` | `LOG:System.Logger` |
| [Hooks](../sandbox/src/main/java/cn/byfragments/resume/sandbox/Hooks.java) | 检查角色工具权限、跟踪会话并上报运行事件。 | `callbacks:CallbackClient`<br>`activePids:Set<Long>` | `FILES:Set<String>` |
| [JsonLines](../sandbox/src/main/java/cn/byfragments/resume/sandbox/JsonLines.java) | 按文件保存读取偏移量，增量读取角色记录。 | `file:Path`<br>`offset:long` | — |
| [JsonLines.Row](../sandbox/src/main/java/cn/byfragments/resume/sandbox/JsonLines.java) | 接收一条已读取的记录。 | — | — |
| [SandboxApplication](../sandbox/src/main/java/cn/byfragments/resume/sandbox/SandboxApplication.java) | 启动沙箱，监听结束后关闭 Spring 容器。 | — | — |
| [SandboxController](../sandbox/src/main/java/cn/byfragments/resume/sandbox/SandboxController.java) | 接收控制指令和本机 Hook。 | `cccc:Cccc`<br>`hooks:Hooks`<br>`settings:TeamSettings` | `HOOK:String`<br>`log:Logger` |
| [TeamSettings](../sandbox/src/main/java/cn/byfragments/resume/sandbox/TeamSettings.java) | 绑定沙箱运行配置。 | `token:UUID`<br>`gateway:String`<br>`idleTimeout:Duration`<br>`model:String`<br>`smallModel:String`<br>`effort:String`<br>`maxOutputTokens:int`<br>`compactWindow:int` | — |
| [Transcript](../sandbox/src/main/java/cn/byfragments/resume/sandbox/Transcript.java) | 管理各文件读取器和已整理的对话片段。 | `readers:Map<Path, JsonLines>`<br>`parts:List<ObjectNode>` | `PUBLIC_INPUT:Set<String>` |

## account

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [AccountController](../backend/src/main/java/cn/byfragments/resume/account/AccountController.java) | 绑定账号请求参数，触发校验，登录时交给 LoginSession。 | `accounts:AccountService`<br>`sessions:LoginSession` | — |
| [AccountController.CodeRequest](../backend/src/main/java/cn/byfragments/resume/account/AccountController.java) | 申请验证码时的邮箱。 | `email:String` | — |
| [AccountController.LoginRequest](../backend/src/main/java/cn/byfragments/resume/account/AccountController.java) | 登录时的邮箱和验证码。 | `email:String`<br>`code:String` | — |
| [AccountController.StatusRequest](../backend/src/main/java/cn/byfragments/resume/account/AccountController.java) | 管理员提交的账号状态，仅接受 JSON 布尔值。 | `enabled:Boolean` | — |
| [AccountService](../backend/src/main/java/cn/byfragments/resume/account/AccountService.java) | 处理验证码、登录和账号状态。用户与验证码分开访问，投递交给 mail。 | `users:UserMapper`<br>`loginCodes:EmailLoginCodeMapper`<br>`codeDigest:CodeDigest`<br>`mail:MailSender` | `RANDOM:SecureRandom` |
| [CodeDigest](../backend/src/main/java/cn/byfragments/resume/account/CodeDigest.java) | 用服务端密钥计算验证码摘要。 | `key:byte[]` | — |
| [EmailLoginCodeMapper](../backend/src/main/java/cn/byfragments/resume/account/EmailLoginCodeMapper.java) | 原子写入和消费验证码，限制重发频率和尝试次数。 | — | — |
| [LoginSession](../backend/src/main/java/cn/byfragments/resume/account/LoginSession.java) | 验证成功后替换旧会话并保存 SecurityContext。失败时在验证码事务结束后返回 401。 | `accounts:AccountService`<br>`contexts:SecurityContextRepository` | — |
| [MailSender](../backend/src/main/java/cn/byfragments/resume/account/MailSender.java) | 定义验证码邮件投递接口。 | — | — |
| [SecurityConfig](../backend/src/main/java/cn/byfragments/resume/account/SecurityConfig.java) | 配置 Spring Security 的公开接口、角色、CSRF、注销与错误响应。 | — | — |
| [SmtpMailSender](../backend/src/main/java/cn/byfragments/resume/account/SmtpMailSender.java) | 读取验证码模板并通过 Spring Mail 发送邮件。 | `mail:JavaMailSender`<br>`from:String`<br>`template:String` | — |
| [User](../backend/src/main/java/cn/byfragments/resume/account/User.java) | 一个账号的身份、角色、启用状态和注册时间。 | `id:UUID`<br>`email:String`<br>`role:String`<br>`enabled:boolean`<br>`createdAt:Instant` | — |
| [UserMapper](../backend/src/main/java/cn/byfragments/resume/account/UserMapper.java) | 注册、查询和更新用户状态。 | — | — |
| [UserPage](../backend/src/main/java/cn/byfragments/resume/account/UserPage.java) | 管理员分页查询的当前页用户列表和匹配总数。 | `items:List<User>`<br>`total:long` | — |

## observability

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [DeepSeekProvider](../backend/src/main/java/cn/byfragments/resume/observability/DeepSeekProvider.java) | 使用模型端点和密钥发起请求，返回上游响应流。 | `http:HttpClient`<br>`base:String`<br>`key:String` | — |
| [ModelProvider](../backend/src/main/java/cn/byfragments/resume/observability/ModelProvider.java) | 定义上游模型调用边界，测试可用本地响应替换。 | — | — |
| [ModelProvider.Response](../backend/src/main/java/cn/byfragments/resume/observability/ModelProvider.java) | 单次请求的状态、媒体类型和响应流。 | `status:int`<br>`contentType:String`<br>`body:InputStream` | — |
| [ModelProxy](../backend/src/main/java/cn/byfragments/resume/observability/ModelProxy.java) | 在沙箱与模型之间转发请求和响应，记录用量。 | `provider:ModelProvider` | — |
| [ModelProxy.Usage](../backend/src/main/java/cn/byfragments/resume/observability/ModelProxy.java) | 每次推理独立累计文本、首包时间和输入、输出、缓存用量。 | `text:StringBuilder`<br>`span:Span`<br>`meter:Meter`<br>`role:String`<br>`start:long`<br>`first:boolean`<br>`input:int`<br>`output:int`<br>`cached:int` | — |
| [PerformanceController](../backend/src/main/java/cn/byfragments/resume/observability/PerformanceController.java) | 返回管理员性能监控数据。 | `cloud:Optional<CloudMetrics>` | — |
| [CloudMetrics](../backend/src/main/java/cn/byfragments/resume/observability/CloudMetrics.java) | 查询云端最近 15 分钟指标。 | `client:RestClient` | `SELECTOR:String` |
| [CloudMetrics.Dashboard](../backend/src/main/java/cn/byfragments/resume/observability/CloudMetrics.java) | 返回采样时间和序列。 | `end:long`、`series:Map<String, SortedMap<Long, Double>>` | — |
| [ObservationController](../backend/src/main/java/cn/byfragments/resume/observability/ObservationController.java) | 处理观测查询，按是否配置归档决定可用能力。 | `archive:Optional<SlsArchive>` | — |
| [SlsArchive](../backend/src/main/java/cn/byfragments/resume/observability/SlsArchive.java) | 通过 OTel 归档正文，使用阿里云客户端查询。 | `project:String`<br>`store:String`<br>`traces:String`<br>`client:Client`<br>`details:Logger` | — |
| [Telemetry](../backend/src/main/java/cn/byfragments/resume/observability/Telemetry.java) | 统一记录请求、工具和模型操作，关联指标、链路与可选日志归档。 | `model:ModelProxy`<br>`archive:SlsArchive`<br>`tracer:Tracer`<br>`meter:Meter`<br>`duration:DoubleHistogram` | `HEADERS:TextMapGetter<Map<String, Object>>` |
| [Telemetry.Call](../backend/src/main/java/cn/byfragments/resume/observability/Telemetry.java) | 一次观测操作的标识、跨度、起始时间和失败标记。 | `id:String`<br>`span:Span`<br>`scope:Scope`<br>`tags:Attributes`<br>`start:long`<br>`failed:boolean` | — |

## common

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [Api](../backend/src/main/java/cn/byfragments/resume/common/Api.java) | 共享 Jackson 配置与请求参数处理。 | — | `JSON:ObjectMapper` |
| [ApiError](../backend/src/main/java/cn/byfragments/resume/common/ApiError.java) | 一次业务失败的 HTTP 状态和错误码，消息由父类保存。 | `status:int`<br>`code:String` | — |
| [GlobalExceptionHandler](../backend/src/main/java/cn/byfragments/resume/common/GlobalExceptionHandler.java) | 将异常转成 HTTP 响应，根据校验码查找提示。 | `messages:MessageSource` | — |
| [ErrorBody](../backend/src/main/java/cn/byfragments/resume/common/ErrorBody.java) | MVC 和安全层共用的错误响应。 | `error:Detail` | — |
| [ErrorBody.Detail](../backend/src/main/java/cn/byfragments/resume/common/ErrorBody.java) | 错误码与提示。 | `code:String`<br>`message:String` | — |
| [SseFeed](../backend/src/main/java/cn/byfragments/resume/common/SseFeed.java) | 合并业务事件和 15 秒心跳，业务流结束时停止心跳。 | — | — |

## config

| 类型 | 职责 | 实例字段 | 静态字段 |
|---|---|---|---|
| [RuntimeConfig](../backend/src/main/java/cn/byfragments/resume/config/RuntimeConfig.java) | 注册 PostgreSQL 分页插件、Jackson、数据目录、渲染器和飞桨 OCR 客户端。 | — | — |
| [WebConfig](../backend/src/main/java/cn/byfragments/resume/config/WebConfig.java) | 配置 SSE 响应头及已认证请求的 Cookie 续期。 | `cookies:CookieSerializer` | — |
