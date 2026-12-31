#!/usr/bin/env bash
# usb_video_watcher.sh — USB テザリング (RNDIS/NCM) IF を監視し、
# スマホ接続を検出したら映像ビューアを自動起動するスクリプト。
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"

log() {
    printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >&2
}

usage() {
    cat <<'EOF'
使い方: usb_video_watcher.sh [オプション]

USB テザリング (RNDIS/NCM) インターフェースを監視し、スマホ接続が
検出されたら映像ビューアを起動します。IF が消失するとビューアを停止し、
再接続待ち状態に戻ります。

オプション:
  -c, --config <PATH>  読み込む設定ファイルのパス
                       (デフォルト: /etc/lapdock.conf があればそれ、
                        なければスクリプト同階層の lapdock.conf.example)
  --check              ドライランチェックモード: 設定・依存コマンド・
                       現在の USB IF 検出状況を表示して正常終了する
                       (ビューアは起動しない)
  -h, --help           この使い方を表示して終了

例:
  ./usb_video_watcher.sh --check
  ./usb_video_watcher.sh -c /etc/lapdock.conf
EOF
}

# --- CLI 引数の解析 ---
CONFIG_PATH=""
CONFIG_GIVEN=0
CHECK_MODE=0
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
        --check)
            CHECK_MODE=1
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
if [ "$CONFIG_GIVEN" -eq 0 ]; then
    if [ -f /etc/lapdock.conf ]; then
        CONFIG_PATH="/etc/lapdock.conf"
    else
        CONFIG_PATH="$SCRIPT_DIR/lapdock.conf.example"
    fi
fi
if [ ! -f "$CONFIG_PATH" ]; then
    echo "エラー: 設定ファイルが見つかりません: $CONFIG_PATH" >&2
    echo "/etc/lapdock.conf を作成するか、スクリプト同階層に lapdock.conf.example を配置してください" >&2
    exit 1
fi
# shellcheck disable=SC1090
source "$CONFIG_PATH"

# 未設定項目のデフォルト値補完
: "${BT_DEVICE_NAME:=Linux Lapdock}"
: "${BT_ADAPTER:=hci0}"
: "${ESCAPE_KEYS:=97,1}"
: "${USB_IFACE_PATTERN:=^(usb[0-9]+|enx[0-9a-f]+|enp.*u.*)$}"
: "${POLL_INTERVAL:=2}"
# {HOST}/{URL} 内の '}' が展開を早期終了させるため中間変数経由で補完する
_default_video_url_template='http://{HOST}:8080/stream.mjpeg'
_default_viewer_cmd='mpv --fs --no-cache --untimed --profile=low-latency --no-demuxer-thread {URL}'
: "${VIDEO_URL_TEMPLATE:=$_default_video_url_template}"
: "${VIEWER_CMD:=$_default_viewer_cmd}"
unset _default_video_url_template _default_viewer_cmd
: "${NM_SET_NEVER_DEFAULT:=1}"

# 設定値の検証
if [[ ! "$POLL_INTERVAL" =~ ^[1-9][0-9]*$ ]]; then
    echo "エラー: POLL_INTERVAL は正の整数 (秒) で指定してください: $POLL_INTERVAL" >&2
    exit 1
fi
if [[ "$VIDEO_URL_TEMPLATE" != *"{HOST}"* ]]; then
    echo "エラー: VIDEO_URL_TEMPLATE には {HOST} プレースホルダが必要です: $VIDEO_URL_TEMPLATE" >&2
    exit 1
fi
if [[ "$VIEWER_CMD" != *"{URL}"* ]]; then
    echo "エラー: VIEWER_CMD には {URL} プレースホルダが必要です: $VIEWER_CMD" >&2
    exit 1
fi
# USB_IFACE_PATTERN が有効な正規表現か検証 (grep の終了コード 2 = 構文エラー)
_pattern_rc=0
printf 'x' | grep -Eq "$USB_IFACE_PATTERN" 2>/dev/null || _pattern_rc=$?
if [ "$_pattern_rc" -gt 1 ]; then
    echo "エラー: USB_IFACE_PATTERN が有効な正規表現ではありません: $USB_IFACE_PATTERN" >&2
    exit 1
fi

# --- USB テザリング IF 検出 ---
# /sys/class/net を走査し、パターン一致・operstate が up/unknown・
# IPv4 アドレスを持つ IF 名を 1 つ返す。見つからなければ空出力 (exit 0)。
detect_usb_iface() {
    local path name state out
    for path in /sys/class/net/*; do
        [ -e "$path" ] || continue
        name="${path##*/}"
        [[ "$name" =~ $USB_IFACE_PATTERN ]] || continue
        state="$(cat "$path/operstate" 2>/dev/null || true)"
        if [ "$state" != "up" ] && [ "$state" != "unknown" ]; then
            continue
        fi
        out="$(ip -4 -o addr show dev "$name" 2>/dev/null || true)"
        if [ -n "$out" ]; then
            printf '%s\n' "$name"
            return 0
        fi
    done
    return 0
}

# --- NetworkManager never-default の適用 ---
# NM_SET_NEVER_DEFAULT=1 かつ nmcli が存在的する場合のみ実行。
# USB テザリング接続に ipv4/ipv6.never-default=yes を適用し、
# Wi-Fi 側のデフォルトルートを維持する。失敗しても警告のみ。
ensure_never_default() {
    local iface="$1" out con_name current
    if [ "$NM_SET_NEVER_DEFAULT" != "1" ]; then
        return 0
    fi
    if ! command -v nmcli >/dev/null 2>&1; then
        log "WARN: nmcli コマンドが見つからないため never-default 設定をスキップします"
        return 0
    fi
    out="$(nmcli -t -f NAME,DEVICE con show --active 2>/dev/null || true)"
    if [ -z "$out" ]; then
        log "WARN: アクティブ接続一覧を取得できないため never-default 設定をスキップします"
        return 0
    fi
    # 行末 (最終 ':' 以降) が DEVICE。DEVICE が一致する行の NAME を取得する
    con_name="$(printf '%s\n' "$out" | awk -F':' -v dev="$iface" '
        {
            d = $NF
            n = substr($0, 1, length($0) - length(d) - 1)
            if (d == dev) { print n; exit }
        }')"
    if [ -z "$con_name" ]; then
        log "WARN: インターフェース $iface のアクティブ接続が見つからないため never-default 設定をスキップします"
        return 0
    fi
    current="$(nmcli -g ipv4.never-default con show "$con_name" 2>/dev/null || true)"
    case "$current" in
        *yes*)
            return 0
            ;;
    esac
    if nmcli con mod "$con_name" ipv4.never-default yes ipv6.never-default yes >/dev/null 2>&1; then
        log "接続 '$con_name' に ipv4/ipv6.never-default=yes を適用しました (Wi-Fi のデフォルトルートを維持)"
    else
        log "WARN: 接続 '$con_name' への never-default 適用に失敗しました (監視は継続します)"
    fi
    return 0
}

# --- スマホ側 (対向) IP の取得 ---
# 優先順: default via ルート → 近隣キャッシュ → nmcli ゲートウェイ情報。
# 取得できなければ空出力 (exit 0)。
detect_peer_ip() {
    local iface="$1" out ip=""
    out="$(ip -4 route show dev "$iface" 2>/dev/null || true)"
    if [ -n "$out" ]; then
        ip="$(printf '%s\n' "$out" | awk '
            /^default/ {
                for (i = 1; i <= NF; i++) {
                    if ($i == "via") { print $(i + 1); exit }
                }
            }')"
    fi
    if [ -z "$ip" ] && [ -r "/sys/class/net/$iface/ifindex" ]; then
        local ifindex lease_file
        ifindex="$(cat "/sys/class/net/$iface/ifindex" 2>/dev/null || true)"
        lease_file="/run/systemd/netif/leases/$ifindex"
        if [ -n "$ifindex" ] && [ -r "$lease_file" ]; then
            ip="$(awk -F'=' '/^(ROUTER|SERVER_ADDRESS)=/ { print $2; exit }' "$lease_file" 2>/dev/null || true)"
        fi
    fi
    if [ -z "$ip" ]; then
        out="$(ip -4 neigh show dev "$iface" 2>/dev/null || true)"
        if [ -n "$out" ]; then
            ip="$(printf '%s\n' "$out" | awk '
                {
                    for (i = 1; i <= NF; i++) {
                        if ($i == "REACHABLE" || $i == "STALE" || $i == "DELAY" || $i == "PROBE") {
                            print $1
                            exit
                        }
                    }
                }')"
        fi
    fi
    if [ -z "$ip" ] && command -v nmcli >/dev/null 2>&1; then
        ip="$(nmcli -g IP4.GATEWAY dev show "$iface" 2>/dev/null | awk -F',' 'NR==1 { print $1 }' || true)"
        if [ "$ip" = "--" ]; then
            ip=""
        fi
    fi
    printf '%s\n' "$ip"
    return 0
}

# --- 映像エンドポイント疎通チェック ---
# tcp:// / http:// / rtsp:// URL から host と port を抜いて
# timeout 1 bash -c "exec 3<>/dev/tcp/$host/$port" で疎通確認する。
check_stream_endpoint() {
    local url="$1" rest host port
    case "$url" in
        tcp://*|http://*|rtsp://*) ;;
        *) return 1 ;;
    esac
    rest="${url#*://}"
    host="${rest%%[:/]*}"
    if [[ "$rest" == *:* ]]; then
        port="${rest#*:}"
        port="${port%%/*}"
    else
        case "$url" in
            http://*) port=80 ;;
            rtsp://*) port=554 ;;
            *) return 1 ;;
        esac
    fi
    if [ -z "$host" ] || [ -z "$port" ]; then
        return 1
    fi
    timeout 1 bash -c "exec 3<>/dev/tcp/$host/$port" >/dev/null 2>&1
}

# --- ビューア状態管理 ---
viewer_pid=""
current_iface=""
blocked_iface=""
peer_warned=0

# PID の生存確認 (ゾンビ状態は死亡とみなす)
is_pid_alive() {
    local pid="$1" line state
    [ -n "$pid" ] || return 1
    [ -r "/proc/$pid/stat" ] || return 1
    line="$(<"/proc/$pid/stat")" || return 1
    # /proc/PID/stat 形式: pid (comm) state ...
    state="${line#*') '}"
    state="${state%% *}"
    [ "$state" != "Z" ]
}

stop_viewer() {
    local pid="$viewer_pid"
    viewer_pid=""
    [ -n "$pid" ] || return 0
    if command -v pkill >/dev/null 2>&1; then
        pkill -TERM -P "$pid" 2>/dev/null || true
    fi
    kill -TERM "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
    log "ビューアを停止しました (pid=$pid)"
}

cleanup() {
    stop_viewer
}
trap cleanup EXIT
trap 'cleanup; exit 130' INT
trap 'cleanup; exit 143' TERM

# --- メイン監視ループ ---
run_watch_loop() {
    local iface peer_ip url viewer_cmd
    local stream_warned=0
    log "USB ビデオ ウォッチャーを開始します"
    log "  設定ファイル: $CONFIG_PATH"
    log "  監視パターン: $USB_IFACE_PATTERN (監視間隔 ${POLL_INTERVAL}s)"
    while :; do
        iface="$(detect_usb_iface || true)"
        if [ -z "$iface" ]; then
            # USB IF なし: ビューアを停止し状態をリセットして再接続待ち
            if [ -n "$viewer_pid" ]; then
                log "USB テザリングインターフェースが消失しました。ビューアを停止します"
                stop_viewer
            fi
            current_iface=""
            blocked_iface=""
            peer_warned=0
            stream_warned=0
        else
            if [ "$iface" != "$current_iface" ]; then
                current_iface="$iface"
                blocked_iface=""
                peer_warned=0
                stream_warned=0
                log "USB テザリングインターフェースを検出しました: $iface"
            fi
            if [ -z "$viewer_pid" ] && [ "$blocked_iface" != "$iface" ]; then
                peer_ip="$(detect_peer_ip "$iface" || true)"
                if [ -n "$peer_ip" ]; then
                    url="${VIDEO_URL_TEMPLATE//\{HOST\}/$peer_ip}"
                    if ! check_stream_endpoint "$url"; then
                        if [ "$stream_warned" -eq 0 ]; then
                            stream_warned=1
                            log "映像エンドポイント待機中: $url"
                        fi
                    else
                        ensure_never_default "$iface"
                        log "スマホ側 IP: $peer_ip -> $url"
                        viewer_cmd="${VIEWER_CMD//\{URL\}/$url}"
                        log "ビューアを起動します: $viewer_cmd"
                        eval "$viewer_cmd" &
                        viewer_pid=$!
                        log "ビューアを起動しました (pid=$viewer_pid)"
                    fi
                elif [ "$peer_warned" -eq 0 ]; then
                    peer_warned=1
                    log "スマホ側 IP がまだ検出できません (次のポーリングで再試行します)"
                fi
            fi
            # 起動中ビューアの生存確認
            if [ -n "$viewer_pid" ]; then
                if ! is_pid_alive "$viewer_pid"; then
                    local rc=0
                    wait "$viewer_pid" 2>/dev/null || rc=$?
                    viewer_pid=""
                    if [ "$rc" -eq 0 ]; then
                        blocked_iface="$current_iface"
                        log "ビューアが正常終了しました。USB の切断/再接続まで自動再起動しません"
                    else
                        blocked_iface=""
                        log "ビューアが異常終了しました (rc=$rc)。再接続を待機します"
                    fi
                fi
            fi
        fi
        sleep "$POLL_INTERVAL"
    done
}

# --- ドライランチェックモード ---
run_check() {
    local cmd viewer_bin iface peer_ip
    echo "=== usb_video_watcher.sh --check ==="
    echo
    echo "--- 設定 ---"
    echo "  設定ファイル: $CONFIG_PATH"
    echo "  BT_DEVICE_NAME=$BT_DEVICE_NAME"
    echo "  BT_ADAPTER=$BT_ADAPTER"
    echo "  ESCAPE_KEYS=$ESCAPE_KEYS"
    echo "  USB_IFACE_PATTERN=$USB_IFACE_PATTERN"
    echo "  POLL_INTERVAL=$POLL_INTERVAL"
    echo "  VIDEO_URL_TEMPLATE=$VIDEO_URL_TEMPLATE"
    echo "  VIEWER_CMD=$VIEWER_CMD"
    echo "  NM_SET_NEVER_DEFAULT=$NM_SET_NEVER_DEFAULT"
    echo
    echo "--- 依存コマンド ---"
    viewer_bin="${VIEWER_CMD%% *}"
    for cmd in ip awk pkill nmcli; do
        if command -v "$cmd" >/dev/null 2>&1; then
            echo "  $cmd: OK ($(command -v "$cmd"))"
        else
            echo "  $cmd: MISSING"
        fi
    done
    if command -v "$viewer_bin" >/dev/null 2>&1; then
        echo "  $viewer_bin: OK ($(command -v "$viewer_bin"))"
    else
        echo "  $viewer_bin: MISSING (ビューアは起動できません)"
    fi
    echo
    echo "--- USB テザリング IF 検出 ---"
    iface="$(detect_usb_iface || true)"
    if [ -z "$iface" ]; then
        echo "  現在の検出: none"
    else
        echo "  現在の検出: $iface"
        peer_ip="$(detect_peer_ip "$iface" || true)"
        if [ -n "$peer_ip" ]; then
            echo "  スマホ側 IP: $peer_ip"
            echo "  展開例 URL: ${VIDEO_URL_TEMPLATE//\{HOST\}/$peer_ip}"
        else
            echo "  スマホ側 IP: 未検出"
        fi
    fi
    echo
    echo "チェック完了 (ビューアは起動していません)"
    return 0
}

if [ "$CHECK_MODE" -eq 1 ]; then
    run_check
    exit 0
fi

run_watch_loop