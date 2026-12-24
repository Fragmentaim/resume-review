#!/usr/bin/env bash
set -euo pipefail
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
cp "$1" "$dir/cccc"
bash sandbox/prepare-roles.sh "$dir"
mvn -B -ntp -f sandbox/pom.xml clean package
cp sandbox/target/sandbox.jar "$dir/"
cp sandbox/launcher.sh "$dir/sandbox"
curl -fsSL --retry 2 'https://registry.npmjs.org/@anthropic-ai/claude-code-linux-x64/-/claude-code-linux-x64-2.1.308.tgz' -o "$dir/claude.tgz"
echo "f329748feb169a1bcddb578f0195af810a1a5287ebf629728464821490b04333  $dir/claude.tgz" | sha256sum -c
tar xzf "$dir/claude.tgz" -C "$dir" --strip-components=1 package/claude
rm "$dir/claude.tgz"
docker build -t resume-team:local -f sandbox/Dockerfile "$dir"
