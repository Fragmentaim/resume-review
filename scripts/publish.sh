#!/usr/bin/env bash
set -euo pipefail

repo=$1
revision=$2
username=$3
base="$repo@sha256:50535dd417f4070cae602710f7b2b5b6fba76e45116f52b42f65c61bc7d54fac"
auth_dir=$(mktemp -d)
trap 'rm -rf "$auth_dir"; rm -f payload.tgz' EXIT
export DOCKER_CONFIG="$auth_dir"
docker login "${repo%%/*}" --username "$username" --password-stdin
docker pull "$base"
docker build --build-arg "RUNTIME_IMAGE=$base" --label "org.opencontainers.image.revision=$revision" \
  -t "$repo:$revision" - < payload.tgz
docker push "$repo:$revision"
docker image inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' "$repo:$revision" |
  awk -v repo="$repo" 'index($0, repo "@sha256:")==1 {print;found=1} END{exit !found}' > image-ref
docker pull "$(head -1 image-ref)"
