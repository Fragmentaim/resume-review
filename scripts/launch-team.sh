#!/usr/bin/env bash
set -euo pipefail
IFS=" " read -r action id
if [[ $action != purge ]]; then id=$action; fi
[[ $id =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] || exit 2
root=/var/lib/jianping
bridge=$root/bridge/$id
state=$root/teams/$id
name=resume-team-$id
exec 9>"$root/$id.lock"
flock -w 35 9
if [[ $action == purge ]]; then
  existing=$(docker ps -aq --filter "name=^/${name}$")
  if [[ -n $existing ]]; then docker rm -f "$existing" >/dev/null; fi
  rm -rf -- "$bridge" "$state"
  echo ready
  exit 0
fi
[[ -S $bridge/team.sock && ! -L $bridge ]] || exit 3
if [[ $(docker inspect --format '{{.State.Running}}' "$name" 2>/dev/null || true) != true ]]; then
  [[ -d $bridge/draft && ! -L $bridge/draft && -d $bridge/original && ! -L $bridge/original ]] || exit 3
  install -d -m 700 -o 997 -g 997 "$state"
  docker run -d --rm --init --name "$name" --user 997:997 \
    --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
    --label app=jianping-team --cgroup-parent=jianping.slice --pids-limit 640 \
    --memory 2400m --memory-swap 4g --cpus 1.5 --stop-timeout 25 \
    --tmpfs /work/tmp:rw,noexec,nosuid,nodev,mode=1777 --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m \
    --mount "type=bind,src=$bridge,dst=/bridge" \
    --mount "type=bind,src=$bridge/draft,dst=/work/draft" \
    --mount "type=bind,src=$bridge/original,dst=/work/original,readonly" \
    --mount "type=bind,src=$state,dst=/state" \
    --pull never resume-team:live >/dev/null
fi
for i in {1..100}; do
  if curl -fs --max-time 1 --unix-socket "$bridge/control.sock" http://localhost/members >/dev/null; then
    echo ready
    exit 0
  fi
  sleep 0.2
done
exit 4
