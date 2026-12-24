#!/usr/bin/env bash
set -euo pipefail
dir=$1
case $(uname -m) in
  aarch64|arm64) arch=arm64; hash=c479ba3047cee416cae30689239d6ea4ed38d5eada3a7bf71da2d76b44d7c25b ;;
  x86_64) arch=x86_64; hash=19e4091189cbd644d55b9371a9b5f6b55a627b974d7ca3c59d1176e979e7a50d ;;
  *) exit 1 ;;
esac
curl -fsSL --retry 2 "https://github.com/microsoft/apm/releases/download/v1.0.0/apm-linux-$arch.tar.gz" -o "$dir/apm.tgz"
echo "$hash  $dir/apm.tgz" | sha256sum -c
mkdir "$dir/apm"
tar xzf "$dir/apm.tgz" -C "$dir/apm" --strip-components=1
mkdir "$dir/source"
cp -R sandbox/roles sandbox/skills "$dir/source/"
for role in "$dir"/source/roles/*; do
  (cd "$role" && "$dir/apm/apm" install --target claude --frozen)
  dest="$dir/roles/${role##*/}"
  mkdir -p "$dest/.claude"
  cat "$role/CLAUDE.md" sandbox/team.md > "$dest/CLAUDE.md"
  cp "$role/.mcp.json" "$dest/"
  cp -RL "$role/.claude/skills" "$dest/.claude/"
done
rm -rf "$dir/apm" "$dir/apm.tgz" "$dir/source"
