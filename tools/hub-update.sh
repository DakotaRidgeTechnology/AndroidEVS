#!/usr/bin/env bash
# Updates the hub from GitHub: git pull in the hub's checkout, then install-hub.sh.
# Run by evs-hub-update.service (as root) when the admin page asks, i.e. when the hub
# creates /var/lib/evs/data/hub-update-requested. Can also be run by hand:
#   sudo /opt/evs-hub/hub-update.sh
# The progress goes to /var/lib/evs/data/hub-update.log, which the admin page shows.
#
# Everything is inside main(), so bash has read the whole script before install-hub.sh
# replaces /opt/evs-hub (where this copy lives).
set -uo pipefail
main() {
  local data=/var/lib/evs/data
  local flag="$data/hub-update-requested" log="$data/hub-update.log" status="$data/hub-update.status"
  rm -f "$flag"
  if [ ! -f /etc/evs/update.env ]; then
    echo "failed $(date +%s)" > "$status"
    echo "No /etc/evs/update.env: run install-hub.sh by hand once" > "$log"
    return 1
  fi
  # REPO: the hub's checkout; OWNER: the user who owns it (and builds the hub).
  # shellcheck disable=SC1091
  . /etc/evs/update.env
  echo "running $(date +%s)" > "$status"
  chmod 644 "$status"
  local rc
  {
    echo "== $(date '+%F %T')  updating from $REPO"
    # After hub-rollback.sh: back on the branch it was on, then the newest.
    local branch; branch="$(sudo -u "$OWNER" -H git -C "$REPO" config --get evs.rollbackBranch || true)"
    if [ -n "$branch" ]; then
      echo "== leaving the rollback, back to $branch"
      sudo -u "$OWNER" -H git -C "$REPO" checkout -q "$branch" && sudo -u "$OWNER" -H git -C "$REPO" config --unset evs.rollbackBranch
    fi
    sudo -u "$OWNER" -H git -C "$REPO" pull --ff-only \
      && SUDO_USER="$OWNER" "$REPO/tools/install-hub.sh"
  } > "$log" 2>&1
  rc=$?
  [ "$rc" = 0 ] && echo "== done" >> "$log" || echo "== failed (exit $rc)" >> "$log"
  if [ "$rc" = 0 ]; then echo "ok $(date +%s)"; else echo "failed $(date +%s)"; fi > "$status"
  chmod 644 "$log" "$status"
  return "$rc"
}
main "$@"
exit
