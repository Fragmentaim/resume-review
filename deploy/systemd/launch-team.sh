#!/usr/bin/env bash
set -euo pipefail
read -r action id token
filter=app=jianping-team
if [[ -n ${PROJECT:-} ]]; then filter="jianping.project=$PROJECT"; fi
if [[ $action == list ]]; then
  names=$(docker ps --filter "label=$filter" --format '{{.Names}}' | sed "s/^${PROJECT:-resume-team}-/resume-team-/" | paste -sd ' ' -)
  echo "ready${names:+ $names}"
  exit 0
fi
[[ $id =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] || exit 2
root=/var/lib/jianping
bridge=$root/bridge/$id
state=$root/teams/$id
name=resume-team-$id
if [[ -n ${PROJECT:-} ]]; then name=$PROJECT-$id; fi
exec 9>"$root/$id.lock"
if [[ -n ${PROJECT:-} ]]; then timeout 35 flock 9; else flock -w 35 9; fi
if [[ $action == purge ]]; then
  existing=$(docker ps -aq --filter "name=^/${name}$")
  if [[ -n $existing ]]; then docker rm -f "$existing" >/dev/null; fi
  rm -rf -- "$bridge" "$state"
  echo ready
  exit 0
fi
[[ $action == start && $token =~ ^[0-9a-f-]{36}$ ]] || exit 2
[[ -d $bridge && ! -L $bridge ]] || exit 3
export TEAM_TOKEN=$token
if docker inspect -f '{{.State.Running}}' "$name" 2>/dev/null | grep -qx true; then
  if docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$name" | grep -Fx "TEAM_TOKEN=$TEAM_TOKEN" >/dev/null; then
    running=true
  else
    docker stop "$name" >/dev/null
  fi
fi
if [[ ${running:-false} != true ]]; then
  [[ -d $bridge/draft && ! -L $bridge/draft && -d $bridge/original && ! -L $bridge/original ]] || exit 3
  install -d -m 700 -o 997 -g 997 "$state"
  telemetry=()
  if docker inspect -f '{{.State.Running}}' jianping-collector 2>/dev/null | grep -qx true; then
    telemetry=(--env "TEAM_VERSION=$id")
  fi
  if [[ -n ${PROJECT:-} ]]; then
    runtime=(--network "${PROJECT}_teams" --network-alias "resume-team-$id" --label "$filter"
      --mount "type=volume,volume-nocopy,src=${PROJECT}_bridge,volume-subpath=$id,dst=/bridge"
      --mount "type=volume,volume-nocopy,src=${PROJECT}_bridge,volume-subpath=$id/draft,dst=/work/draft"
      --mount "type=volume,volume-nocopy,src=${PROJECT}_bridge,volume-subpath=$id/original,dst=/work/original,readonly"
      --mount "type=volume,volume-nocopy,src=${PROJECT}_states,volume-subpath=$id,dst=/state")
  else
    runtime=(--network jianping-teams --cgroup-parent=jianping.slice
      --mount "type=bind,src=$bridge,dst=/bridge"
      --mount "type=bind,src=$bridge/draft,dst=/work/draft"
      --mount "type=bind,src=$bridge/original,dst=/work/original,readonly"
      --mount "type=bind,src=$state,dst=/state")
  fi
  docker run -d --rm --init --name "$name" --user 997:997 \
    "${runtime[@]}" --env TEAM_TOKEN "${telemetry[@]}" --read-only --cap-drop ALL --security-opt no-new-privileges \
    --label app=jianping-team --pids-limit 640 \
    --memory 2400m --memory-swap 4g --cpus 1.5 --stop-timeout 25 \
    --tmpfs /work/tmp:rw,noexec,nosuid,nodev,mode=1777 --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m \
    --pull never "${TEAM_IMAGE:-resume-team:live}" >/dev/null
fi
for i in {1..100}; do
  if docker exec "$name" sh -c 'curl -qfs --noproxy "*" --max-time 1 -H "Authorization: Bearer $TEAM_TOKEN" http://127.0.0.1:9742/members' >/dev/null; then
    echo ready
    exit 0
  fi
  sleep 0.2
done
exit 4
