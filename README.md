# 简评 · 简历多智能体评审系统

上传 PDF 后，用户可以看简历预览、提交可选的岗位 JD 或背景信息、实时接收评审意见，并查看原版、AI 改稿和复评分数。每份简历独立保留版本历史。管理员可以启停用户账号，按模型、角色和状态查看调用记录。

## 运行

需要 Docker 和 Docker Compose。先复制 `.env.example` 为 `.env`，写入长度至少为 32 的随机 `SESSION_SECRET`、自设的管理员密码和 `MODEL_API_KEY`。不配置密钥时，可把 `MODEL_MODE` 改为 `fixture`，用 [合成样例简历](testdata/sample.pdf) 演示交互。该模式运行固定样例结果，改稿只适用于仓库中的合成样例。

```sh
docker compose up --build
```

打开 <http://127.0.0.1:8080>。普通用户可以注册。管理员用 `ADMIN_EMAIL`、`ADMIN_PASSWORD` 登录，服务首次启动时创建该账号。PG 数据和简历文件各自保存在 Compose 卷中。远程部署时通过 HTTPS 反向代理提供访问，并将 `COOKIE_SECURE` 设为 `true`。代理需支持长连接，关闭对 SSE 响应的缓冲。

设置 `AUTH_MODE=email` 后，管理员和普通用户统一用邮箱验证码登录。首次验证自动创建账号，已有邮箱继续使用原账号。只有 `EMAIL_ADMIN_EMAIL` 指定的邮箱拥有管理员权限，此模式会要求密码会话重新登录。配置 `SMTP_ADDR`（例如 `smtp.qq.com:465`）、`SMTP_EMAIL` 和 `SMTP_PASSWORD`，发信使用隐式 TLS。

### 本地开发

需要 Go 1.25、Node.js 22、PostgreSQL 16、Poppler 的 `pdfinfo` 和 `pdftoppm`，以及 Chrome、Edge 或 Chromium。将 `DATABASE_URL` 改成当前 PostgreSQL 连接串。Chromium 不在默认位置时，设置 `CHROME_PATH`。

```sh
npm --prefix web ci
npm --prefix web run build
go run ./cmd/server
```

开发前端时可另开一个终端运行 `npm --prefix web run dev`，使用 Vite 地址访问；它会将 `/api` 转发到 `127.0.0.1:8080`。

### GitHub Actions 发布

PR 运行 Go 检查和前端构建。`main` 更新后，Actions 将 Linux amd64 应用镜像按提交 SHA 发布到 GitHub Container Registry，再用镜像 digest 部署。首次部署从同一仓库拉取同步的官方 PostgreSQL 16 镜像。

Chromium、Poppler 和字体放在按 Dockerfile 内容标识的运行时镜像里。发布时固定 Go 二进制和前端产物所在镜像层的文件时间戳。服务器按层摘要复用已有内容，应用产物内容变化时才需要下载对应的新层。修改 Dockerfile 会生成新的运行时镜像。

在 Linux 服务器上安装 Docker、Compose 和 curl。在 SSH 部署用户的家目录下建立 `~/resume-review/.env`，按 `.env.example` 设置运行参数和密钥。小内存机器可设 `WORKERS=1`。

在仓库设置中配置 Actions Secret `DEPLOY_SSH_KEY` 和三个 Actions 变量 `DEPLOY_USER`、`DEPLOY_KNOWN_HOSTS`、`DEPLOY_HOST`。`DEPLOY_KNOWN_HOSTS` 使用已核对指纹的 OpenSSH 主机公钥记录。设好 `DEPLOY_HOST` 后，后续 `main` 提交会触发远程部署。

Deploy 步骤记录提交、镜像 digest 和 HTTP 验证结果。新应用启动失败时，先输出容器日志，再恢复上一版应用镜像。数据库和简历文件使用同一 Compose 项目的持久卷。

## 评审与改稿

- Go 保存 PDF，并用 Poppler 生成复用的页图。排版和内容智能体并行评审；补充信息非空时岗位智能体判定是否包含可核对的要求。每个角色在 Eino 中持有独立的模型对话和工具，绑定仓库里的 [排版](skills/layout/SKILL.md)、[内容](skills/content/SKILL.md) 或 [岗位](skills/job/SKILL.md) Skill。
- 智能体通过工具提交结构化意见。Go 验证并保存后，通过 AG-UI 事件和 SSE 推到浏览器；浏览器可按事件编号继续接收。排版和内容各 10 分，逐条扣分后最低为 0 分；岗位匹配的硬门槛单列。
- 改稿智能体使用临时工作区编写 HTML/CSS。Chromium 生成 PDF，实际页图回到智能体用于检查。最多渲染五次。编辑回合用尽时，单独请求模型从已渲染的候选中做最终选择。选定结果保存为新版本，可下载或使用相同上下文复评。
- 默认模型为 `MiniMax-M3.1-Flash`，使用低推理强度来缩短页图审阅和工具交互的等待时间。可用 `MODEL_LAYOUT`、`MODEL_CONTENT`、`MODEL_JOB`、`MODEL_REVISION` 分别覆盖模型；这些角色配置需要支持图像和工具调用。

[接口、数据模型与职责](docs/architecture.md) · [UML 用例图、类图和顺序图](docs/uml/)

## 验证

```sh
go test ./...
go vet ./...
npm --prefix web run build
```

准备 Python 3.12 和 `requests`、`playwright`，再用已有 Chrome 配置 `CHROME_PATH`（或运行 `python -m playwright install chromium`）。将管理员密码设置到当前终端的 `SMOKE_ADMIN_PASSWORD`，然后对测试实例运行以下两条命令。脚本会创建合成简历和测试账号。

```sh
python testdata/smoke.py --base http://127.0.0.1:8080
python testdata/browser_smoke.py --base http://127.0.0.1:8080
```

用真实模型验收时，为 `smoke.py` 加 `--live`，它会使用仓库里的合成样例，检查真实模型输出、渲染、下载和复评。耗时会随网关和回合数变化。
