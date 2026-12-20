# 简评团队试运行

默认的 Compose 部署仍使用 Eino。以下流程只给一个已授权的简历版本开放团队面板，适合独立测试实例。选中其他版本不会改变这个工作组的目标。切换前先验证本机内存、真实模型、业务工具和历史恢复。不要把同一份会话目录绑定给另一份简历。

## 本地构建

在原生 Linux amd64、Ubuntu 24.04 上，从仓库根目录执行。需要 Rust 1.91 以上、CMake、OpenSSL 开发包、Go 1.25、Docker 和现有简评依赖。GitHub Actions 的 CCCC sandbox 工作流执行同样的构建和离线测试。

```sh
root=$PWD
src=$(mktemp -d)
git clone https://github.com/ChesterRa/cccc.git "$src"
(
  cd "$src"
  git checkout 5390d6c2b9833c62bc6fc837f1d2da764a0d5fb1
  git apply "$root/sandbox/cccc.patch"
  mkdir -p web/dist
  echo 'Web console disabled' > web/dist/index.html
  cargo build --locked -p cccc --bin cccc
)
bash sandbox/build.sh "$src/target/debug/cccc"
bash sandbox/test/check.sh
```

测试使用合成模型响应和测试 MCP，实际运行 CCCC、Claude Code 及两个独立的成员会话。它检查四人待命、顾问向设计师派发、工具可见范围、停止与重启恢复。业务 MCP 的权限、版本归属及确认保存由 Go 集成测试覆盖。设置 TEST_DATABASE_URL 和 CHROME_PATH 后运行 `go test -race ./internal/resume ./cmd/sandbox`。

## 绑定简历

1. 在独立的简评实例上传合成简历，等待 OCR 结束。从 GET /api/documents 返回的 currentVersionId 取得版本 UUID。
2. 在 Go 进程环境设置 TEAM_VERSION_ID、TEAM_BRIDGE_DIR（短的私有绝对路径）和 MODEL_API_KEY。默认使用 https://api.deepseek.com/anthropic，可设置 TEAM_MODEL_URL 选择授权的 Anthropic 兼容网关。即便选择 fixture，显式启用团队后也会调用真实模型。测试实例不要使用真实简历。重启 Go 进程。仅此模式创建 annotations 和 job_matches。
3. 在同一 Linux 主机上使用同一非 root 用户，给启动脚本设置相同的 TEAM_VERSION_ID、TEAM_BRIDGE_DIR，并指定独立的 TEAM_STATE_DIR。可选 MODEL_NAME，默认 deepseek-flash。运行 `bash sandbox/run.sh`。脚本按版本创建隔离容器，停止后保留会话目录。用 `docker stop "sandbox-$TEAM_VERSION_ID"` 停止。取消 TEAM_VERSION_ID 后重启 Go 服务即可退出试运行。
4. 登录该版本所属账号并打开版本。预览旁可以选择成员、发消息、查看工具执行、处理批注和确认候选稿。选择其他版本仍能使用原有评审。候选稿须由审查员渲染并提交，用户采纳后才能单独保存。新版本沿用已有 OCR 投递链路。

## 运行边界

- 应用持有数据库、文件和模型凭据。容器只挂对应版本的通信目录和会话目录，不挂 Docker Socket、应用目录或简历数据卷。容器没有外网，Claude 的回环代理通过 team.sock 访问有限的业务 MCP 和模型接口。control.sock 提供发言、组停止、成员、消息及执行记录。两个 socket 均位于同一用户的私有目录。
- CCCC 负责启动成员和维护团队账本。补丁固定工具集合并使用 dontAsk。角色共享容器的操作系统身份，角色权限由固定 MCP 路由和服务端检查实施。禁止开放通用文件、命令、任意 HTTP、插件与成员管理能力。工作区隔离与容器内进程隔离的能力不同。
- 已完成的 Claude 消息块从 JSONL 增量读取，按成员和调用 ID 合并工具结果。前端只接收公开文本、工具名和状态。最近 200 条消息和 200 个执行片段通过 SSE 快照更新。原始工具内容、图片和隐藏推理不进入执行面板。停止调用 CCCC group_stop，保留历史，未实现强制取消所有既有待投递消息。
- 候选稿和当前稿位于来源版本的 draft 目录。每份用一个原子替换的 JSON 文件保存 HTML、CSS、修订标识、渲染引用和提交状态。预览显示 Chromium 生成的 PNG。未启用任意脚本执行。每个版本只运行一个 Go 实例，草稿并发检查在该进程内完成。
- 试运行未接管生产工作流、旧历史、SLS 逐次模型观测、自动创建工作区和容器回收。现有 Eino 所用表和入口继续保留。正式切换前需要对目标机器单独完成端到端容量与隔离验收。
