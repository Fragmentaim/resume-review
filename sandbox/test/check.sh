#!/usr/bin/env bash
set -euo pipefail
root=$(mktemp -d)
name=jp-test-$$
cleanup() {
  docker logs "$name" 2>&1 | tail -15
  docker rm -fv "$name"
  kill "$provider"
  tail -40 "$root/provider.log"
  rm -rf "$root"
}
trap cleanup EXIT
mkdir "$root/bridge"
python3 -u sandbox/test/provider.py "$root/bridge" >"$root/provider.log" 2>&1 &
provider=$!
sudo chown 10001:"$(id -g)" "$root/bridge"
sudo chmod 770 "$root/bridge"
docker run -d --name "$name" --network none --read-only --cap-drop ALL --security-opt no-new-privileges --pids-limit 400 --memory 1500m --cpus 2 --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m --mount type=bind,src="$root/bridge",dst=/bridge --mount type=volume,dst=/state jp-ci
ready() {
  for i in {1..30}; do test -S "$root/bridge/control.sock" && return; sleep 1; done
  return 1
}
ready
id=$(docker logs "$name" 2>&1|awk '/ready g_/{print $NF}'|tail -1)
ipc() {
 jq -nc --arg id "$id" --arg op "$1" --argjson args "$2" '{v:1,op:$op,args:({group_id:$id,by:"user"}+$args)}' |docker exec -i "$name" sandbox ipc
}
ipc actor_list '{}'|jq -e '[.actors[]|select(.enabled and (.running|not))]|length==4'
ipc send '{"text":"请查看原文","to":["advisor"],"message_mode":"send"}'
for i in {1..45}; do
  if grep -q 'MCP /mcp/designer tools/call' "$root/provider.log"; then break; fi
  sleep 1
done
grep -q 'MCP /mcp/advisor tools/call' "$root/provider.log"
grep -q 'MCP /mcp/designer tools/call' "$root/provider.log"
if grep -q 'UNEXPECTED TOOL' "$root/provider.log"; then exit 1; fi
docker stats --no-stream "$name"
ipc actor_list '{}' | jq -e '[.actors[]|select(.running)|.id]|sort==["advisor","designer"]'
ipc group_stop '{}' | jq -e '.running == false'
docker restart --time 25 "$name"
ready
ipc ledger_search '{"kind":"chat"}'|jq -e 'any(.events[];.by=="advisor" and .data.to==["designer"])'
ipc actor_list '{}' | jq -e 'all(.actors[];.enabled and (.running|not))'
