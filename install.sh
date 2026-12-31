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
HEADLESS=0
SCRCPY_MODE=0
AOA_MODE=0

HID_UNIT="/etc/systemd/system/linux-lapdock-hid.service"
VIDEO_USER_UNIT="/etc/systemd/user/linux-lapdock-video.service"
VIDEO_SYS_UNIT="/etc/systemd/system/linux-lapdock-video.service"
STANDBY_UNIT="/etc/systemd/system/linux-lapdock-standby.service"
AOA_UNIT="/etc/systemd/system/linux-lapdock-aoa.service"
SCRCPY_UNIT="/etc/systemd/system/linux-lapdock-scrcpy.service"
LABWC_CONF_DIR="/etc/lapdock-labwc"
USB_NETWORK_UNIT="/etc/systemd/network/20-lapdock-usb.network"
DROPIN="/etc/systemd/system/bluetooth.service.d/lapdock.conf"
DROPIN_DIR="/etc/systemd/system/bluetooth.service.d"

usage() {
  cat <<'EOF'
Linux Lapdock installer

Usage: ./install.sh [options]

Options:
  -h, --help    Show this help message and exit
  --headless    Install for GUI-less (Ubuntu Server) environments using
                DRM/KMS direct output and a system systemd service
  --scrcpy      Install scrcpy + labwc independent desktop daemon
                (linux-lapdock-scrcpy.service, labwc config, input_assoc.dex)
  --aoa         Install non-ADB USB AOA Bulk direct video server
                (linux-lapdock-aoa.service) with Bluetooth HID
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

video_sys_unit_content() {
  cat <<'EOF'
[Unit]
Description=Linux Lapdock USB Video Watcher (Headless DRM/KMS)
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=/opt/linux-lapdock/usb_video_watcher.sh --config /etc/lapdock.conf
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF
}

standby_unit_content() {
  cat <<'EOF'
[Unit]
Description=Linux Lapdock Standby Dashboard on tty1
After=systemd-user-sessions.service linux-lapdock-hid.service linux-lapdock-video.service
Conflicts=getty@tty1.service

[Service]
Type=simple
ExecStart=/opt/linux-lapdock/standby_ui.sh --config /etc/lapdock.conf
StandardInput=tty
StandardOutput=tty
StandardError=journal
TTYPath=/dev/tty1
TTYReset=yes
TTYVHangup=yes
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF
}

usb_network_content() {
  cat <<'EOF'
[Match]
Name=usb* enx* enp*u*

[Network]
DHCP=ipv4

[DHCPv4]
UseRoutes=no
UseDNS=no
UseNTP=no
EOF
}

aoa_unit_content() {
  cat <<'EOF'
[Unit]
Description=Linux Lapdock USB AOA Bulk Direct Video Server
After=systemd-udev-settle.service

[Service]
Type=simple
ExecStart=/usr/bin/python3 -u /opt/linux-lapdock/aoa_lapdock_server.py
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF
}

do_install_scrcpy() {
  echo "==> Step 1/5: installing required packages for scrcpy + labwc mode"
  run_cmd apt-get update
  run_cmd apt-get install -y python3 labwc seatd adb

  echo "==> Step 2/5: copying scrcpy daemon files to $INSTALL_DIR"
  run_cmd install -d "$INSTALL_DIR"
  run_cmd cp "$SCRIPT_DIR/scrcpy_lapdock_server.py" "$INSTALL_DIR/scrcpy_lapdock_server.py"
  run_cmd chmod +x "$INSTALL_DIR/scrcpy_lapdock_server.py"
  if [[ -f "$SCRIPT_DIR/tools/input_assoc/input_assoc.dex" ]]; then
    run_cmd cp "$SCRIPT_DIR/tools/input_assoc/input_assoc.dex" "$INSTALL_DIR/input_assoc.dex"
  fi
  if [[ -f "$SCRIPT_DIR/tools/window_mgr/window_mgr.dex" ]]; then
    run_cmd cp "$SCRIPT_DIR/tools/window_mgr/window_mgr.dex" "$INSTALL_DIR/window_mgr.dex"
  fi

  echo "==> Step 3/5: installing labwc config ($LABWC_CONF_DIR/rc.xml)"
  run_cmd install -d "$LABWC_CONF_DIR"
  run_cmd cp "$SCRIPT_DIR/config/labwc/rc.xml" "$LABWC_CONF_DIR/rc.xml"

  echo "==> Step 4/5: installing system unit ($SCRCPY_UNIT)"
  write_unit "$SCRCPY_UNIT" "$(cat "$SCRIPT_DIR/systemd/linux-lapdock-scrcpy.service")"

  echo "==> Step 5/5: reloading systemd and enabling services"
  run_cmd systemctl daemon-reload
  run_cmd systemctl enable --now seatd.service
  run_cmd systemctl enable --now linux-lapdock-scrcpy.service

  if [[ $DRY_RUN -eq 0 && ! -x /usr/local/bin/scrcpy ]]; then
    echo "NOTE: /usr/local/bin/scrcpy was not found."
    echo "      Install scrcpy (3.x+ with --new-display) to /usr/local/bin/scrcpy."
  fi
  echo "scrcpy + labwc Lapdock install complete."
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
  if [[ $AOA_MODE -eq 1 ]]; then
    run_cmd apt-get install -y python3 python3-dbus python3-gi python3-evdev bluez mpv libusb-1.0-0
  else
    run_cmd apt-get install -y python3 python3-dbus python3-gi python3-evdev bluez network-manager mpv iproute2
  fi

  echo "==> Step 2/7: copying application files to $INSTALL_DIR"
  run_cmd install -d "$INSTALL_DIR"
  run_cmd cp "$SCRIPT_DIR/bt_hid_server.py" "$INSTALL_DIR/bt_hid_server.py"
  run_cmd cp "$SCRIPT_DIR/hid_codec.py" "$INSTALL_DIR/hid_codec.py"
  run_cmd cp "$SCRIPT_DIR/usb_video_watcher.sh" "$INSTALL_DIR/usb_video_watcher.sh"
  run_cmd cp "$SCRIPT_DIR/standby_ui.sh" "$INSTALL_DIR/standby_ui.sh"
  run_cmd cp "$SCRIPT_DIR/aoa_lapdock_server.py" "$INSTALL_DIR/aoa_lapdock_server.py"
  run_cmd cp "$SCRIPT_DIR/lapdock.conf.example" "$INSTALL_DIR/lapdock.conf.example"
  run_cmd chmod +x "$INSTALL_DIR/bt_hid_server.py" "$INSTALL_DIR/usb_video_watcher.sh" "$INSTALL_DIR/standby_ui.sh" "$INSTALL_DIR/aoa_lapdock_server.py"

  echo "==> Step 3/7: configuration file"
  if [[ -f "$CONF_DEST" ]]; then
    echo "    $CONF_DEST already exists; keeping it unchanged."
  else
    run_cmd cp "$SCRIPT_DIR/lapdock.conf.example" "$CONF_DEST"
    if [[ $HEADLESS -eq 1 ]]; then
      run_cmd sed -i 's|^VIEWER_CMD="mpv --fs |VIEWER_CMD="mpv --vo=gpu --gpu-context=drm |' "$CONF_DEST"
    fi
  fi

  echo "==> Step 4/7: BlueZ drop-in ($DROPIN)"
  write_unit "$DROPIN" "$(dropin_content)"

  echo "==> Step 5/7: system unit ($HID_UNIT)"
  write_unit "$HID_UNIT" "$(hid_unit_content)"

  if [[ $AOA_MODE -eq 1 ]]; then
    echo "==> Step 6/7: AOA Bulk direct video unit ($AOA_UNIT)"
    write_unit "$AOA_UNIT" "$(aoa_unit_content)"
  elif [[ $HEADLESS -eq 1 ]]; then
    echo "==> Step 6/7: headless system units ($VIDEO_SYS_UNIT, $STANDBY_UNIT, $USB_NETWORK_UNIT)"
    write_unit "$VIDEO_SYS_UNIT" "$(video_sys_unit_content)"
    write_unit "$STANDBY_UNIT" "$(standby_unit_content)"
    write_unit "$USB_NETWORK_UNIT" "$(usb_network_content)"
  else
    echo "==> Step 6/7: user unit ($VIDEO_USER_UNIT)"
    write_unit "$VIDEO_USER_UNIT" "$(video_unit_content)"
  fi

  echo "==> Step 7/7: reloading systemd and enabling services"
  run_cmd systemctl daemon-reload
  run_cmd systemctl restart bluetooth.service
  run_cmd systemctl enable --now linux-lapdock-hid.service

  if [[ $AOA_MODE -eq 1 ]]; then
    run_cmd systemctl enable --now linux-lapdock-aoa.service
    if [[ $DRY_RUN -eq 0 ]]; then
      echo
      echo "AOA Bulk install complete. Bluetooth HID and USB AOA video server are enabled."
    fi
  elif [[ $HEADLESS -eq 1 ]]; then
    run_cmd systemctl enable --now linux-lapdock-video.service
    run_cmd systemctl disable --now getty@tty1.service || true
    run_cmd systemctl enable --now linux-lapdock-standby.service
    run_cmd networkctl reload || true
    if [[ $DRY_RUN -eq 0 ]]; then
      echo
      echo "Headless install complete. HID, DRM/KMS video watcher, and tty1 standby UI are enabled."
    fi
  elif [[ $DRY_RUN -eq 1 ]]; then
    echo "[DRY-RUN] as a normal user: systemctl --user daemon-reload && systemctl --user enable --now linux-lapdock-video.service"
  else
    echo
    echo "Install complete. Finally, as the desktop user run:"
    echo "  systemctl --user daemon-reload && systemctl --user enable --now linux-lapdock-video.service"
  fi
}

do_uninstall() {
  echo "==> Stopping and disabling system services"
  run_cmd systemctl disable --now linux-lapdock-hid.service || true
  if [[ -f "$VIDEO_SYS_UNIT" || $DRY_RUN -eq 1 ]]; then
    run_cmd systemctl disable --now linux-lapdock-video.service || true
  fi
  if [[ -f "$STANDBY_UNIT" || $DRY_RUN -eq 1 ]]; then
    run_cmd systemctl disable --now linux-lapdock-standby.service || true
    run_cmd systemctl enable getty@tty1.service || true
  fi
  if [[ -f "$AOA_UNIT" || $DRY_RUN -eq 1 ]]; then
    run_cmd systemctl disable --now linux-lapdock-aoa.service || true
  fi
  if [[ -f "$SCRCPY_UNIT" || $DRY_RUN -eq 1 ]]; then
    run_cmd systemctl disable --now linux-lapdock-scrcpy.service || true
  fi

  echo "==> Removing systemd units and BlueZ drop-in"
  run_cmd rm -f "$HID_UNIT"
  run_cmd rm -f "$VIDEO_USER_UNIT"
  run_cmd rm -f "$VIDEO_SYS_UNIT"
  run_cmd rm -f "$STANDBY_UNIT"
  run_cmd rm -f "$AOA_UNIT"
  run_cmd rm -f "$SCRCPY_UNIT"
  run_cmd rm -f "$USB_NETWORK_UNIT"
  run_cmd rm -f "$DROPIN"
  run_cmd rmdir "$DROPIN_DIR" 2>/dev/null || true

  echo "==> Removing $INSTALL_DIR and $LABWC_CONF_DIR"
  run_cmd rm -rf "$INSTALL_DIR" "$LABWC_CONF_DIR"

  echo "==> Reloading systemd and restarting bluetooth.service"
  run_cmd systemctl daemon-reload
  run_cmd networkctl reload || true
  run_cmd systemctl restart bluetooth.service

  echo "NOTE: $CONF_DEST is kept to protect user configuration;"
  echo "      remove it manually if it is no longer needed."
  echo "Uninstall complete."
}

main() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --headless)
        HEADLESS=1
        ;;
      --scrcpy)
        SCRCPY_MODE=1
        ;;
      --aoa)
        AOA_MODE=1
        ;;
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
  elif [[ $SCRCPY_MODE -eq 1 ]]; then
    require_root
    do_install_scrcpy
  else
    require_root
    do_install
  fi
}

main "$@"