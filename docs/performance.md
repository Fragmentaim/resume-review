# 自动性能监控

部署脚本读取现有 OTLP 地址。使用统一的 OTEL_EXPORTER_OTLP_ENDPOINT，或分别配置 OTEL_EXPORTER_OTLP_TRACES_ENDPOINT 和 OTEL_EXPORTER_OTLP_METRICS_ENDPOINT。仅配置 Metrics 也会启动基础设施采集，仅配置 Trace 时不启用基础设施采集。普通 docker compose up 不会启动 observability profile。

在云端指标查询中按 service.name 区分 resume-review 与 resume-infra。不同后端可能将点转换成下划线。管理后台的调用明细仍查 SLS，指标没有新增公共 HTTP 接口。新增采样会增加上报数据量。

| 要查的问题 | 指标和判断 |
| --- | --- |
| Java 是否忙于 GC | 对照 jvm.cpu.recent_utilization、jvm.memory.used、jvm.memory.used_after_last_gc、jvm.gc.duration 和 jvm.thread.count。只看堆内存量不能定位分配代码。 |
| 哪个接口慢 | http.server.requests 是直方图，按 uri、method、status 分组。请求速率看 count 的每秒增量，平均延迟用同一窗口的 sum 增量除以 count 增量。 |
| 连接池是否耗尽 | 对照 hikaricp.connections.active、max 和 pending。持续有等待且 active 接近 max 时，对照数据库连接数、锁数量和死锁增量。 |
| PostgreSQL 压力 | postgresql.backends、connection.max、database.locks、deadlocks、commits、rollbacks、temp_files、db_size。共享缓冲命中率用 blks_hit 增量除以 blks_hit 与 blks_read 的增量之和。 |
| OCR 排队 | 按 queue 查看 rabbitmq_detailed_queue_messages_ready、messages_unacked、consumers、messages_acked_total、messages_redelivered_total。后两项看增量。resume.pages 是主队列，resume.retry.5s、resume.retry.30s 是延迟重试，resume.dead 是死信。重试队列和死信没有消费者是正常的。 |
| Linux 服务器 | system.cpu.time、system.cpu.load_average.1m、system.memory.usage、system.disk.io、system.network.io。 |

主服务和基础设施默认每 30 秒导出或采集一次。首次部署自动配置专用角色 resume_monitor，只读取系统统计视图。随机密码保存在发布根目录的 .pg-monitor-password（权限 600），后续发布复用。RabbitMQ 的 Prometheus 插件仅通过容器网络抓取。Collector 只读挂载几个 Linux 统计文件。短于采样间隔的任务可能不会被采到。

管理后台的「性能监控」通过 GET /api/admin/performance 读取云端最近 15 分钟的指标。浏览器仅在页面可见时每 30 秒刷新。查询使用服务端固定的 PromQL，复用 SLS_ENDPOINT、SLS_TRACE_PROJECT 和服务端 SLS 凭据，另需指定 SLS_METRICSTORE 并授予目标库查询权限。未配置时返回 503，查询失败返回 502。样本超过两分钟时当前值显示为横线。页面不会直接访问 PostgreSQL、RabbitMQ 或 JVM。

服务器分区按相邻采样的非空闲 CPU 时间增量占总增量的比例计算整机 CPU。物理内存按 Linux 的 MemTotal 和 MemAvailable 计算，扣除了系统预留，和 JVM 堆上限分开展示。交换空间和系统盘的容量按已用加可用计算，系统盘排除保留块，与 df 的使用率口径一致。容量使用率达 90% 时进度条变为琥珀色。当前单机部署的 Docker 数据目录和根分区位于同一文件系统。

## JVM 持续剖析

从「性能监控」的进程 CPU 或堆内存卡片选择「查看剖析」。主服务使用 Pyroscope Java Agent 采集执行栈和内存分配，按 JFR 格式发送到 Compose 内的 Pyroscope，不经云监控。内存分配按线程本地分配缓冲区（TLAB）内外分别查询，表示时间窗口内的分配采样，不等于存活堆或泄漏大小。火焰图宽度表示包含子调用的占比，点击可放大。热点方法按自身采样量合并，点击进入自身采样量最高的一条路径。

管理员接口 GET /api/admin/profiles/{cpu|memory|outside}?minutes=15 固定查询 resume-review，时间范围最多 7 天。4040 不映射到宿主机。数据存入 profile-data 卷，V2 存储按 168 小时保留策略分批删除过期分区。重建服务时保留此卷。服务中断期间可能缺少采样。未采集沙箱、Chromium 或 LibreOffice。
