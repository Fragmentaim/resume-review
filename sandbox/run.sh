#!/usr/bin/env bash
set -euo pipefail
id=${TEAM_VERSION_ID:?Specify the version bound to this application}
bridge=${TEAM_BRIDGE_DIR:?Set the host bridge directory}/$id
state=${TEAM_STATE_DIR:?Set the host directory for team sessions}/$id
[[ $id =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ && -S $bridge/team.sock ]] || {
  echo 'Start the version-bound Go gateway before the sandbox.' >&2
  exit 1
}
if [[ $(id -u) == 0 || ! -O $bridge ]]; then
  echo 'Run as the same non-root user that owns the gateway directory.' >&2
  exit 1
fi
mkdir -m 700 -p "$state"
exec docker run --rm --name "sandbox-$id" --user "$(id -u):$(id -g)" \
  --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
  --pids-limit 640 --memory 2g --cpus 2 --stop-timeout 30 \
  --tmpfs /tmp:rw,noexec,nosuid,nodev,size=96m \
  --mount "type=bind,src=$bridge,dst=/bridge" \
  --mount "type=bind,src=$state,dst=/state" \
  --env "MODEL_NAME=${MODEL_NAME:-deepseek-flash}" resume-team:local
