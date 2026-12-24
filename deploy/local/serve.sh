#!/bin/bash
set -euo pipefail
cd /var/lib/jianping
docker image inspect "$TEAM_IMAGE" >/dev/null
chown 997:997 bridge
chmod 700 bridge
rm -f bridge/launch.sock
socat UNIX-LISTEN:bridge/launch.sock,mode=600,user=997,group=997,fork EXEC:/usr/local/bin/jianping-launch &
listener=$!
shutdown() {
  kill "$listener"
  docker ps -q --filter "label=jianping.project=$PROJECT" | xargs -r docker stop >/dev/null
  exit 0
}
trap shutdown TERM INT
wait "$listener"
