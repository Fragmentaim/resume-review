umask 077
ssh_dir=$(mktemp -d)
trap 'rm -rf "$ssh_dir"' EXIT
printf '%s\n' "${SSH_KEY:?Missing deployment key}" > "$ssh_dir/key"
printf '%s\n' "${SSH_KNOWN_HOSTS:?Missing host key}" > "$ssh_dir/known_hosts"
ssh_options=(-i "$ssh_dir/key" -o BatchMode=yes -o IdentitiesOnly=yes
  -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$ssh_dir/known_hosts" -o ConnectTimeout=15)
target="${DEPLOY_USER:?Missing deployment user}@${DEPLOY_HOST:?Missing deployment host}"
