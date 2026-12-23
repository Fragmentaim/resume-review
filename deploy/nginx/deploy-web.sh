#!/usr/bin/env bash
set -euo pipefail
umask 022
cd "$(dirname "$0")"
id=${1:?Missing frontend release ID}
[[ $id =~ ^[0-9]+-[0-9]+$ ]]
root=/var/www/jianping
release="$root/releases/$id"
site=/etc/nginx/sites-available/byfragments.cn
test -s dist/index.html
test -d dist/assets
test -L /etc/nginx/sites-enabled/byfragments.cn
install -d "$root/releases"
mkdir "$release"
cp -R dist/. "$release/"
chmod -R a+rX "$release"

switch_link() {
  ln -s "$1" "$2.next"
  mv -Tf "$2.next" "$2"
}

old=
older=
if [[ -L $root/current ]]; then old=$(readlink "$root/current"); fi
if [[ -L $root/previous ]]; then older=$(readlink "$root/previous"); fi
changed=false
if ! cmp -s byfragments.cn "$site"; then
  cp -p "$site" "$site.backup"
  changed=true
fi

rollback() {
  echo "Frontend verification failed, restoring previous release" >&2
  if [[ -n $old ]]; then switch_link "$old" "$root/current"; else rm -f "$root/current"; fi
  if [[ -n $older ]]; then switch_link "$older" "$root/previous"; else rm -f "$root/previous"; fi
  if $changed; then
    mv -f "$site.backup" "$site"
    nginx -t && nginx -s reload
  fi
  rm -r -- "$release"
}
trap rollback ERR
if $changed; then
  install -m 644 byfragments.cn "$site"
  nginx -t
fi
if [[ -n $old ]]; then switch_link "$old" "$root/previous"; fi
switch_link "$release" "$root/current"
if $changed; then nginx -s reload; fi
curl -fsS --retry 5 --retry-delay 1 --retry-all-errors --max-time 3 http://127.0.0.1:8081/index.html | cmp - "$release/index.html"
trap - ERR
if [[ $older =~ ^/var/www/jianping/releases/[0-9]+-[0-9]+$ && $older != "$old" ]]; then
  rm -r -- "$older"
fi
