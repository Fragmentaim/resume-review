# 自动性能监控

部署脚本读取现有 OTLP 地址。使用统一的 OTEL_EXPORTER_OTLP_ENDPOINT，或分别配置 OTEL_EXPORTER_OTLP_TRACES_ENDPOINT 和 OTEL_EXPORTER_OTLP_METRICS_ENDPOINT。仅配置 Trace 时不启用基础设施采集。普通 docker compose up 不会启动 observability profile。

在云端指标查询中按 service.name 区分 resume-review 与 resume-infra。不同后端可能将点转换成下划线。管理后台的调用明细仍查 SLS，指标没有新增公共 HTTP 接口。新增采样会增加上报数据量。

| 要查的问题 | 指标和判断 |
| --- | --- |
| Java 是否忙于 GC | 对照 jvm.cpu.recent_utilization、jvm.memory.used、jvm.memory.used_after_last_gc、jvm.gc.duration 和 jvm.thread.count。只看堆内存量不能定位分配代码。 |
| 哪个接口慢 | http.server.requests 是直方图，按 uri、method、status 分组。请求速率看 count 的每秒增量，平均延迟用同一窗口的 sum 增量除以 count 增量。 |
| 连接池是否耗尽 | 对照 hikaricp.connections.active、max 和 pending。持续有等待且 active 接近 max 时，对照数据库连接数、锁数量和死锁增量。 |
| PostgreSQL 压力 | postgresql.backends、connection.max、database.locks、deadlocks、commits、rollbacks、temp_files、db_size。共享缓冲命中率用 blks_hit 增量除以 blks_hit 与 blks_read 的增量之和。 |
| OCR 排队 | 按 queue 查看 rabbitmq_detailed_queue_messages_ready、messages_unacked、consumers、messages_acked_total、messages_redelivered_total。后两项看增量。resume.pages 是主队列，resume.retry.5s、resume.retry.30s 是延迟重试，resume.dead 是死信。重试队列和死信没有消费者是正常的。 |
| 服务器与容器 | system.cpu.time、system.cpu.load_average.1m、system.memory.usage、system.disk.io、system.network.io。按 container.name 查看 container.cpu.percent、container.memory.percent 和 container.restarts。CPU 以单核 100% 计，内存按 Docker 限额计，重建容器会重置重启次数。 |

主服务和基础设施默认每 30 秒导出或采集一次。部署时自动创建专用登录角色 resume_monitor、设置随机密码，使用系统统计视图，不授予业务表读写权限。RabbitMQ 的 Prometheus 插件仅通过容器网络抓取。Collector 只读挂载几个 Linux 统计文件。宿主机 jianping-metrics.timer 每分钟读取本项目及团队沙箱的 Docker 统计并投递到 127.0.0.1:14318，Collector 不持有 Docker Socket。短于采样间隔的任务可能不会被采到。
