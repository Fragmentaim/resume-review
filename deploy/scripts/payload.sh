#!/usr/bin/env bash
set -euo pipefail
dest="$RUNNER_TEMP/payload"
mv "$dest/app/resume-1.0.jar" "$dest/app/resume.jar"
test -d "$dest/app/dependency"
jre=$(awk '/ AS java-runtime$/ {print $2}' backend/Dockerfile)
container=$(docker create "$jre" java -version)
trap 'docker rm "$container" >/dev/null' EXIT
mkdir -p "$dest/opt/java"
docker cp "$container:/opt/java/openjdk" "$dest/opt/java/"
"$dest/opt/java/openjdk/bin/java" -version
cat >"$dest/Dockerfile" <<'DOCKER'
ARG RUNTIME_IMAGE
FROM ${RUNTIME_IMAGE}
COPY opt/java/openjdk /opt/java/openjdk
COPY app/dependency /app/dependency
COPY app/resume.jar app/pyroscope.jar /app/
DOCKER
sed -n '/^USER 997:997$/,$p' backend/Dockerfile >>"$dest/Dockerfile"
grep -q '^ENTRYPOINT' "$dest/Dockerfile"
tar -czf "$RUNNER_TEMP/payload.tgz" -C "$dest" .
