#!/usr/bin/env bash
set -euo pipefail
container=${1:-resume-review-app-1}
seconds=${2:-60}
[[ $seconds =~ ^[1-9][0-9]*$ ]] || { echo '采样秒数应为正整数' >&2; exit 1; }
umask 077
file="resume-$(date -u +%Y%m%dT%H%M%SZ)-$$.jfr"
read -r pid uid gid < <(docker exec "$container" sh -ec '
  for f in /proc/[0-9]*/comm; do
    if [ "$(cat "$f")" = java ]; then
      echo "$(basename "$(dirname "$f")")" "$(id -u)" "$(id -g)"
      exit
    fi
  done')
docker run --rm --network none --pid="container:$container" eclipse-temurin:17-jdk@sha256:1d0ac6d98a063ae0e3971141faa815077dbf7a76aff7759fd1123d7256307ca9 sh -ec '
  mv /tmp /tmp-local
  ln -s "/proc/$1/root/tmp" /tmp
  exec setpriv --reuid="$2" --regid="$3" --clear-groups jcmd "$1" JFR.start \
    jdk.InitialEnvironmentVariable#enabled=false jdk.InitialSystemProperty#enabled=false \
    jdk.SystemProcess#enabled=false jdk.JVMInformation#enabled=false \
    settings=profile duration="${4}s" filename="/tmp/$5" maxsize=128m' sh "$pid" "$uid" "$gid" "$seconds" "$file"
sleep "$((seconds+2))"
docker exec "$container" /opt/java/openjdk/bin/jfr summary "/tmp/$file" | grep -E 'ExecutionSample|ObjectAllocationSample|NativeMethodSample'
docker exec "$container" cat "/tmp/$file" > "$file"
docker exec "$container" rm "/tmp/$file"
echo "$PWD/$file"
