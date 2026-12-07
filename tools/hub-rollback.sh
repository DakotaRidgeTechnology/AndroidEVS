#!/usr/bin/env bash
# Puts the hub's software back to an earlier version (a restore point: see
# docs/RESTORE-POINTS.md), or back to the newest. Settings and data are kept.
#
#   sudo /opt/evs-hub/hub-rollback.sh 81c07cd     the hub as it was at that commit
#   sudo /opt/evs-hub/hub-rollback.sh --latest    back to the newest
#
# "Update the hub" on the admin page also goes back to the newest.
# The TVs' and tablet's apps are separate: see docs/RESTORE-POINTS.md.
set -euo pipefail
[ -f /etc/evs/update.env ] || { echo "No /etc/evs/update.env: run tools/install-hub.sh by hand once" >&2; exit 1; }
# REPO: the hub's checkout; OWNER: the user who owns it.
# shellcheck disable=SC1091
. /etc/evs/update.env
target="${1:-}"
[ -n "$target" ] || { sed -n '2,10p' "$0"; exit 2; }
g() { sudo -u "$OWNER" -H git -C "$REPO" "$@"; }

if [ "$target" = --latest ]; then
  branch="$(g config --get evs.rollbackBranch || true)"
  if [ -n "$branch" ]; then
    g checkout -q "$branch"
    g config --unset evs.rollbackBranch
  fi
  g pull --ff-only
else
  g fetch -q origin || echo "(couldn't reach GitHub: using what this hub already has)"
  g cat-file -e "$target^{commit}" 2>/dev/null || { echo "No such version: $target" >&2; exit 1; }
  # Remember the branch, so --latest (and the admin page's Update) can go back to it.
  cur="$(g rev-parse --abbrev-ref HEAD)"
  [ "$cur" != HEAD ] && g config evs.rollbackBranch "$cur"
  g checkout -q --detach "$target"
fi
echo "== installing $(g describe --always --tags)"
SUDO_USER="$OWNER" "$REPO/tools/install-hub.sh"
