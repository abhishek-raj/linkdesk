#!/usr/bin/env bash
# Runs SshConnectorIntegrationTest against a throwaway sshd on 127.0.0.1.
# Uses its own host key, config and authorized_keys, so ~/.ssh is never read or changed.
set -euo pipefail

cd "$(dirname "$0")/.."
port="${1:-18022}"
work="$(mktemp -d "${TMPDIR:-/tmp}/linkdesk-sshd.XXXXXX")"
sshd_pid=""

cleanup() {
    if [[ -n "$sshd_pid" ]]; then
        pkill -P "$sshd_pid" 2>/dev/null || true # per-connection sshd-session children
        kill "$sshd_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

ssh-keygen -q -t ed25519 -N '' -f "$work/host_key"
install -m 600 /dev/null "$work/authorized_keys"
cat > "$work/sshd_config" <<EOF
Port $port
ListenAddress 127.0.0.1
HostKey $work/host_key
AuthorizedKeysFile $work/authorized_keys
PidFile $work/sshd.pid
PasswordAuthentication no
KbdInteractiveAuthentication no
StrictModes no
EOF

# sshd must be started by absolute path so it can re-exec itself.
# Its output goes to a log so it never holds the caller's stdout or pipes open.
"$(command -v sshd)" -D -e -f "$work/sshd_config" </dev/null >"$work/sshd.log" 2>&1 &
sshd_pid=$!
for _ in $(seq 50); do
    if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then break; fi
    if ! kill -0 "$sshd_pid" 2>/dev/null; then cat "$work/sshd.log" >&2; exit 1; fi
    sleep 0.1
done

./gradlew --no-daemon :app:testDebugUnitTest \
    --tests 'dev.rajab.linkdesk.ssh.SshConnectorIntegrationTest' --rerun \
    "-Plinkdesk.test.sshPort=$port" \
    "-Plinkdesk.test.authorizedKeys=$work/authorized_keys"
