#!/usr/bin/env bash
set -euo pipefail
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
cp "$1" "$dir/cccc"
curl -fsSL --retry 2 https://github.com/microsoft/apm/releases/download/v1.0.0/apm-linux-x86_64.tar.gz -o "$dir/apm.tgz"
echo "19e4091189cbd644d55b9371a9b5f6b55a627b974d7ca3c59d1176e979e7a50d  $dir/apm.tgz" | sha256sum -c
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

mvn -B -ntp -DskipTests clean package
mkdir -p "$dir/classes/cn/byfragments/resume"
cp -R target/classes/cn/byfragments/resume/sandbox "$dir/classes/cn/byfragments/resume/"
mkdir "$dir/dependency"
cp target/dependency/{jackson-annotations,jackson-core,jackson-databind,jetty-http,jetty-io,jetty-server,jetty-unixdomain-server,jetty-util,slf4j-api,logback-core,logback-classic,tomcat-embed-core}-*.jar "$dir/dependency/"
cat > "$dir/sandbox" <<'EOF'
#!/bin/sh
exec java -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -Dfile.encoding=UTF-8 -cp '/opt/team/classes:/opt/team/dependency/*' cn.byfragments.resume.sandbox.Sandbox "$@"
EOF
curl -fsSL --retry 2 'https://registry.npmjs.org/@anthropic-ai/claude-code-linux-x64/-/claude-code-linux-x64-2.1.308.tgz' -o "$dir/claude.tgz"
echo "f329748feb169a1bcddb578f0195af810a1a5287ebf629728464821490b04333  $dir/claude.tgz" | sha256sum -c
tar xzf "$dir/claude.tgz" -C "$dir" --strip-components=1 package/claude
rm "$dir/claude.tgz"
docker build -t resume-team:local -f sandbox/Dockerfile "$dir"
