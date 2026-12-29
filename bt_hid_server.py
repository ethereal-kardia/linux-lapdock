#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Bluetooth HID サーバー: evdev 入力 → L2CAP 経由 HID レポート転送。"""

import argparse
import selectors
import signal
import socket

from hid_codec import (
    HID_UUID,
    KEY_MAP,
    MODIFIER_MAP,
    KeyboardState,
    MouseState,
    build_sdp_record,
)

INT_PATH = "/org/bluez/linux_lapdock_hid"
PSCtrl_PSM, PDMI_PSM = 17, 19  # 制御チャネル / 割り込み(レポート)チャネル
EV_SYN, EV_KEY, EV_REL = 0, 1, 2
REL_X, REL_Y, REL_WHEEL = 0, 1, 8

def parse_args() -> argparse.Namespace:
    """コマンドライン引数を解析する。"""
    ap = argparse.ArgumentParser(description="Bluetooth HID サーバー (lapdock)")
    ap.add_argument("--name", default="Linux Lapdock", help="Bluetooth デバイス名")
    ap.add_argument("--adapter", default="hci0", help="BlueZ アダプタ名")
    ap.add_argument("--escape-keys", default="97,1",
                    help="脱出キー keycode 集合 (カンマ区切り, デフォルト 97,1)")
    ap.add_argument("--list-devices", action="store_true",
                    help="入力デバイス一覧を表示して終了")
    return ap.parse_args()

def register_hid_profile(device_name: str):
    """BlueZ に HID プロファイル (SDP レコード) を登録する。"""
    import dbus
    import dbus.service  # noqa: F401  (dbus サービス拡張のため遅延 import)
    import dbus.mainloop.glib

    dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
    bus = dbus.SystemBus()
    manager = dbus.Interface(bus.get_object("org.bluez", "/org/bluez"),
                             "org.bluez.ProfileManager1")
    manager.RegisterProfile(INT_PATH, HID_UUID, {
        "ServiceRecord": build_sdp_record(device_name),
        "Role": "server",
        "RequireAuthentication": False,
        "RequireAuthorization": False,
    })

def discover_input_devices():
    """evdev から キーボード/ポインタDevice のリストを返す (仮想系は除外)。"""
    import evdev

    keyboards, pointers = [], []
    for path in evdev.list_devices():
        try:
            dev = evdev.InputDevice(path)
        except OSError:
            continue
        name = dev.name.lower()
        if any(v in name for v in ("virtual", "power button", "sleep button", "video bus")):
            dev.close()
            continue
        caps = dev.capabilities()
        if EV_KEY in caps and 30 in caps[EV_KEY]:  # KEY_A を持つ -> キーボード
            keyboards.append(dev)
        elif EV_REL in caps and (REL_X in caps[EV_REL] or REL_Y in caps[EV_REL]):
            pointers.append(dev)  # REL_X/REL_Y を持つ -> ポインタ
    return keyboards, pointers

def set_grab(devices, grab: bool):
    """全デバイスの grab/ungrab を try/except で安全に実行する。"""
    for dev in devices:
        try:
            dev.grab() if grab else dev.ungrab()
        except OSError:
            pass

def forward_session(c_intr, devices, escape_codes: set):
    """割り込みソケット c_intr 経由で入力イベントを HID レポート転送する。"""
    kbd, mouse = KeyboardState(), MouseState()
    pressed_raw: set = set()
    grabbed = True
    dx = dy = wheel = 0

    try:
        set_grab(devices, True)
        sel = selectors.DefaultSelector()
        for dev in devices:
            sel.register(dev.fd, selectors.EVENT_READ, dev)
        try:
            while True:
                for key, _ in sel.select():
                    dev = key.data
                    try:
                        events = dev.read()
                    except OSError:
                        continue
                    for ev in events:
                        if ev.type == EV_KEY:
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
                                continue
                            if grabbed:
                                if ev.code in MODIFIER_MAP or ev.code in KEY_MAP:
                                    kbd.update_key(ev.code, pressed)
                                    c_intr.send(kbd.to_hid_report())
                                if ev.code in MouseState.BUTTON_MAP:
                                    mouse.update_button(ev.code, pressed)
                                    c_intr.send(mouse.to_hid_report())
                        elif ev.type == EV_REL:
                            if ev.code == REL_X:
                                dx += ev.value
                            elif ev.code == REL_Y:
                                dy += ev.value
                            elif ev.code == REL_WHEEL:
                                wheel += ev.value
                        elif ev.type == EV_SYN:
                            # 移動/ホイール蓄積を SYN で一括送信
                            if grabbed and (dx or dy or wheel):
                                c_intr.send(mouse.to_hid_report(dx, dy, wheel))
                                dx = dy = wheel = 0
        finally:
            sel.close()
    except (OSError, BrokenPipeError):
        pass  # セッション終了 (ソケットクローズ/切断)
    finally:
        set_grab(devices, False)

def serve_forever(args):
    """L2CAP をリッスンし、接続ごとに forward_session を繰り返す。"""
    stop = False

    def handler(signum, frame):  # noqa: ARG001
        nonlocal stop
        stop = True

    signal.signal(signal.SIGINT, handler)
    signal.signal(signal.SIGTERM, handler)
    register_hid_profile(args.name)
    escape_codes = {int(k) for k in args.escape_keys.split(",")}

    def make_socket(psm):
        """指定 PSM の L2CAP SOCK_SEQPACKET ソケットを listen まで準備する。"""
        s = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_SEQPACKET, socket.BTPROTO_L2CAP)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind((socket.BDADDR_ANY, psm))
        s.listen(1)
        return s

    s_ctrl = make_socket(PSCtrl_PSM)
    s_intr = make_socket(PDMI_PSM)

    while not stop:
        c_ctrl, _ = s_ctrl.accept()
        c_intr, _ = s_intr.accept()
        keyboards, pointers = discover_input_devices()
        try:
            forward_session(c_intr, keyboards + pointers, escape_codes)
        finally:
            c_intr.close()
            c_ctrl.close()

def main():
    """エントリーポイント: --list-devices なら一覧表示、でなければ常駐。"""
    args = parse_args()
    if args.list_devices:
        keyboards, pointers = discover_input_devices()
        for dev in keyboards:
            print(f"[keyboard] {dev.path} {dev.name}")
        for dev in pointers:
            print(f"[pointer]  {dev.path} {dev.name}")
        if not keyboards and not pointers:
            print("入力デバイスが見つかりません")
        return
    serve_forever(args)

if __name__ == "__main__":
    main()