#!/usr/bin/env bash
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=byfragments.cn \
  -keyout "$tmp/privkey.pem" -out "$tmp/fullchain.pem" 2>/dev/null
tar -czf - deploy/nginx frontend/dist -C "$tmp" fullchain.pem privkey.pem |
  docker run --rm -i --network none -w /fixture nginx:1.28 bash -ec '
    tar xzf -
    mkdir -p /etc/letsencrypt/live/byfragments.cn /etc/nginx/sites-{enabled,available}
    mv *.pem /etc/letsencrypt/live/byfragments.cn/
    mv frontend/dist deploy/nginx/
    cd deploy/nginx
    site=/etc/nginx/sites-available/byfragments.cn
    touch "$site"
    ln -s "$site" /etc/nginx/sites-enabled/byfragments.cn
    echo "include /etc/nginx/sites-enabled/*;
      server { listen 127.0.0.1:8080; location / { return 200 \$request_uri; } }" >/etc/nginx/conf.d/default.conf
    nginx
    bash deploy-web.sh 1-1
    base=http://127.0.0.1:8081
    curl -fsS "$base/documents/123" | cmp - dist/index.html
    curl -fsS "$base/admin" | cmp - dist/index.html
    test "$(curl -fsS "$base/api/admin/performance")" = /api/admin/performance
    for path in /admin /api/admin/users; do
      test "$(curl -ksS --resolve byfragments.cn:443:127.0.0.1 -o /dev/null -w "%{http_code}" "https://byfragments.cn$path")" = 403
    done
    test "$(curl -ksS --resolve byfragments.cn:443:127.0.0.1 https://byfragments.cn/api/auth/me)" = /api/auth/me
    test "$(curl -sS -o /dev/null -w "%{http_code}" "$base/assets/missing.js")" = 404
    echo old > /var/www/jianping/current/assets/old.js
    echo second >dist/index.html
    bash deploy-web.sh 2-1
    test "$(curl -fsS "$base/assets/old.js")" = old
    echo invalid_config >>byfragments.cn
    if bash deploy-web.sh 3-1; then exit 1; fi
    nginx -t
    test "$(curl -fsS "$base/")" = second
    cp "$site" byfragments.cn
    echo third >dist/index.html
    bash deploy-web.sh 4-1
    test "$(curl -fsS "$base/")" = third
    test ! -d /var/www/jianping/releases/1-1
  '
