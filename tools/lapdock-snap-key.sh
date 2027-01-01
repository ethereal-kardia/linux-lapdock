#!/usr/bin/env bash
set -euo pipefail

ACTION="${1:-}"
ADB_BIN="/usr/local/opt/scrcpy/adb"
if [[ ! -x "${ADB_BIN}" ]]; then
  ADB_BIN="adb"
fi

case "${ACTION}" in
  LEFT|RIGHT|UP|DOWN)
    "${ADB_BIN}" shell am broadcast \
      -a dev.ethereal.lapdock.ACTION_SNAP_FOCUSED_TASK \
      -p dev.ethereal.lapdock \
      --es action "${ACTION}" >/dev/null 2>&1 || true
    ;;
  RECENTS)
    "${ADB_BIN}" shell am broadcast \
      -a dev.ethereal.lapdock.ACTION_TOGGLE_RECENTS \
      -p dev.ethereal.lapdock >/dev/null 2>&1 || true
    ;;
  START_MENU)
    "${ADB_BIN}" shell am broadcast \
      -a dev.ethereal.lapdock.ACTION_TOGGLE_START_MENU \
      -p dev.ethereal.lapdock >/dev/null 2>&1 || true
    ;;
  CYCLE_NEXT)
    "${ADB_BIN}" shell am broadcast \
      -a dev.ethereal.lapdock.ACTION_CYCLE_TASK \
      -p dev.ethereal.lapdock \
      --ez reverse false >/dev/null 2>&1 || true
    ;;
  CYCLE_PREV)
    "${ADB_BIN}" shell am broadcast \
      -a dev.ethereal.lapdock.ACTION_CYCLE_TASK \
      -p dev.ethereal.lapdock \
      --ez reverse true >/dev/null 2>&1 || true
    ;;
  *)
    exit 0
    ;;
esac