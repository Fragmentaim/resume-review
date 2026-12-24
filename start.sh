#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -z ${DOCKER_HOST:-}${DOCKER_CONTEXT:-} ]] && ! docker info >/dev/null 2>&1 && docker --context colima info >/dev/null 2>&1; then
  export DOCKER_CONTEXT=colima
fi
compose=(docker compose -p jianping-local --env-file deploy/.env -f deploy/compose.yaml -f deploy/compose.local.yaml)
if [[ ! -f deploy/.env ]]; then
  echo '请先按 README 配置 deploy/.env' >&2
  exit 1
fi
if [[ ${1:-} == down ]]; then exec "${compose[@]}" down; fi
if ! docker image inspect jp-local-team >/dev/null 2>&1 || [[ ${1:-} == --build ]]; then
  docker build -f deploy/local/team.Dockerfile -t jp-local-team sandbox
fi
if ! docker image inspect jp-local-app jp-local-web jp-local-launcher >/dev/null 2>&1; then set -- --build; fi
"${compose[@]}" up -d --wait "$@"
echo "http://127.0.0.1:$( "${compose[@]}" port web 80 | cut -d: -f2 )"
