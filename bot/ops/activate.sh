#!/usr/bin/env bash
set -euo pipefail

mode=${1:?missing mode}
release_id=${2:?missing release ID}
if [[ $mode != deploy && $mode != register-commands ]]; then
  echo 'Invalid deployment mode.' >&2
  exit 1
fi
if [[ ! $release_id =~ ^([a-f0-9]{40}|[a-f0-9]{64})-[0-9]+-[0-9]+$ ]]; then
  echo 'Invalid release ID: expected a Git object ID, run ID, and run attempt.' >&2
  exit 1
fi

as_root() {
  if [[ $(id -u) -eq 0 ]]; then
    "$@"
  else
    printf '%s\n' "${VPS_SUDO_PASSWORD-}" | sudo -S -p '' -- "$@"
  fi
}

root=/opt/kakeibot
release="$root/releases/$release_id"
service=kakeibot.service
cd "$release"
sha256sum --check SHA256SUMS
test "$(cat REVISION)" = "${release_id%%-*}"
chmod 0755 "$release"
chmod 0644 kakeibot.jar
if ! as_root test -s /etc/kakeibot.env; then
  echo 'VPS configuration missing: /etc/kakeibot.env must exist and be nonempty.' >&2
  exit 1
fi
if [[ ! -x /usr/bin/java ]]; then
  echo 'VPS Java missing: /usr/bin/java must provide Java 21 or newer.' >&2
  exit 1
fi

if [[ $mode == register-commands ]]; then
  as_root systemd-run --quiet --wait --collect --pipe \
    --unit="kakeibot-register-$release_id" \
    --property=User=kakeibot \
    --property=Group=kakeibot \
    --property=EnvironmentFile=/etc/kakeibot.env \
    /usr/bin/java -jar "$release/kakeibot.jar" --register-commands
  exit
fi

if ! command -v fc-list >/dev/null || [[ -z $(fc-list ':lang=ja' family) ]]; then
  echo 'Installing Japanese fonts for report images.'
  as_root apt-get update
  as_root env DEBIAN_FRONTEND=noninteractive apt-get install -y fontconfig fonts-noto-cjk
fi
if [[ -z $(fc-list ':lang=ja' family) ]]; then
  echo 'Japanese fonts are unavailable for report images.' >&2
  exit 1
fi
echo 'Japanese fonts for report images verified.'

as_root install -o root -g root -m 0644 kakeibot.service /etc/systemd/system/kakeibot.service
as_root systemctl daemon-reload

switch_release() {
  as_root ln -sfnT "$1" "$root/current.next" &&
    as_root mv -Tf "$root/current.next" "$root/current"
}

previous=$(readlink -f "$root/current" || true)
rollback() {
  if [[ $previous == "$root/releases/"* && -f "$previous/kakeibot.jar" ]]; then
    switch_release "$previous" && as_root systemctl restart "$service"
  else
    as_root systemctl stop "$service" && as_root rm -f "$root/current"
  fi
}

wait_for_ready() {
  local invocation current
  invocation=$(systemctl show --property=InvocationID --value "$service") || return 1
  [[ $invocation =~ ^[a-f0-9]{32}$ ]] || return 1
  for _ in {1..45}; do
    current=$(systemctl show --property=InvocationID --value "$service") || return 1
    [[ $current == "$invocation" ]] && systemctl is-active --quiet "$service" || return 1
    if as_root journalctl --quiet --no-pager --output=cat "_SYSTEMD_INVOCATION_ID=$invocation" \
      | grep -Fx 'BOT_READY kakeibot' >/dev/null; then
      return 0
    fi
    sleep 2
  done
  return 1
}

show_report_status() {
  local invocation status
  invocation=$(systemctl show --property=InvocationID --value "$service") || return
  [[ $invocation =~ ^[a-f0-9]{32}$ ]] || return
  for _ in {1..15}; do
    status=$(as_root journalctl --quiet --no-pager --output=cat "_SYSTEMD_INVOCATION_ID=$invocation" |
      grep -Fx -e 'Linked spreadsheet reports verified.' -e 'No linked spreadsheet is configured.' \
        -e 'Linked spreadsheet report preparation failed.' | tail -n 1) || true
    if [[ -n $status ]]; then
      printf '%s\n' "$status"
      return
    fi
    sleep 2
  done
  echo 'Spreadsheet report status is still unconfirmed.'
}

switch_release "$release"
if as_root systemctl restart "$service" && wait_for_ready && as_root systemctl enable "$service"; then
  echo 'KakeiBot reached Discord READY and verified global /kakei.'
  show_report_status || true
else
  echo 'KakeiBot readiness was not confirmed; reverting the release.' >&2
  rollback || echo 'KakeiBot rollback failed.' >&2
  exit 1
fi
