#!/usr/bin/env bash
set -euo pipefail
root=$(mktemp -d)
name=jp-test-$$
cleanup() {
  docker exec "$name" sh -c 'cat /sys/fs/cgroup/memory.events; tail -n 6 /state/*/daemon.log' || true
  grep -hE '"kind":"(actor.stop|runtime.delivery)"' "$root"/state/cccc/groups/*/ledger.jsonl || true
  docker logs "$name" 2>&1 | tail -15
  docker rm -fv "$name"
  kill "$provider"
  grep -E "RUNTIME |STEP |RESULT |MCP |TOOLS |UNEXPECTED|MISSING|DENIED" "$root/provider.log" || cat "$root/provider.log"
  rm -rf "$root"
}
trap cleanup EXIT
mkdir -p "$root/bridge/draft" "$root/bridge/original" "$root/state"
touch "$root/bridge/draft/resume.html" "$root/bridge/draft/resume.css"
echo sample > "$root/bridge/original/resume.pdf"
python3 -u sandbox/test/provider.py "$root/bridge" >"$root/provider.log" 2>&1 &
provider=$!

docker run -d --name "$name" --user "$(id -u):$(id -g)" --network none --read-only --cap-drop ALL --security-opt no-new-privileges --pids-limit 400 --memory 2400m --memory-swap 4g --cpus 1.5 --mount type=bind,src="$root/bridge/draft",dst=/work/draft --mount type=bind,src="$root/bridge/original",dst=/work/original,readonly --tmpfs /work/tmp:rw,noexec,nosuid,nodev,mode=1777 --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m --mount type=bind,src="$root/bridge",dst=/bridge --mount type=bind,src="$root/state",dst=/state resume-team:local
ready() {
  for i in {1..75}; do test -S "$root/bridge/control.sock" && return; sleep 1; done
  return 1
}
ready
docker exec "$name" test ! -w /work/original/resume.pdf
control() {
  curl --fail --silent --show-error --unix-socket "$root/bridge/control.sock" "http://localhost/$1" "${@:2}"
}
control members | jq -e '[.[]|select(.enabled and (.running|not))]|length==4'
control send -d '{"id":"fixture-1","role":"advisor","text":"请查看原文"}'
check_calls() {
  jq -e 'any(.tasks[]; .title=="检查版式" and .assignee=="designer" and .id and .status)' "$root/bridge/history.json"
  control activity | jq -e '[.[] | select(.tool=="view_resume" and .status=="done") | .actor] | unique == ["advisor","designer"]'
}
for i in {1..75}; do
  if grep -q DENIED "$root/provider.log"; then break; fi
  sleep 1
done
check_calls
control activity | jq -e '[.[] | select(.actor=="advisor" and .status=="done") | .tool] | contains(["cccc_bootstrap","cccc_help"])'
grep -q DENIED "$root/provider.log"
grep -q 'RUNTIME /runtime/advisor .*PostToolUse\b.*Skill' "$root/provider.log"
grep -q 'RUNTIME /runtime/designer .*PostToolUse\b.*Skill' "$root/provider.log"
grep -q 'RUNTIME /runtime/advisor .*PreToolUse.*cccc_message_send' "$root/provider.log"
grep -q 'RUNTIME /runtime/designer .*PostToolUse.*Edit' "$root/provider.log"
grep -Fxq '<p>ready</p>' "$root/bridge/draft/resume.html"
grep -Fxq 'p{color:navy}' "$root/bridge/draft/resume.css"
grep -q "TOOLS deepseek-flash .*high.*64000" "$root/provider.log"
test ! -e "$root/bridge/draft/resume.html.revision"
test ! -e "$root/bridge/draft/resume.css.revision"
control messages | jq -e 'any(.[];.by=="advisor" and .data.to==["designer"])'
grep -q 'MCP /mcp/advisor tools/call' "$root/provider.log"
grep -q 'MCP /mcp/designer tools/call' "$root/provider.log"
if grep -Eq 'UNEXPECTED TOOL|MISSING TOOL|MCP /mcp/(editor|reviewer)' "$root/provider.log"; then exit 1; fi
control members | jq -e 'all(.[];.enabled and (.id=="advisor" or .id=="designer" or (.running|not)))'
docker stats --no-stream "$name"
jq -e 'any(.messages[];.by=="advisor" and .data.to==["designer"])' "$root/bridge/history.json"
control stop -X POST
docker restart --timeout 25 "$name"
ready
docker exec "$name" grep -Fxq '<p>ready</p>' /work/draft/resume.html
check_calls
control messages | jq -e 'any(.[];.by=="advisor" and .data.to==["designer"])'
control members | jq -e 'length==4 and all(.[];.enabled and (.running|not))'
