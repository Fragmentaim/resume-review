# 简评团队运行环境

每个版本独立保存 CCCC 群组和成员会话。登录用户只能向自己拥有的版本发送消息。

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

## 单机安装

在 Linux amd64 上验证沙箱后执行以下命令。生产环境由发布脚本执行。应用容器的 resume 用户 UID 和 GID 均为 997。

```sh
docker tag resume-team:local resume-team:live
sudo bash scripts/install-team.sh
```

宿主机只向应用挂载 /var/lib/jianping/bridge。系统服务从 launch.sock 接收版本 UUID，检查对应的 team.sock 后按需创建容器。沙箱没有外部网络、Docker socket、宿主机根目录或真实模型密钥。它只挂载本版本的通信目录和 /var/lib/jianping/teams 下的独立状态目录。上传的文件由 Go 按 MCP 请求读取。

所有团队共享 jianping.slice 的内存上限。单个容器最多使用 520 MiB 内存，内存加交换空间最多 2 GiB。宿主机需自行配置交换空间。容器停止后保留状态目录。手动运维时用 docker ps --filter label=app=jianping-team 查看团队实例。

## 成员权限

四个角色都能调用 view_resume、get_ocr_blocks 和 list_annotations。编辑师与设计师能标注、写候选稿。只有编辑师能提交岗位卡片。只有审查员能提交候选稿。审查员没有修改权限，顾问通过 CCCC 传达需求。用户直接指定成员时，消息只发给该成员。

## 成员执行

CCCC 以 custom 运行时托管成员。每个成员由 sandbox member 接收 CCCC 终端消息，实际消息带 event_id。成员从 CCCC 获得群组和角色身份，启动一次 Claude Code 非交互进程，启用受限的 CCCC 和简评 MCP。通过各自的 CLAUDE_CONFIG_DIR 存放 JSONL，后续轮次使用 --continue 恢复该角色的会话。成员不能直接访问通用命令行和文件工具。

同一沙箱用 turn.lock 排队，单次 Claude 退出后释放。成员可以互相派发，接收方会等当前轮次结束再执行。这个约束只适用于一份简历版本，多个版本仍共享服务器资源。页面快照展示最近 200 条聊天和 200 条活动。停止团队不删除聊天、批注或已写入的稿件。
