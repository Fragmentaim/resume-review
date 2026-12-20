#!/usr/bin/env bash
set -euo pipefail
root=$(mktemp -d)
trap 'docker logs jp-ci 2>&1 | tail -20; docker rm -f jp-ci; kill "$provider"; tail -40 "$root/provider.log"' EXIT
chmod 777 "$root"
python3 -u sandbox/test/provider.py "$root" >"$root/provider.log" 2>&1 &
provider=$!
docker run -d --name jp-ci --network none --read-only --cap-drop ALL --security-opt no-new-privileges --pids-limit 400 --memory 1500m --cpus 2 --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m --mount type=bind,src="$root",dst=/bridge --mount type=volume,dst=/state jp-ci
for i in {1..30}; do test -S "$root/control.sock" && break; sleep 1; done
id=$(docker logs jp-ci 2>&1|awk '/ready g_/{print $NF}'|tail -1)
ipc() {
 jq -nc --arg id "$id" --arg op "$1" --argjson args "$2" '{v:1,op:$op,args:({group_id:$id,by:"user"}+$args)}' |docker exec -i jp-ci sandbox ipc
}
ipc actor_list '{}'|jq -e '[.actors[]|select(.enabled and (.running|not))]|length==4'
ipc send '{"text":"请查看原文","to":["advisor"],"message_mode":"send"}'
for i in {1..40};do
 if grep -q 'MCP /mcp/advisor tools/call' "$root/provider.log";then
  docker stats --no-stream jp-ci
  ipc actor_list '{}' | jq -e '[.actors[]|select(.running)|.id]==["advisor"]'
  exit 0
 fi
 sleep 1
done
ipc actor_start '{"actor_id":"advisor"}' || true
docker exec jp-ci sh -c 'tail -10 /state/cccc/daemon/ccccd-diagnostics.log; find /state/advisor -type f |head -25'
exit 1
