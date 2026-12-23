# 简评团队运行环境

每个版本独立保存 CCCC 群组和成员会话。登录用户只能向自己拥有的版本发送消息。

关闭网页后，团队继续在沙箱内工作。主服务每 5 分钟通过 `launch.sock` 查询一次运行中的团队容器。只有沙箱已退出、没有 SSE 订阅、没有进行中的请求且查询期间没有新请求完成时，才释放内存会话并撤销该版本的回调凭据。查询失败时保留会话。草稿和历史保留在磁盘上。

`add_annotation` 统一接收 `annotations` 数组，单条批注也放进数组。成功时返回 `annotation_ids`。

## 两个 Spring Boot 进程

主服务在同一个 Tomcat 中使用两个端口。8080 处理登录与用户业务。9741 只接收沙箱的 POST 回调，用版本会话凭据鉴权，不复用用户登录态。SandboxClient 先通过 launch.sock 请求宿主机启动容器，再调用沙箱的 9742 端口。

沙箱有独立的 [pom.xml](../sandbox/pom.xml)。从仓库根目录运行 `mvn -f sandbox/pom.xml clean package` 可单独执行测试并生成 `sandbox/target/sandbox.jar`。镜像以 Java 17 运行该文件。CCCC 仍通过自己的 Unix 套接字交换 JSON。Hook 通过容器内回环地址调用沙箱，不新建 JVM。

[沙箱配置](../sandbox/src/main/resources/application.properties) 集中维护模型、推理强度、输出上限、压缩窗口和空闲时间。启动器为每次会话传入 TEAM_TOKEN。Spring 在启动时绑定配置，修改后需要重新启动沙箱。History 检测到 15 分钟无相关文件变化时请求团队停止，返回后关闭 Spring 上下文并释放 CCCC。

## 本地构建

在原生 Linux amd64、Ubuntu 24.04 上，从仓库根目录执行。需要 Rust 1.91 以上、CMake、OpenSSL 开发包、JDK 17、Maven 3.9、Docker 和现有简评依赖。GitHub Actions 的 CCCC sandbox 工作流执行同样的构建和离线测试。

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

测试使用合成模型响应和测试 MCP，实际运行 CCCC、Claude Code 及两个独立的成员会话。它检查四人待命、顾问向设计师派发、工具可见范围、停止与重启恢复。业务 MCP 的权限、版本归属及确认保存由 Java 集成测试覆盖。设置 TEST_DATABASE_URL（JDBC 地址）、TEST_DATABASE_USERNAME、TEST_DATABASE_PASSWORD 和 CHROME_PATH 后运行 `mvn -f backend/pom.xml test`。

## 角色配置

每个 `sandbox/roles/<角色>/` 目录包含系统提示 `CLAUDE.md`、Microsoft APM 清单 `apm.yml` 和锁文件。构建时将角色提示与公共通信说明 `sandbox/team.md` 合成一份系统提示，由 Claude Code 启动参数加载，每个角色通过清单选择 `sandbox/skills/` 中的 Skill 和自己的简评 MCP 地址。CCCC 在启动会话时另行注入协作 MCP，业务权限仍由 Java 校验。

构建时使用 APM 1.0.0 执行冻结安装。镜像只带角色提示、`.claude/skills` 和 `.mcp.json`，运行时无需安装 APM。仅修改系统提示无需更新锁文件。改动 Skill 或 MCP 后，在仓库根目录使用同版本的 `apm` 重新生成锁文件并检查差异。

```sh
(
  set -eu
  tmp=$(mktemp -d)
  trap 'rm -rf "$tmp"' EXIT
  cp -R sandbox/roles sandbox/skills "$tmp/"
  for role in "$tmp"/roles/*; do
    (cd "$role" && apm install --target claude)
    cp "$role/apm.lock.yaml" "sandbox/roles/${role##*/}/"
  done
)
```

## 单机安装

在 Linux amd64 上验证沙箱后执行以下命令。生产环境由发布脚本执行。应用容器的 resume 用户 UID 和 GID 均为 997。

```sh
docker tag resume-team:local resume-team:live
sudo bash deploy/systemd/install-team.sh
```

宿主机通过 launch.sock 接收版本 UUID 和本次会话的随机凭据，按需创建沙箱。主服务向 http://resume-team-{版本 UUID}:9742 发送指令。沙箱通过 http://jianping-gateway:9741 回传 MCP、模型请求、日志和状态通知。两个方向都通过 Authorization 请求头传递 Bearer 凭据。关闭会话后网关撤销凭据，下次启动时会替换凭据不匹配的旧容器。

沙箱只接入 Docker 内部网络 jianping-teams。该网络使用 isolated 网关模式，部署前需要 Docker Engine 支持该模式。各沙箱在网络上可相互寻址，业务接口按凭据隔离。Hook 只接受容器内回环请求。应用的用户 API只绑定默认网络，两个内部端口均不向宿主机发布。沙箱只挂载本版本的共享目录及独立状态目录，不挂载 Docker socket 和宿主机根目录。真实模型密钥由主服务持有。

所有团队共享 jianping.slice 的内存上限。单个容器最多使用 2400 MiB 内存，内存加交换空间最多 4 GiB。宿主机需自行配置交换空间。容器停止后保留状态目录。手动运维时用 docker ps --filter label=app=jianping-team 查看团队实例。

## 成员权限

四个角色都能调用 view_resume、get_ocr_blocks 和 list_annotations。编辑师与设计师能标注、写候选稿。只有编辑师能提交岗位卡片。只有审查员能提交候选稿。审查员没有修改权限，顾问通过 CCCC 传达需求。用户直接指定成员时，消息只发给该成员。

## 候选稿工作目录

同一版本的四个成员使用同一个 /work。首次启动时只复制当前版本的 PDF（如有）和 PNG 页图到只读的 /work/original。/work/draft/resume.html 与 resume.css 持久化在该版本的 bridge/draft 下，首次从候选稿、已采纳稿或正式 HTML 初始化。只有上传原件时从空白文件开始。容器重启后继续使用现有工作文件。/work/tmp 供临时处理，重启后清空。

四个成员都能通过 Read、Glob 和 Grep 查阅工作区。Read 还可读取本会话的工具结果。顾问和审查员只读，编辑师能修改 HTML，设计师能修改 HTML 和 CSS。文件直接由 Claude Code 读写，保留工具事件上报。同一文件同时写入可能丢失修改，需通过团队交接避免。编辑师仅修改正文属于角色指令，文件系统仅区分文件权限。

render_draft 读取共享文件并生成不可变预览快照。审查后如文件内容变化，submit_draft 会要求重新渲染和验收。用户采纳的始终是已提交的快照。拒绝时恢复上一次已采纳稿或源版本。模型使用 deepseek-flash[1m]，推理强度 high，单次请求输出预算 64000，自动压缩窗口 786432。

## 排查角色中途退出

观测后台选择“运行事件”，按版本 ID、角色或会话 ID 筛选。沙箱通过 /runtime/{role} 上报会话开始、结束、异常退出和文件访问拒绝。启用原生观测时，Claude Code 通过 /v1/logs 提交日志，链路和指标发送至内部 Collector。

主服务通过 /send 和 /stop 控制团队，启动器通过 /members 检查沙箱就绪状态。/hook/{role}/{pid} 只接受本机请求。消息、任务和工具活动由 History 写入共享目录的 history.json，主服务收到 /changed 后读取并通过 SSE 更新页面。

进程被强制结束时可能缺少 SessionEnd。可查同一版本和角色的 ActorStop，核对 CCCC 返回的 reason 和 exit_code。容器内存和 OOM 情况需要另查宿主机记录。

未配置云端归档时查应用标准输出中的 agent.runtime。CI 通过离线接收端打印 RUNTIME。云端沿用已有 ARMS 与 SLS，计数指标 agent.runtime.events 只按角色、事件类别和失败标记分组。

Linux 沙箱在 SessionStart 注册 ProcessHandle.onExit()，按 PID 监听 Claude 进程退出。ProcessExit 的 missing_session_end 表示没有观测到对应的结束钩子。Claude 可能在同一会话中重启，排查时同时核对 PID 和 session_id。仅凭这条记录无法判定信号来源。每个进程的 PID 仅在当前容器中有意义。
