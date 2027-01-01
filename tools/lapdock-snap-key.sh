#!/usr/bin/env bash
set -euo pipefail

ACTION="${1:-}"
case "${ACTION}" in
  LEFT|RIGHT|UP|DOWN) ;;
  *) exit 0 ;;
esac

ADB_BIN="/usr/local/opt/scrcpy/adb"
if [[ ! -x "${ADB_BIN}" ]]; then
  ADB_BIN="adb"
fi

"${ADB_BIN}" shell am broadcast \
  -a dev.ethereal.lapdock.ACTION_SNAP_FOCUSED_TASK \
  -p dev.ethereal.lapdock \
  --es action "${ACTION}" >/dev/null 2>&1 || true