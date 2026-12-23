# 前后端独立发布

| 入口 | 处理方式 |
| --- | --- |
| https://byfragments.cn | 宿主机 Nginx 读取 /var/www/jianping/current，页面路由回退到 index.html |
| /assets/ | 按文件名长期缓存，找不到时再查上一版，仍找不到返回 404 |
| /api/ | 同源反代至 127.0.0.1:8080，保留路径、Cookie 和 CSRF 请求头，关闭 SSE 缓冲 |
| /admin 和 /api/admin/ | 公网拒绝访问。通过 127.0.0.1:8081 的 Nginx 入口登录，接口仍由 Spring Security 校验管理员身份 |
| 127.0.0.1:8080/actuator/health | 仅用于本机后端探活，检查数据库和 RabbitMQ |

## 发布顺序

[前端工作流](../.github/workflows/frontend.yml) 构建 React，在隔离容器里验证 Nginx，向 ECS 传输 dist、站点配置和发布脚本。普通页面更新只原子替换 current 链接。配置发生变化时才执行 nginx -t 和平滑重载。校验入口 HTML 失败时恢复原链接与配置。静态文件保留两个成功版本，避免仍打开的页面无法加载旧的懒加载模块。

[后端工作流](../.github/workflows/backend.yml) 测试并发布 Java 和团队镜像。服务端主目录仍为 ~/resume-review，保留 .env、releases、current、数据卷与原 Compose 项目名。后端发布使用原有单机容器替换流程，替换期间 API 和 SSE 可能短暂中断。静态文件不受影响。

两条工作流按路径独立触发，也可在 main 手动运行。修改共享 SSH 脚本会触发两条工作流。跨端变更需保持接口兼容，若有破坏性变更应分步发布。前端不需要 ACR 凭据。两条工作流都使用 DEPLOY_HOST、DEPLOY_USER、DEPLOY_KNOWN_HOSTS 变量和 DEPLOY_SSH_KEY 密钥。

## 首次切换

1. 确认 ECS 已安装宿主机 Nginx，站点链接 /etc/nginx/sites-enabled/byfragments.cn 指向 /etc/nginx/sites-available/byfragments.cn。保留现有证书、私钥与 ACME 目录，路径见[站点配置](../deploy/nginx/byfragments.cn)。预留回环端口 8081。部署账号须有执行发布脚本的 sudo 权限。
2. 首次先发布前端，旧版 Java 仍可提供 API。确认公网首页、详情页和私有管理页能打开后再替换后端。若后端先到达发布步骤且静态目录尚未就绪，后端工作流会停止，前端就绪后重跑后端发布即可。
3. 使用 SSH 转发访问管理页，例如 `ssh -N -L 18081:127.0.0.1:8081 admin@服务器地址`。本地打开 <http://127.0.0.1:18081/admin>。不要开放 8080、8081、9741 或 9742 到公网。

部署目录中的 Compose 用于现行团队版数据库。早期 workflow_runs 数据库的迁移脚本仅保留在历史提交中，不再随每次部署执行。
