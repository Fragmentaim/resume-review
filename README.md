# 简评 · 简历多智能体评审系统

上传简历文件后，用户可以看简历预览、提交可选的岗位 JD 或背景信息、实时接收评审意见，并查看原版、AI 改稿和复评分数。每份简历独立保留版本历史。管理员可以启停用户账号。模型调用在 OTel 后台查看。

## 运行

安装 Docker 和 Docker Compose。复制 `.env.example` 为 `.env`，按下面的表配置。服务启动时创建表，使用单实例部署。

| 配置 | 用途 |
| --- | --- |
| `SESSION_SECRET` | 至少 32 个字符的随机密钥，用来签名会话和计算验证码摘要 |
| RABBITMQ_PASSWORD | Compose 内网队列的随机密码，建议用 openssl rand -hex 32 生成。首次创建卷前设置 |
| AMQP_URL | 直接运行 Go 时使用的 RabbitMQ 连接串。Compose 会自动构造 |
| `SMTP_ADDR`、`SMTP_EMAIL`、`SMTP_PASSWORD` | 隐式 TLS 邮件服务器、发件邮箱、SMTP 授权码。两种模型模式都需要邮件服务 |
| `MODEL_MODE=live` | 需要 `MODEL_API_KEY` 和飞桨 AI Studio 的 `PADDLEOCR_ACCESS_TOKEN`。上传即按页向飞桨提交 PNG，发起评审或改稿后向模型发送页图、段落及补充信息 |
| `MODEL_MODE=fixture` | 用[合成样例](testdata/sample.pdf)验证交互。OCR 和模型输出均为固定演示数据，不调用外部 AI 服务 |
| `WORKERS` | 分别启动相同数量的 OCR 和评审工作线程，范围 1–8 |

```sh
docker compose up --build
```

打开 <http://127.0.0.1:8080>，输入邮箱并获取 6 位验证码。每个邮箱 60 秒可以发一次，验证码 5 分钟有效，连续输错 5 次后失效。发信失败会显示错误，冷却结束后自行重发。

新账号默认是普通用户。管理员由数据库授权，管理员邮箱完成首次登录后执行以下 SQL，替换示例邮箱即可。

    UPDATE users SET role = 'admin' WHERE email = 'admin@example.test';

PostgreSQL、RabbitMQ 和简历文件各自保存在 Compose 卷中。旧开发库如有 `users.password_hash`，切换前先备份，再执行一次 [drop-password.sql](scripts/drop-password.sql)。脚本会删除密码摘要。新库不需要执行。旧版本目录的升级和回退见 [部署说明](docs/architecture.md#升级与运行)。演示数据和真实数据请使用独立数据库及存储目录。

远程部署时使用 HTTPS，设置 `COOKIE_SECURE=true`，关闭反向代理对 SSE 的响应缓冲。密钥只写入服务端环境。

### 本地开发

需要 Go 1.25、Node.js 22、PostgreSQL 16、RabbitMQ 4、Poppler 的 `pdfinfo` 和 `pdftoppm`、LibreOffice 的 `soffice`，以及 Chrome、Edge 或 Chromium。将 `DATABASE_URL` 改成当前 PostgreSQL 连接串，AMQP_URL 指向专用队列实例或 vhost。Chromium 不在默认位置时，设置 `CHROME_PATH`。

```sh
npm --prefix web ci
npm --prefix web run build
go run ./cmd/server
```

开发前端时可另开一个终端运行 `npm --prefix web run dev`，使用 Vite 地址访问。它会将 `/api` 转发到 `127.0.0.1:8080`。

### GitHub Actions 发布

PR 并行执行后端测试、静态检查与前端构建。`main` 在同一次工作流中打包已通过检查的 Linux amd64 二进制和前端 dist。BuildKit 通过名为 go 和 web 的构建上下文替代 Dockerfile 中的同名阶段。本地 Compose 仍从源码构建。镜像按提交 SHA 命名，部署固定到 digest。

**切换到阿里云 ACR**。在深圳创建私有镜像仓库，给简评账号该仓库的推拉权限。发布与部署共用该账号，部署期间服务器也具有推送权限。以下均在 GitHub 仓库 Settings → Secrets and variables → Actions 配置。

| 类型 | 名称 | 值 |
|---|---|---|
| Secrets | `ACR_USERNAME`、`ACR_PASSWORD` | 简评账号的 Registry 用户名、访问密码 |
| Variable | `ACR_PULL_HOST` | 可选。服务器能访问专有网络时填写控制台提供的内网域名，仅填域名。留空使用公网。 |
| Variable | `ACR_IMAGE` | 控制台复制的公网仓库地址，格式为 `域名/命名空间/仓库`，不带协议、标签或摘要 |

最后设置 `ACR_IMAGE`，在 Actions 的 CI and release 页面选择 main 手动运行一次。核对日志中的目标仓库、镜像摘要、拉取耗时及健康检查。未配置该变量时使用 GHCR。已选择 ACR 后，鉴权或推拉失败会终止发布。要切回 GHCR，移除变量并重新执行 main 工作流。服务器通过 SSH 标准输入接收拉取密码，临时 Docker 配置随命令结束删除。

每个仓库首次发布会补齐缺少的 `postgres-16` 和 `rabbitmq-4-alpine` 镜像。升级依赖时显式更新这些标签和服务器本地镜像。

Chromium、Poppler、LibreOffice 和字体放在按 Dockerfile 内容标识的运行时镜像里。发布时固定 Go 二进制和前端产物所在镜像层的文件时间戳。服务器按层摘要复用已有内容，应用产物内容变化时才需要下载对应的新层。修改 Dockerfile 会生成新的运行时镜像。

在 Linux 服务器上安装 Docker、Compose 和 curl。在 SSH 部署用户的家目录下建立 `~/resume-review/.env`，按 `.env.example` 设置运行参数和密钥。小内存机器可设 `WORKERS=1`。

在仓库设置中配置 Actions Secret `DEPLOY_SSH_KEY` 和三个 Actions 变量 `DEPLOY_USER`、`DEPLOY_KNOWN_HOSTS`、`DEPLOY_HOST`。`DEPLOY_KNOWN_HOSTS` 使用已核对指纹的 OpenSSH 主机公钥记录。设好 `DEPLOY_HOST` 后，后续 `main` 提交会触发远程部署。

Deploy 步骤记录提交、镜像 digest 和 HTTP 验证结果。新应用启动失败时，先输出容器日志，再恢复上一版应用镜像。数据库和简历文件使用同一 Compose 项目的持久卷。

## 评审与改稿

1. 支持 PDF、DOC/DOCX、XLS/XLSX、PPT/PPTX、JPG/JPEG 和 PNG。上限 10 MB、20 页。保留原件，Office 文档由 LibreOffice 生成 PDF，再由 Poppler 渲染页图。字体和纸张设置可能影响分页。图片直接解码为 PNG。
2. 页面预览可用后即可填写 JD、提交评审。后台运行 [PaddleOCR-VL-1.8](https://ai.baidu.com/ai-doc/AISTUDIO/Qmx70b92q)，按版本和页码保存段落及四边形，复评复用。失败时可单独重试失败页，已经失败的评审需重新发起。
3. 排版和内容并行评审，填写补充信息时再启动岗位核对。三个角色共用一条任务 SSE，各角色看到同一批页图与编号索引。工具通过 `blockIds` 关联原文，点击评审卡片可逐处定位。排版和内容各 10 分，岗位匹配按要求权重计分，硬门槛单列。
4. 展开“执行过程”查看角色进度、流式公开回复、工具名称、参数摘要、结果和耗时。选择历史任务后可以播放、暂停和拖动进度。回放只读取保存的事件。
5. 改稿通过工作区工具编写 HTML/CSS，由 Chromium 生成 PDF，模型查看渲染页图，最多试排 5 次。选定结果保存为新版本，支持命名、折叠分支、下载 PDF / PNG / HTML、对比或用相同条件复评。

默认使用 `MiniMax-M3.1-Flash`。可用 `MODEL_LAYOUT`、`MODEL_CONTENT`、`MODEL_JOB`、`MODEL_REVISION` 分别覆盖支持图像与工具调用的模型。完整提示词及组合顺序见 [skills](skills/README.md)。

[接口、数据模型与职责](docs/architecture.md) · [UML 用例图、类图和顺序图](docs/uml/)

## 验证

设置 `TEST_DATABASE_URL` 指向单独的 PostgreSQL 测试库，TEST_AMQP_URL 指向隔离的 RabbitMQ 测试实例后运行以下命令。数据库测试在独立临时 schema 内执行。未配置连接时将跳过这部分测试。

```sh
go test -race ./...
go vet ./...
npm --prefix web run build
```

[本地端到端测试](testdata/README.md)覆盖邮件验证码、上传、流式评审与回放、改稿、复评、访问权限及手机布局。

## 观测配置

在服务端环境配置 OTEL_SERVICE_NAME=resume-review，分别设置 OTEL_EXPORTER_OTLP_TRACES_ENDPOINT 和 OTEL_EXPORTER_OTLP_METRICS_ENDPOINT（完整 HTTP URL），鉴权使用 OTEL_EXPORTER_OTLP_HEADERS。支持仅配置一个信号。使用同一接收端时也可设置 OTEL_EXPORTER_OTLP_ENDPOINT 基址。管理后台的「运行观测」另需 SLS 读写配置，启用后会上传简历文本、模型与工具输入输出。详见[可观测性](docs/architecture.md#可观测性)。

## 团队试运行

[CCCC 沙箱和角色权限](docs/team.md)可对指定版本单独验证，默认关闭。简历列表和工作区记住上次选择的版本，切换使用 `PUT /api/versions/{id}/selection`。
