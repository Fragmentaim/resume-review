# 本地端到端验收

脚本使用合成简历、独立测试库和仅监听 127.0.0.1 的测试邮箱。示例命令在 Linux 上运行，要求已安装项目运行依赖、Python 3.12、OpenSSL 和 Chrome。测试邮箱只接收 example.test 域名的邮件，不向外投递。

## 1　准备收件箱

在仓库根目录执行。临时目录保存测试证书与验证码，结束后可删除。

```sh
python -m venv /tmp/resume-test-venv
. /tmp/resume-test-venv/bin/activate
pip install requests playwright aiosmtpd
export MAIL_ROOT="$(mktemp -d)"
export SMOKE_MAIL_DIR="$MAIL_ROOT/inbox"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=localhost \
  -addext 'subjectAltName=IP:127.0.0.1' -keyout "$MAIL_ROOT/inbox.key" -out "$MAIL_ROOT/inbox.crt"
python testdata/inbox.py --cert "$MAIL_ROOT/inbox.crt" --key "$MAIL_ROOT/inbox.key" &
mail_pid=$!
```

## 2　启动测试服务

设置 MODEL_API_KEY 和 PADDLEOCR_ACCESS_TOKEN。上传会向飞桨发送合成页图，脚本不会向真实模型发消息。准备隔离的 RabbitMQ 测试实例，并将下方 PostgreSQL 连接参数替换为空测试库的配置。请使用独立的文件目录，避免把演示段落写进正式版本。下方用 keytool 为测试进程创建独立的邮件证书信任库。

```sh
export SESSION_SECRET="$(openssl rand -hex 32)" SERVER_PORT=8080
export PGHOST=127.0.0.1 PGPORT=5432 PGDATABASE=resume_test PGUSER=resume PGPASSWORD=local-test
export SPRING_DATASOURCE_URL="jdbc:postgresql://$PGHOST:$PGPORT/$PGDATABASE?sslmode=disable"
export SPRING_DATASOURCE_USERNAME="$PGUSER" SPRING_DATASOURCE_PASSWORD="$PGPASSWORD"
export SPRING_MAIL_HOST=127.0.0.1 SPRING_MAIL_PORT=14650 SMTP_EMAIL=mail@example.test SMTP_PASSWORD=local-test
export AMQP_URL=amqp://resume:local-test@127.0.0.1:5672/ DATA_DIR="$MAIL_ROOT/data"
export COOKIE_SECURE=false
export CHROME_PATH=/usr/bin/google-chrome
npm --prefix frontend ci
npm --prefix frontend run dev -- --host 127.0.0.1 --port 8081 --strictPort &
web_pid=$!
mvn -f backend/pom.xml -B package
keytool -importcert -alias inbox -keystore "$MAIL_ROOT/trust" -storepass changeit -file "$MAIL_ROOT/inbox.crt" -noprompt
java -Djavax.net.ssl.trustStore="$MAIL_ROOT/trust" -Djavax.net.ssl.trustStorePassword=changeit -cp 'backend/target/classes:backend/target/dependency/*' cn.byfragments.resume.Application &
server_pid=$!
```

## 3　验证

在同一终端运行。两个脚本都会请求管理员验证码，按单邮箱限制至少间隔 60 秒。浏览器截图参数可省略。

```sh
psql -c "INSERT INTO users (id,email,role,enabled,created_at) VALUES (gen_random_uuid(),'admin@example.test','admin',true,now())"
python testdata/smoke.py
sleep 60
python testdata/browser_smoke.py --screenshots "$MAIL_ROOT/shots"
kill "$web_pid" "$server_pid" "$mail_pid"
```

沙箱协作验收见 [团队测试](../docs/team.md)。
