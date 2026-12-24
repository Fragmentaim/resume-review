# 简评 · 简历多智能体评审系统

上传简历后，在页图旁向简历顾问提问，也可以直接联系编辑师、设计师或审查员。每个版本有独立的团队会话。成员可以在原文标出问题、根据岗位要求给出判断、制作候选稿。只有用户采纳并保存后，才会新增正式版本。

## 代码入口

项目使用 Java 17 和 Maven。主服务采用 Spring Boot 3.5 和内嵌 Tomcat，使用 MyBatis-Plus 与 HikariCP 访问 PostgreSQL，通过 Spring AMQP 处理 OCR。沙箱使用独立的 Spring Boot 工程和内嵌 Tomcat，负责 CCCC 与 Claude Code 的通信和文件权限。参考[调用链与数据设计](docs/architecture.md)、[类与字段](docs/classes.md)、[主服务入口](backend/src/main/java/cn/byfragments/resume/Application.java)和[沙箱入口](sandbox/src/main/java/cn/byfragments/resume/sandbox/SandboxApplication.java)。

| 目录 | 内容 |
| --- | --- |
| [frontend](frontend/) | React 和 Vite，发布物为 dist |
| [backend](backend/) | Spring Boot HTTP API、SSE 与后台任务 |
| [sandbox](sandbox/) | 独立的团队运行环境、角色与 Skill |
| [deploy](deploy/) | Nginx、Compose、OpenTelemetry、systemd 和发布脚本 |

## 本地一键启动

需要 Docker Engine 26+ 和 Docker Compose 2.24.4+。Windows 使用 Docker Desktop 的 Linux 容器模式，建议启用 WSL 2 后端。macOS 可使用 Docker Desktop 或 Colima。首次在仓库根目录复制配置文件，按下方配置表填写独立的数据库、队列和会话密钥，以及邮箱、模型和 OCR 凭据。不要提交或分享自己的 `deploy/.env`。

| 操作 | Windows PowerShell | macOS / Linux |
| --- | --- | --- |
| 首次复制配置 | `Copy-Item deploy/.env.example deploy/.env` | `cp deploy/.env.example deploy/.env` |
| 启动 | `.\start.ps1` | `bash start.sh` |
| 更新源码后重新构建 | `.\start.ps1 build` | `bash start.sh --build` |
| 停止并保留数据 | `.\start.ps1 down` | `bash start.sh down` |

首次启动会下载依赖、编译 CCCC、构建镜像并等待服务就绪。后续启动复用镜像。浏览器打开 <http://127.0.0.1:5173>，默认只监听本机。端口冲突可在 `deploy/.env` 中设置 `WEB_PORT`。若 Colima 未配置上游 DNS，可设置 `APP_DNS` 为可用的 DNS 服务器地址。

本地模式由 Nginx 提供前端并转发 API。只有启动器挂载 Docker 套接字，主服务通过 Unix 套接字请求创建沙箱。启动器拥有 Docker 管理权限，仅在可信机器运行。沙箱使用按版本隔离的卷子目录。

## 生产部署与分开调试

生产环境见[前后端独立发布](docs/deployment.md)。Nginx 直接提供静态页面，并把 `/api/` 转发到本机 Tomcat。

每次后端部署通过健康检查并切换 `current` 后，ECS 自动清理旧的简评应用和沙箱镜像，保留本次和上一次成功发布的镜像，以及仍被容器引用的镜像。首次部署和回滚时跳过清理。清理失败会在 GitHub Actions 中告警，不影响已成功的发布。清理范围仅限本机，不涉及 ACR、数据卷和数据库备份。

单机部署使用 Linux amd64、systemd、Docker Compose 和 cgroup v2。准备好 [团队镜像和启动器](docs/team.md)，从 `deploy/.env.example` 复制一份 `deploy/.env`（本地 Compose）并设置以下值。首次启动自动创建业务表和 Spring Session JDBC 的两张会话表。切换后，使用旧登录凭据的用户需重新登录一次。之后连续 7 天没有访问才过期。停用账号或修改角色会清除该账号全部登录会话，重新启用后仍需登录。

| 配置 | 用途 |
| --- | --- |
| SESSION_SECRET | 至少 32 个字符的随机密钥，用于计算验证码摘要 |
| RABBITMQ_PASSWORD、POSTGRES_PASSWORD | 首次建卷前设置，使用独立的随机十六进制密码 |
| SMTP_EMAIL、SMTP_PASSWORD | 发件邮箱和 SMTP 授权码。默认使用 smtp.qq.com 的 465 端口，其他服务通过 SPRING_MAIL_HOST 和 SPRING_MAIL_PORT 指定隐式 TLS 地址，替代旧的 SMTP_ADDR |
| MODEL_API_KEY、TEAM_MODEL_URL | 服务端模型凭据与 Anthropic 兼容 HTTPS 地址，默认请求 DeepSeek |
| PADDLEOCR_ACCESS_TOKEN | 上传后将页图提交给飞桨识别 |
| WORKERS | OCR 消费并发数，取值 1–8 |

```sh
docker compose -p resume-review -f deploy/compose.yaml up -d --build
npm --prefix frontend ci
npm --prefix frontend run dev -- --host 127.0.0.1
```

本地开发打开 <http://127.0.0.1:5173>，后端健康检查为 <http://127.0.0.1:8080/actuator/health>。邮箱验证码 5 分钟有效。每个邮箱 60 秒可以发一次，冷却结束后需自行重发。新账号默认是普通用户。管理员首次登录后由数据库授权。

```sql
UPDATE users SET role = 'admin' WHERE email = 'admin@example.test';
```

## 使用

1. 上传 PDF、Word、Excel、PowerPoint、JPEG 或 PNG。上限 10 MB、20 页。Office 由 JODConverter 调用 LibreOffice 转成 PDF，HTML 由 Playwright 调用 Chromium 打印成 PDF，再由 PDFBox 生成页图，字体和分页可能有差异。原件保留。
2. 用户可以先看预览。OCR 按页独立处理，失败页可以重试。向顾问说明需求或粘贴岗位说明，点击批注可定位、讨论、交给 AI 修改或忽略。
3. 选择成员查看公开回复和工具执行过程。停止按钮作用于当前版本的整个团队。
4. 改稿由成员协作完成。审查员检查最新渲染结果后提交。用户可拒绝、采纳或保存为新版本。选择新版本可和父版本并排比较。

## 验证与运维

```sh
mvn -f backend/pom.xml clean package
mvn -f sandbox/pom.xml clean package
npm --prefix frontend ci
npm --prefix frontend run build
```

设置 TEST_DATABASE_URL（JDBC 地址）、TEST_DATABASE_USERNAME、TEST_DATABASE_PASSWORD 和 TEST_AMQP_URL 启用对应集成测试。请使用独立测试库和专用队列。浏览器和 HTTP 验收见[测试说明](testdata/README.md)。

[架构与部署](docs/architecture.md) · [角色与沙箱](docs/team.md) · [角色提示](sandbox/roles/) · [UML](docs/uml/)

## 性能监控

参见[自动采集的运行指标与队列积压](docs/performance.md)。
