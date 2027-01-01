#!/usr/bin/env bash
# standby_ui.sh — GUI なし (--headless) 環境で tty1 にリアルタイムの
# Lapdock 待機ダッシュボードを表示するスクリプト。
set -uo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"

usage() {
    cat <<'EOF'
使い方: standby_ui.sh [オプション]

GUI なし環境の tty1 に Lapdock 待機ダッシュボード
(ADB 接続 / scrcpy サービス / バッテリー / ネットワーク) を
リアルタイム表示します。

オプション:
  -c, --config <PATH>  読み込む設定ファイルのパス
                       (デフォルト: /etc/lapdock.conf があればそれ、
                       なければスクリプト同階層の lapdock.conf.example)
  --once               ダッシュボードを 1 回だけ描画して終了
                       (テスト・確認用)
  -h, --help           この使い方を表示して終了

例:
  ./standby_ui.sh --once
  ./standby_ui.sh -c /etc/lapdock.conf
EOF
}

# --- CLI 引数の解析 ---
CONFIG_PATH=""
CONFIG_GIVEN=0
ONCE_MODE=0
while [ $# -gt 0 ]; do
    case "$1" in
        -c|--config)
            if [ $# -lt 2 ]; then
                echo "エラー: -c/--config にはパスを指定してください" >&2
                exit 1
            fi
            CONFIG_PATH="$2"
            CONFIG_GIVEN=1
            shift 2
            ;;
        --config=*)
            CONFIG_PATH="${1#--config=}"
            CONFIG_GIVEN=1
            shift
            ;;
        --once)
            ONCE_MODE=1
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "エラー: 不明なオプション: $1" >&2
            usage >&2
            exit 1
            ;;
    esac
done

# --- 設定ファイルの解決と読み込み ---
# 設定ファイルがなければデフォルト値のみで動作する (エラーにしない)
if [ "$CONFIG_GIVEN" -eq 0 ]; then
    if [ -f /etc/lapdock.conf ]; then
        CONFIG_PATH="/etc/lapdock.conf"
    else
        CONFIG_PATH="$SCRIPT_DIR/lapdock.conf.example"
    fi
fi
if [ -f "$CONFIG_PATH" ]; then
    # shellcheck disable=SC1090
    source "$CONFIG_PATH"
fi

# 未設定項目のデフォルト値補完
BT_DEVICE_NAME="${BT_DEVICE_NAME:-EtherealLapdock}"
POLL_INTERVAL="${POLL_INTERVAL:-2}"

# --- 状態取得 (コマンド/ファイル不在でも安全に N/A 等を返す) ---

# ADB 接続状態
get_adb_device() {
    local adb_bin devices
    if [ -x /usr/local/opt/scrcpy/adb ]; then
        adb_bin="/usr/local/opt/scrcpy/adb"
    elif command -v adb >/dev/null 2>&1; then
        adb_bin="adb"
    else
        printf 'adb not found'
        return 0
    fi
    devices="$("$adb_bin" devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1}' | paste -sd ', ' -)"
    if [ -n "$devices" ]; then
        printf 'Connected (%s)' "$devices"
    else
        printf 'Waiting for USB-C (ADB)...'
    fi
}

# scrcpy + labwc サービス状態
get_scrcpy_state() {
    local state
    state="$(systemctl is-active linux-lapdock-scrcpy.service 2>/dev/null || echo "inactive")"
    state="${state%%$'\n'*}"
    if pgrep -x scrcpy >/dev/null 2>&1; then
        printf '%s (RUNNING)' "$state"
    else
        printf '%s (Standby)' "$state"
    fi
}

# バッテリー: 最初の BAT* から容量と状態を読む
get_battery() {
    local path capacity status
    for path in /sys/class/power_supply/BAT*; do
        [ -e "$path" ] || continue
        capacity="$(cat "$path/capacity" 2>/dev/null || true)"
        [ -n "$capacity" ] || continue
        status="$(cat "$path/status" 2>/dev/null || true)"
        [ -n "$status" ] || status="Unknown"
        printf '%s%% (%s)' "$capacity" "$status"
        return 0
    done
    printf 'N/A'
}

# LAN/Wi-Fi IPv4 (tailscale/docker IF を除外)
get_lan_ips() {
    local ips
    ips="$(ip -4 -o addr show scope global 2>/dev/null | awk '$2 !~ /^tailscale/ && $2 !~ /^docker/ {sub(/\/.*/,"",$4); print $2":"$4}' | paste -sd '  ' -)"
    [ -n "$ips" ] || ips="N/A"
    printf '%s' "$ips"
}

# Tailscale IPv4
get_tailscale_ip() {
    local ip
    ip="$(tailscale ip -4 2>/dev/null | head -n1)"
    [ -n "$ip" ] || ip="N/A"
    printf '%s' "$ip"
}

# --- 画面描画 ---
render_screen() {
    local adb_dev scrcpy_st battery lan ts now
    if [ "$ONCE_MODE" -eq 0 ]; then
        printf '\033[H\033[2J'
    fi
    adb_dev="$(get_adb_device)"
    scrcpy_st="$(get_scrcpy_state)"
    battery="$(get_battery)"
    lan="$(get_lan_ips)"
    ts="$(get_tailscale_ip)"
    now="$(date '+%Y-%m-%d %H:%M:%S')"
    cat <<EOF
================================================================
                 ETHEREAL LAPDOCK  [ STANDBY ]
================================================================

  ADB Device    : $adb_dev
  Lapdock Svc   : $scrcpy_st

  Battery       : $battery
  Network       : $lan
  Tailscale     : $ts
  Time          : $now

----------------------------------------------------------------
  [1] Connect phone via USB-C (USB Debugging ON)
  [2] Independent Desktop starts automatically (No tethering needed)
  [Keys] Win+Arrows: Snap | Win+Tab: Recents | Alt+F2: Login Console
================================================================
EOF
}

# --- メイン ---
if [ "$ONCE_MODE" -eq 1 ]; then
    render_screen
    exit 0
fi

# 終了時にカーソルを復帰させる
cleanup() {
    tput cnorm 2>/dev/null || true
    printf '\033[?25h'
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

printf '\033[?25l'
while true; do
    render_screen
    sleep "$POLL_INTERVAL"
done