#!/usr/bin/env bash
set -euo pipefail

image=${1:?Pass the application image reference}
team_image=${2:?Pass the verified sandbox image}
release_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
root_dir=$(cd -- "$release_dir/../.." && pwd)
current="$root_dir/current"
if [[ ! -s "$root_dir/.env" ]]; then
  echo "Missing server configuration: $root_dir/.env" >&2
  exit 1
fi

compose() {
  local dir=$1 image_ref=$2
  shift 2
  APP_IMAGE="$image_ref" docker compose --project-directory "$root_dir" \
    --env-file "$root_dir/.env" -f "$dir/compose.yaml" -f "$dir/compose.deploy.yaml" "$@"
}

start_app() {
  local dir=$1 image_ref=$2 endpoint
  if [[ -f "$dir/otel.yaml" ]]; then
    export COLLECTOR_CONFIG="$dir/otel.yaml" COLLECTOR_SLS_CONFIG="$dir/otel-sls.yaml"
    local headers
    headers=$(compose "$dir" "$image_ref" config --format json | python3 -c '
import json,sys,urllib.parse
env=json.load(sys.stdin)["services"]["app"]["environment"]
if env.get("OTEL_EXPORTER_OTLP_ENDPOINT") or env.get("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT"):
    pairs=(s.split("=",1) for s in env.get("OTEL_EXPORTER_OTLP_HEADERS","").split(",") if s.strip())
    print(json.dumps({k.strip():urllib.parse.unquote(v.strip()) for k,v in pairs}))
') || return
    if [[ -n "$headers" ]]; then
      COLLECTOR_HEADERS="$headers" compose "$dir" "$image_ref" up -d --no-deps collector || return
    else
      compose "$dir" "$image_ref" --profile observability rm -sf collector || return
    fi
  fi
  compose "$dir" "$image_ref" up -d --no-deps --no-build --pull never app || return
  endpoint=$(compose "$dir" "$image_ref" port app 8080) || return
  curl --fail --silent --show-error --retry 8 --retry-all-errors --retry-delay 2 \
    --max-time 3 --output /dev/null "http://127.0.0.1:${endpoint##*:}/" || return
  compose "$dir" "$image_ref" exec -T app sh -ec 'test -w /app/data && test -S /bridge/launch.sock && test -w /bridge/launch.sock'
}

show_diagnostics() {
  compose "$release_dir" "$image" ps -a || true
  compose "$release_dir" "$image" logs --no-color --timestamps --tail=100 app postgres rabbitmq || true
}

if ! compose "$release_dir" "$image" up -d --wait --wait-timeout 100 --no-recreate postgres rabbitmq; then
  show_diagnostics
  exit 1
fi
printf '%s\n' "$image" > "$release_dir/image"
sql() {
  compose "$release_dir" "$image" exec -T postgres psql -X -v ON_ERROR_STOP=1 -U resume -d resume "$@"
}
docker image inspect "$team_image" >/dev/null
printf '%s\n' "$team_image" > "$release_dir/team-image"
legacy=$(sql -Atc "SELECT to_regclass('public.workflow_runs') IS NOT NULL")
if [[ "$legacy" == t ]]; then
  compose "$release_dir" "$image" stop app
  if ! sql < "$release_dir/teams.sql"; then
    compose "$release_dir" "$image" start app
    exit 1
  fi
fi
docker ps -q --filter label=app=jianping-team | xargs -r docker stop
sudo -n bash "$release_dir/install-team.sh"
docker tag "$team_image" resume-team:live
if start_app "$release_dir" "$image" && ln -sfn "$release_dir" "$current"; then
  echo "Health check passed for $image"
  exit 0
fi

echo "Deploy failed for $image" >&2
show_diagnostics
if [[ -f "$current/image" ]]; then
  if [[ -f "$current/team-image" ]]; then
    docker tag "$(cat "$current/team-image")" resume-team:live
  fi
  sudo -n bash "$current/install-team.sh"
  previous=$(cat "$current/image")
  if start_app "$current" "$previous"; then
    echo "Rollback succeeded: $previous"
  else
    echo "Rollback failed: $previous" >&2
  fi
else
  echo "No previous deployment is available for rollback." >&2
fi
exit 1
