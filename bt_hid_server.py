#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Bluetooth HID サーバー: evdev 入力 → L2CAP 経由 HID レポート転送。"""

import argparse
import logging
import selectors
import signal
import socket
import subprocess
import time

from hid_codec import (
    HID_UUID,
    KEY_MAP,
    MODIFIER_MAP,
    KeyboardState,
    MouseState,
    build_sdp_record,
)

LOG = logging.getLogger("lapdock-hid")
INT_PATH = "/org/bluez/linux_lapdock_hid"
PSCtrl_PSM, PDMI_PSM = 17, 19  # 制御チャネル / 割り込み(レポート)チャネル
EV_SYN, EV_KEY, EV_REL, EV_ABS = 0, 1, 2, 3
REL_X, REL_Y, REL_WHEEL = 0, 1, 8
ABS_X, ABS_Y = 0, 1
BTN_LEFT, BTN_RIGHT = 272, 273
BTN_TOOL_FINGER, BTN_TOUCH, BTN_TOOL_DOUBLETAP = 325, 330, 333


def parse_args() -> argparse.Namespace:
    """コマンドライン引数を解析する。"""
    ap = argparse.ArgumentParser(description="Bluetooth HID サーバー (lapdock)")
    ap.add_argument("--name", default="Linux Lapdock", help="Bluetooth デバイス名")
    ap.add_argument("--adapter", default="hci0", help="BlueZ アダプタ名")
    ap.add_argument(
        "--escape-keys",
        default="97,1",
        help="脱出キー keycode 集合 (カンマ区切り, デフォルト 97,1)",
    )
    ap.add_argument(
        "--mouse-scale",
        type=float,
        default=1.0,
        help="ポインタ移動量の感度倍率 (デフォルト 1.0)",
    )
    ap.add_argument(
        "--trackpoint-scale",
        type=float,
        default=2.5,
        help="TrackPoint の追加感度倍率 (デフォルト 2.5)",
    )
    ap.add_argument(
        "--discoverable",
        action="store_true",
        help="起動時に Bluetooth アダプタを Discoverable にする",
    )
    ap.add_argument(
        "--list-devices",
        action="store_true",
        help="入力デバイス一覧を表示して終了",
    )
    return ap.parse_args()


def scale_delta(value: int, scale: float) -> int:
    """ポインタ移動量に感度倍率を適用する (非ゼロ入力の極小移動も符号を維持)。"""
    if value == 0:
        return 0
    scaled = int(round(value * scale))
    if scaled == 0 and scale > 0:
        return 1 if value > 0 else -1
    return scaled


class TouchpadTranslator:
    """タッチパッドの EV_ABS / タッチ系 EV_KEY をマウス移动・スクロール・タップクリックへ変換する。"""

    def __init__(
        self,
        move_scale: float = 0.35,
        scroll_step: float = 45.0,
        tap_max_sec: float = 0.22,
        tap_max_dist: float = 35.0,
    ):
        self.move_scale = move_scale
        self.scroll_step = scroll_step
        self.tap_max_sec = tap_max_sec
        self.tap_max_dist = tap_max_dist
        self._last_x = None
        self._last_y = None
        self._dx_frac = 0.0
        self._dy_frac = 0.0
        self._wheel_frac = 0.0
        self._two_finger = False
        self._touch_start = None
        self._touch_dist = 0.0

    def handle_event(self, ev_type: int, ev_code: int, ev_value: int, now: float | None = None):
        """evdev イベント 1 件を処理し (dx, dy, wheel, tap_button) を返す。"""
        if now is None:
            now = time.monotonic()
        dx = dy = wheel = 0
        tap_button = None
        if ev_type == EV_ABS:
            if ev_code == ABS_X:
                if self._last_x is not None:
                    delta = ev_value - self._last_x
                    if self._touch_start is not None:
                        self._touch_dist += abs(delta)
                    if not self._two_finger:
                        self._dx_frac += delta * self.move_scale
                        dx = int(self._dx_frac)
                        self._dx_frac -= dx
                self._last_x = ev_value
            elif ev_code == ABS_Y:
                if self._last_y is not None:
                    delta = ev_value - self._last_y
                    if self._touch_start is not None:
                        self._touch_dist += abs(delta)
                    if self._two_finger:
                        self._wheel_frac += delta / self.scroll_step
                        wheel = int(self._wheel_frac)
                        self._wheel_frac -= wheel
                    else:
                        self._dy_frac += delta * self.move_scale
                        dy = int(self._dy_frac)
                        self._dy_frac -= dy
                self._last_y = ev_value
        elif ev_type == EV_KEY:
            if ev_code == BTN_TOOL_DOUBLETAP:
                self._two_finger = ev_value == 1
            elif ev_code == BTN_TOUCH:
                if ev_value == 1:
                    self._touch_start = now
                    self._touch_dist = 0.0
                elif self._touch_start is not None:
                    duration = now - self._touch_start
                    if duration <= self.tap_max_sec and self._touch_dist <= self.tap_max_dist:
                        tap_button = BTN_RIGHT if self._two_finger else BTN_LEFT
                    self._touch_start = None
        return dx, dy, wheel, tap_button


def handle_control_packet(c_ctrl, data: bytes) -> bool:
    """PSM 17 制御チャネルの HID リクエストに応答する。継続可なら True。"""
    if not data:
        return False
    header = data[0]
    msg_type = header & 0xF0
    param = header & 0x0F
    if msg_type == 0x10:  # HID_CONTROL
        if param == 0x05:  # VIRTUAL_CABLE_UNPLUG
            LOG.info("Received VIRTUAL_CABLE_UNPLUG from host")
            return False
        return True
    # SET_PROTOCOL (0x70), SET_IDLE (0x90), SET_REPORT (0x50) 等へ SUCCESS を返す
    c_ctrl.send(b"\x00")
    return True


def configure_adapter(adapter: str, device_name: str, discoverable: bool):
    """BlueZ アダプタを Powered / Pairable / Alias 設定する。"""
    try:
        import dbus

        bus = dbus.SystemBus()
        props = dbus.Interface(
            bus.get_object("org.bluez", f"/org/bluez/{adapter}"),
            "org.freedesktop.DBus.Properties",
        )
        props.Set("org.bluez.Adapter1", "Powered", dbus.Boolean(True))
        props.Set("org.bluez.Adapter1", "Pairable", dbus.Boolean(True))
        props.Set("org.bluez.Adapter1", "Alias", dbus.String(device_name))
        if discoverable:
            props.Set("org.bluez.Adapter1", "Discoverable", dbus.Boolean(True))
        try:
            subprocess.run(
                ["hciconfig", adapter, "class", "0x0025c0"],
                check=False,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
        except OSError:
            pass
        LOG.info(
            "Adapter %s configured (alias=%s, discoverable=%s)",
            adapter,
            device_name,
            discoverable,
        )
    except Exception as exc:  # noqa: BLE001
        LOG.warning("Failed to configure BlueZ adapter %s: %s", adapter, exc)


def register_hid_profile(device_name: str):
    """BlueZ に HID プロファイル (SDP レコード) を登録する。"""
    import dbus
    import dbus.service  # noqa: F401  (dbus サービス拡張のため遅延 import)
    import dbus.mainloop.glib

    dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
    bus = dbus.SystemBus()
    manager = dbus.Interface(
        bus.get_object("org.bluez", "/org/bluez"),
        "org.bluez.ProfileManager1",
    )
    manager.RegisterProfile(
        INT_PATH,
        HID_UUID,
        {
            "ServiceRecord": build_sdp_record(device_name),
            "Role": "server",
            "RequireAuthentication": False,
            "RequireAuthorization": False,
        },
    )


def discover_input_devices(exclude_paths=None):
    """evdev からキーボード/ポインタ Device のリストを返す (仮想系は除外)。"""
    import evdev

    excluded = exclude_paths or set()
    keyboards, pointers = [], []
    for path in evdev.list_devices():
        if path in excluded:
            continue
        try:
            dev = evdev.InputDevice(path)
        except OSError:
            continue
        name = dev.name.lower()
        if any(v in name for v in ("virtual", "power button", "sleep button", "video bus")):
            dev.close()
            continue
        caps = dev.capabilities()
        key_caps = caps.get(EV_KEY, ())
        # KEY_A(30) / KEY_1(2) / KEY_KP1(79) のいずれかを持てばキーボード/サイドキーとみなす
        if 30 in key_caps or 2 in key_caps or 79 in key_caps:
            keyboards.append(dev)
        elif EV_REL in caps and (REL_X in caps[EV_REL] or REL_Y in caps[EV_REL]):
            pointers.append(dev)  # REL_X/REL_Y を持つ -> ポインタ
        elif EV_ABS in caps and BTN_TOOL_FINGER in key_caps:
            abs_codes = {c[0] if isinstance(c, tuple) else c for c in caps[EV_ABS]}
            if ABS_X in abs_codes and ABS_Y in abs_codes:
                pointers.append(dev)  # ABS_X/ABS_Y + BTN_TOOL_FINGER を持つ -> タッチパッド
            else:
                dev.close()
        else:
            dev.close()
    return keyboards, pointers


def set_grab(devices, grab: bool):
    """全デバイスの grab/ungrab を try/except で安全に実行する。"""
    for dev in devices:
        try:
            dev.grab() if grab else dev.ungrab()
        except OSError:
            pass


def close_devices(devices):
    """全デバイスの FD を安全にクローズする。"""
    for dev in devices:
        try:
            dev.close()
        except OSError:
            pass


def forward_session(
    c_intr,
    devices,
    escape_codes: set,
    c_ctrl=None,
    mouse_scale: float = 1.0,
    trackpoint_scale: float = 2.5,
    rescan_fn=None,
    rescan_interval: float = 5.0,
):
    """割り込みソケット c_intr 経由で入力イベントを HID レポート転送する。"""
    kbd, mouse = KeyboardState(), MouseState()
    pressed_raw: set = set()
    grabbed = True
    dx = dy = wheel = 0
    devices = list(devices)
    active_paths = {getattr(dev, "path", id(dev)) for dev in devices}
    last_scan = time.monotonic()
    translators: dict = {}

    def _translator(dev):
        dpath = getattr(dev, "path", id(dev))
        if dpath not in translators:
            translators[dpath] = TouchpadTranslator()
        return translators[dpath]

    try:
        set_grab(devices, True)
        sel = selectors.DefaultSelector()
        for dev in devices:
            sel.register(dev.fd, selectors.EVENT_READ, dev)
        if c_ctrl is not None and c_ctrl.fileno() >= 0:
            sel.register(c_ctrl, selectors.EVENT_READ, "ctrl")
        try:
            running = True
            while running:
                timeout = rescan_interval if rescan_fn is not None else None
                ready = sel.select(timeout=timeout)
                if rescan_fn is not None and (time.monotonic() - last_scan) >= rescan_interval:
                    last_scan = time.monotonic()
                    try:
                        new_devs = rescan_fn(set(active_paths))
                    except Exception as exc:  # noqa: BLE001
                        LOG.warning("Hotplug rescan error: %s", exc)
                        new_devs = []
                    for ndev in new_devs:
                        npath = getattr(ndev, "path", id(ndev))
                        if npath in active_paths:
                            close_devices([ndev])
                            continue
                        if grabbed:
                            set_grab([ndev], True)
                        sel.register(ndev.fd, selectors.EVENT_READ, ndev)
                        devices.append(ndev)
                        active_paths.add(npath)
                        LOG.info("Hotplug added: %s (%s)", npath, getattr(ndev, "name", "unknown"))
                for key, _ in ready:
                    if key.data == "ctrl":
                        data = c_ctrl.recv(64)
                        if not handle_control_packet(c_ctrl, data):
                            running = False
                            break
                        continue
                    dev = key.data
                    try:
                        events = dev.read()
                    except OSError:
                        # USB 抜去等で読めなくなったデバイスを安全に除去して継続
                        dpath = getattr(dev, "path", id(dev))
                        try:
                            sel.unregister(dev.fd)
                        except (KeyError, ValueError):
                            pass
                        if dev in devices:
                            devices.remove(dev)
                        active_paths.discard(dpath)
                        translators.pop(dpath, None)
                        close_devices([dev])
                        LOG.info("Hotplug removed: %s", dpath)
                        continue
                    for ev in events:
                        if ev.type == EV_ABS or (
                            ev.type == EV_KEY
                            and ev.code in (BTN_TOUCH, BTN_TOOL_FINGER, BTN_TOOL_DOUBLETAP)
                        ):
                            # タッチパッド: 移動/スクロールを合算し、タップならクリックを即時送信
                            tdx, tdy, tw, tap_button = _translator(dev).handle_event(
                                ev.type, ev.code, ev.value
                            )
                            dx += tdx
                            dy += tdy
                            wheel += tw
                            if grabbed and tap_button is not None:
                                mouse.update_button(tap_button, True)
                                c_intr.send(mouse.to_hid_report())
                                mouse.update_button(tap_button, False)
                                c_intr.send(mouse.to_hid_report())
                        elif ev.type == EV_KEY:
                            # Linux カーネルのキーリピート (value==2) は L2CAP 詰まり原因のため送信しない
                            if ev.value == 2:
                                continue
                            pressed = ev.value != 0
                            pressed_raw.add(ev.code) if pressed else pressed_raw.discard(ev.code)
                            # 脱出キー同時押下で grab をトグル
                            if escape_codes.issubset(pressed_raw) and ev.value == 1:
                                grabbed = not grabbed
                                set_grab(devices, grabbed)
                                kbd.reset()
                                mouse.reset()
                                c_intr.send(kbd.to_hid_report())
                                c_intr.send(mouse.to_hid_report())
                                LOG.info(
                                    "Input mode switched: %s",
                                    "REMOTE (phone)" if grabbed else "LOCAL (ubuntu)",
                                )
                                continue
                            if grabbed:
                                if ev.code in MODIFIER_MAP or ev.code in KEY_MAP:
                                    kbd.update_key(ev.code, pressed)
                                    c_intr.send(kbd.to_hid_report())
                                if ev.code in MouseState.BUTTON_MAP:
                                    mouse.update_button(ev.code, pressed)
                                    c_intr.send(mouse.to_hid_report())
                        elif ev.type == EV_REL:
                            dev_name = getattr(dev, "name", "").lower()
                            rel_scale = trackpoint_scale if "trackpoint" in dev_name else 1.0
                            if ev.code == REL_X:
                                dx += scale_delta(ev.value, rel_scale)
                            elif ev.code == REL_Y:
                                dy += scale_delta(ev.value, rel_scale)
                            elif ev.code == REL_WHEEL:
                                wheel += ev.value
                        elif ev.type == EV_SYN:
                            # 移動/ホイール蓄積を SYN で一括送信
                            if grabbed and (dx or dy or wheel):
                                sdx = scale_delta(dx, mouse_scale)
                                sdy = scale_delta(dy, mouse_scale)
                                c_intr.send(mouse.to_hid_report(sdx, sdy, wheel))
                                dx = dy = wheel = 0
        finally:
            sel.close()
    except (OSError, BrokenPipeError):
        pass  # セッション終了 (ソケットクローズ/切断)
    finally:
        set_grab(devices, False)
        close_devices(devices)


def serve_forever(args):
    """L2CAP をリッスンし、接続ごとに forward_session を繰り返す。"""
    stop = False

    def handler(signum, frame):  # noqa: ARG001
        nonlocal stop
        stop = True

    signal.signal(signal.SIGINT, handler)
    signal.signal(signal.SIGTERM, handler)
    configure_adapter(args.adapter, args.name, args.discoverable)
    register_hid_profile(args.name)
    escape_codes = {int(k) for k in args.escape_keys.split(",")}

    def make_socket(psm, timeout_sec):
        """指定 PSM の L2CAP SOCK_SEQPACKET ソケットを listen まで準備する。"""
        s = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_SEQPACKET, socket.BTPROTO_L2CAP)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind((socket.BDADDR_ANY, psm))
        s.listen(1)
        s.settimeout(timeout_sec)
        return s

    s_ctrl = make_socket(PSCtrl_PSM, 1.0)
    s_intr = make_socket(PDMI_PSM, 5.0)
    LOG.info("Waiting for Bluetooth HID connection on PSM %d/%d...", PSCtrl_PSM, PDMI_PSM)

    try:
        while not stop:
            try:
                c_ctrl, addr = s_ctrl.accept()
            except socket.timeout:
                continue
            try:
                c_intr, _ = s_intr.accept()
            except socket.timeout:
                c_ctrl.close()
                continue
            LOG.info("Client connected: %s", addr)
            keyboards, pointers = discover_input_devices()
            def _rescan_new(exclude_paths):
                k, p = discover_input_devices(exclude_paths=exclude_paths)
                return k + p

            try:
                forward_session(
                    c_intr,
                    keyboards + pointers,
                    escape_codes,
                    c_ctrl=c_ctrl,
                    mouse_scale=args.mouse_scale,
                    trackpoint_scale=args.trackpoint_scale,
                    rescan_fn=_rescan_new,
                )
            finally:
                c_intr.close()
                c_ctrl.close()
                LOG.info("Client disconnected")
    finally:
        s_intr.close()
        s_ctrl.close()


def main():
    """エントリーポイント: --list-devices なら一覧表示、でなければ常駐。"""
    logging.basicConfig(
        level=logging.INFO,
        format="[%(asctime)s] [lapdock-hid] %(message)s",
    )
    args = parse_args()
    if args.list_devices:
        keyboards, pointers = discover_input_devices()
        for dev in keyboards:
            print(f"[keyboard] {dev.path} {dev.name}")
        for dev in pointers:
            print(f"[pointer]  {dev.path} {dev.name}")
        if not keyboards and not pointers:
            print("入力デバイスが見つかりません")
        close_devices(keyboards + pointers)
        return
    serve_forever(args)


if __name__ == "__main__":
    main()
