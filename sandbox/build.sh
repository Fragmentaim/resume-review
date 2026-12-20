#!/usr/bin/env bash
set -euo pipefail
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
cp "$1" "$dir/cccc"
cp -R sandbox/roles "$dir/"
GOOS=linux GOARCH=amd64 CGO_ENABLED=0 go build -ldflags="-s -w" -o "$dir/sandbox" ./cmd/sandbox
curl -fsSL --retry 2 'https://registry.npmjs.org/@anthropic-ai/claude-code-linux-x64/-/claude-code-linux-x64-2.1.308.tgz' -o "$dir/claude.tgz"
echo "f329748feb169a1bcddb578f0195af810a1a5287ebf629728464821490b04333  $dir/claude.tgz" | sha256sum -c
tar xzf "$dir/claude.tgz" -C "$dir" --strip-components=1 package/claude
rm "$dir/claude.tgz"
docker build -t resume-team:local -f sandbox/Dockerfile "$dir"
