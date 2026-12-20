#!/usr/bin/env bash
set -euo pipefail
root=$(mktemp -d)
name=jp-test-$$
cleanup() {
  docker logs "$name" 2>&1 | tail -15
  docker rm -fv "$name"
  kill "$provider"
  grep -E "MCP |TOOLS |UNEXPECTED" "$root/provider.log" || cat "$root/provider.log"
  rm -rf "$root"
}
trap cleanup EXIT
mkdir "$root/bridge" "$root/state"
python3 -u sandbox/test/provider.py "$root/bridge" >"$root/provider.log" 2>&1 &
provider=$!

docker run -d --name "$name" --user "$(id -u):$(id -g)" --network none --read-only --cap-drop ALL --security-opt no-new-privileges --pids-limit 400 --memory 1500m --cpus 2 --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m --mount type=bind,src="$root/bridge",dst=/bridge --mount type=bind,src="$root/state",dst=/state resume-team:local
ready() {
  for i in {1..30}; do test -S "$root/bridge/control.sock" && return; sleep 1; done
  return 1
}
ready
control() {
  curl --fail --silent --show-error --unix-socket "$root/bridge/control.sock" "http://localhost/$1" "${@:2}"
}
control members | jq -e '[.[]|select(.enabled and (.running|not))]|length==4'
control send -d '{"id":"fixture-1","role":"advisor","text":"请查看原文"}'
for i in {1..24}; do
  if grep -q 'MCP /mcp/designer tools/call' "$root/provider.log"; then break; fi
  sleep 1
done
control messages | jq -c '.[].data'
grep -q 'MCP /mcp/advisor tools/call' "$root/provider.log"
grep -q 'MCP /mcp/designer tools/call' "$root/provider.log"
if grep -q 'UNEXPECTED TOOL' "$root/provider.log"; then exit 1; fi
docker stats --no-stream "$name"
control activity | jq -e 'any(.[];.actor=="advisor" and .tool=="view_resume" and .status=="done")'
control members | jq -e '[.[]|select(.running)|.id]|sort==["advisor","designer"]'
control stop -X POST
docker restart --timeout 25 "$name"
ready
control activity | jq -e 'any(.[];.actor=="advisor" and .tool=="view_resume" and .status=="done")'
control messages | jq -e 'any(.[];.by=="advisor" and .data.to==["designer"])'
control members | jq -e 'all(.[];.enabled and (.running|not))'
