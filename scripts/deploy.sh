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

configure_infra() {
  local dir=$1 image_ref=$2 password_file="$root_dir/.pg-monitor-password"
  export COLLECTOR_INFRA_CONFIG="$dir/otel-infra.yaml"
  if [[ -s "$password_file" ]]; then
    PG_MONITOR_PASSWORD=$(<"$password_file")
    return
  fi
  PG_MONITOR_PASSWORD=$(openssl rand -hex 24) || return
  compose "$dir" "$image_ref" exec -T -e PG_MONITOR_PASSWORD postgres psql -X -v ON_ERROR_STOP=1 -U resume -d resume <<'SQL' || return
\getenv password PG_MONITOR_PASSWORD
SELECT 'CREATE ROLE resume_monitor LOGIN' WHERE NOT EXISTS
  (SELECT 1 FROM pg_roles WHERE rolname='resume_monitor') \gexec
ALTER ROLE resume_monitor PASSWORD :'password';
SQL
  (umask 077; printf '%s\n' "$PG_MONITOR_PASSWORD" > "$password_file")
}

start_app() {
  local dir=$1 image_ref=$2 endpoint
  if [[ -f "$dir/otel.yaml" ]]; then
    export COLLECTOR_CONFIG="$dir/otel.yaml" COLLECTOR_SLS_CONFIG="$dir/otel-sls.yaml"
    local config
    local -x TRACE_EXPORTER METRIC_EXPORTER COLLECTOR_HEADERS PG_MONITOR_PASSWORD
    config=$(compose "$dir" "$image_ref" config --format json | python3 -c '
import json,sys,urllib.parse
env=json.load(sys.stdin)["services"]["app"]["environment"]
def exporter(signal):
    return "otlphttp" if env.get("OTEL_EXPORTER_OTLP_ENDPOINT") or env.get("OTEL_EXPORTER_OTLP_"+signal+"_ENDPOINT") else "nop"
pairs=(s.split("=",1) for s in env.get("OTEL_EXPORTER_OTLP_HEADERS","").split(",") if s.strip())
print(exporter("TRACES"), exporter("METRICS"), json.dumps({k.strip():urllib.parse.unquote(v.strip()) for k,v in pairs}))
') || return
    read -r TRACE_EXPORTER METRIC_EXPORTER COLLECTOR_HEADERS <<< "$config"
    if [[ $METRIC_EXPORTER == otlphttp && -f "$dir/otel-infra.yaml" ]]; then
      configure_infra "$dir" "$image_ref" || return
    fi
    if [[ $TRACE_EXPORTER == otlphttp || $METRIC_EXPORTER == otlphttp ]]; then
      compose "$dir" "$image_ref" up -d --no-deps collector || return
    else
      compose "$dir" "$image_ref" --profile observability rm -sf collector || return
    fi
  fi
  compose "$dir" "$image_ref" up -d --no-deps --no-build --pull never app || return
  endpoint=$(compose "$dir" "$image_ref" port app 8080) || return
  curl --fail --silent --show-error --retry 45 --retry-all-errors --retry-delay 2 \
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
previous_dir=
if [[ -L "$current" ]]; then previous_dir=$(readlink -f "$current"); fi
if start_app "$release_dir" "$image" && ln -sfn "$release_dir" "$current"; then
  echo "Health check passed for $image"
  if [[ -d "$previous_dir" && "$previous_dir" != "$release_dir" ]]; then
    python3 "$release_dir/cleanup_images.py" "$release_dir" "$previous_dir" ||
      echo "::warning::Deployment healthy, but old image cleanup failed" >&2
  fi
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
