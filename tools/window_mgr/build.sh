#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DEX="${SCRIPT_DIR}/window_mgr.dex"

docker run --rm \
  -v "${SCRIPT_DIR}:/work" \
  -w /work \
  ghcr.io/cirruslabs/android-sdk:36 \
  bash -lc '
    set -euo pipefail
    BUILD_DIR="$(mktemp -d)"
    trap "rm -rf \"${BUILD_DIR}\"" EXIT
    javac --release 11 -encoding UTF-8 -d "${BUILD_DIR}" /work/WindowMgrServer.java
    D8="$(find "${ANDROID_HOME}/build-tools" -maxdepth 2 -name d8 | sort -V | tail -n 1)"
    "${D8}" --output "${BUILD_DIR}" "${BUILD_DIR}"/*.class
    cp "${BUILD_DIR}/classes.dex" /work/window_mgr.dex
  '

ls -lh "${OUT_DEX}"