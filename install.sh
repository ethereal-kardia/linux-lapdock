#!/usr/bin/env bash
set -euo pipefail

# Linux Lapdock installer:
#   - Bluetooth HID server (system service, requires BlueZ input plugin)
#   - USB video watcher (per-user service)

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
INSTALL_DIR="/opt/linux-lapdock"
CONF_DEST="/etc/lapdock.conf"
DRY_RUN=0
UNINSTALL=0

HID_UNIT="/etc/systemd/system/linux-lapdock-hid.service"
VIDEO_UNIT="/etc/systemd/user/linux-lapdock-video.service"
DROPIN="/etc/systemd/system/bluetooth.service.d/lapdock.conf"
DROPIN_DIR="/etc/systemd/system/bluetooth.service.d"

usage() {
  cat <<'EOF'
Linux Lapdock installer

Usage: ./install.sh [options]

Options:
  -h, --help    Show this help message and exit
  --dry-run     Print the planned actions and generated unit contents
                without making any changes (runnable as non-root)
  --uninstall   Remove installed systemd units, BlueZ drop-in and
                /opt/linux-lapdock (can be combined with --dry-run)
EOF
}

run_cmd() {
  if [[ $DRY_RUN -eq 1 ]]; then
    echo "[DRY-RUN] $*"
  else
    "$@"
  fi
}

write_unit() {
  local dest="$1"
  local content="$2"
  if [[ $DRY_RUN -eq 1 ]]; then
    echo "[DRY-RUN] write $dest"
    printf '%s\n' "$content"
  else
    mkdir -p "$(dirname "$dest")"
    printf '%s\n' "$content" > "$dest"
  fi
}

detect_bluetoothd() {
  if [[ -e /usr/libexec/bluetooth/bluetoothd ]]; then
    echo /usr/libexec/bluetooth/bluetoothd
  elif [[ -e /usr/lib/bluetooth/bluetoothd ]]; then
    echo /usr/lib/bluetooth/bluetoothd
  else
    echo /usr/libexec/bluetooth/bluetoothd
  fi
}

dropin_content() {
  local bluetoothd
  bluetoothd="$(detect_bluetoothd)"
  cat <<EOF
[Service]
ExecStart=
ExecStart=$bluetoothd -P input
EOF
}

hid_unit_content() {
  cat <<'EOF'
[Unit]
Description=Linux Lapdock Bluetooth HID Server
After=bluetooth.service
Requires=bluetooth.service

[Service]
Type=simple
Environment="BT_DEVICE_NAME=Linux Lapdock"
Environment="BT_ADAPTER=hci0"
Environment="ESCAPE_KEYS=97,1"
Environment="MOUSE_SCALE=1.0"
EnvironmentFile=-/etc/lapdock.conf
ExecStart=/usr/bin/python3 /opt/linux-lapdock/bt_hid_server.py --name "${BT_DEVICE_NAME}" --adapter "${BT_ADAPTER}" --escape-keys "${ESCAPE_KEYS}" --mouse-scale "${MOUSE_SCALE}"
Restart=on-failure
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF
}

video_unit_content() {
  cat <<'EOF'
[Unit]
Description=Linux Lapdock USB Video Watcher
After=graphical-session.target

[Service]
Type=simple
ExecStart=/opt/linux-lapdock/usb_video_watcher.sh --config /etc/lapdock.conf
Restart=always
RestartSec=3

[Install]
WantedBy=graphical-session.target
EOF
}

require_root() {
  if [[ $DRY_RUN -eq 0 && $EUID -ne 0 ]]; then
    echo "Error: root privileges are required." >&2
    echo "Please run with sudo: sudo ./install.sh" >&2
    exit 1
  fi
}

do_install() {
  echo "==> Step 1/7: installing required packages"
  run_cmd apt-get update
  run_cmd apt-get install -y python3 python3-dbus python3-gi python3-evdev bluez network-manager mpv iproute2

  echo "==> Step 2/7: copying application files to $INSTALL_DIR"
  run_cmd install -d "$INSTALL_DIR"
  run_cmd cp "$SCRIPT_DIR/bt_hid_server.py" "$INSTALL_DIR/bt_hid_server.py"
  run_cmd cp "$SCRIPT_DIR/hid_codec.py" "$INSTALL_DIR/hid_codec.py"
  run_cmd cp "$SCRIPT_DIR/usb_video_watcher.sh" "$INSTALL_DIR/usb_video_watcher.sh"
  run_cmd cp "$SCRIPT_DIR/lapdock.conf.example" "$INSTALL_DIR/lapdock.conf.example"
  run_cmd chmod +x "$INSTALL_DIR/bt_hid_server.py" "$INSTALL_DIR/usb_video_watcher.sh"

  echo "==> Step 3/7: configuration file"
  if [[ -f "$CONF_DEST" ]]; then
    echo "    $CONF_DEST already exists; keeping it unchanged."
  else
    run_cmd cp "$SCRIPT_DIR/lapdock.conf.example" "$CONF_DEST"
  fi

  echo "==> Step 4/7: BlueZ drop-in ($DROPIN)"
  write_unit "$DROPIN" "$(dropin_content)"

  echo "==> Step 5/7: system unit ($HID_UNIT)"
  write_unit "$HID_UNIT" "$(hid_unit_content)"

  echo "==> Step 6/7: user unit ($VIDEO_UNIT)"
  write_unit "$VIDEO_UNIT" "$(video_unit_content)"

  echo "==> Step 7/7: reloading systemd and enabling services"
  run_cmd systemctl daemon-reload
  run_cmd systemctl restart bluetooth.service
  run_cmd systemctl enable --now linux-lapdock-hid.service

  if [[ $DRY_RUN -eq 1 ]]; then
    echo "[DRY-RUN] as a normal user: systemctl --user daemon-reload && systemctl --user enable --now linux-lapdock-video.service"
  else
    echo
    echo "Install complete. Finally, as the desktop user run:"
    echo "  systemctl --user daemon-reload && systemctl --user enable --now linux-lapdock-video.service"
  fi
}

do_uninstall() {
  echo "==> Stopping and disabling linux-lapdock-hid.service"
  run_cmd systemctl disable --now linux-lapdock-hid.service

  echo "==> Removing systemd units and BlueZ drop-in"
  run_cmd rm -f "$HID_UNIT"
  run_cmd rm -f "$VIDEO_UNIT"
  run_cmd rm -f "$DROPIN"
  run_cmd rmdir "$DROPIN_DIR" 2>/dev/null || true

  echo "==> Removing $INSTALL_DIR"
  run_cmd rm -rf "$INSTALL_DIR"

  echo "==> Reloading systemd and restarting bluetooth.service"
  run_cmd systemctl daemon-reload
  run_cmd systemctl restart bluetooth.service

  echo "NOTE: $CONF_DEST is kept to protect user configuration;"
  echo "      remove it manually if it is no longer needed."
  echo "Uninstall complete."
}

main() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --dry-run)
        DRY_RUN=1
        ;;
      --uninstall)
        UNINSTALL=1
        ;;
      -h|--help)
        usage
        exit 0
        ;;
      *)
        echo "Error: unknown option: $1" >&2
        usage >&2
        exit 1
        ;;
    esac
    shift
  done

  if [[ $UNINSTALL -eq 1 ]]; then
    require_root
    do_uninstall
  else
    require_root
    do_install
  fi
}

main "$@"