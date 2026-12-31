#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""USB AOA v2 有線 HID サーバー: evdev 入力 → USB コントロール転送 (AOA v2 HID)。

ADB 不要・非 root・Bluetooth 不要で、USB ケーブル経由で Android 端末へ
物理キーボード・マウス・TrackPoint・タッチパッド入力を直接転送する。
"""

import argparse
import ctypes
import ctypes.util
import logging
import selectors
import signal
import time

from bt_hid_server import (
    BTN_TOOL_DOUBLETAP,
    BTN_TOOL_FINGER,
    BTN_TOUCH,
    EV_ABS,
    EV_KEY,
    EV_REL,
    EV_SYN,
    REL_WHEEL,
    REL_X,
    REL_Y,
    TouchpadTranslator,
    close_devices,
    discover_input_devices,
    scale_delta,
    set_grab,
)
from hid_codec import KEY_MAP, MODIFIER_MAP, KeyboardState, MouseState

LOG = logging.getLogger("lapdock-aoa-hid")

# AOA v2 USB Control Request 定数
AOA_REQ_GET_PROTOCOL = 51
AOA_REQ_REGISTER_HID = 54
AOA_REQ_UNREGISTER_HID = 55
AOA_REQ_SET_HID_REPORT_DESC = 56
AOA_REQ_SEND_HID_EVENT = 57

HID_ID_KEYBOARD = 1
HID_ID_MOUSE = 2

# Report ID なしの標準 8 バイトキーボード HID ディスクリプタ
AOA_KEYBOARD_DESCRIPTOR = bytes.fromhex(
    "05010906a101"
    "050719e029e715002501750195088102"
    "950175088103"
    "95067508150026ff00050719002aff008100"
    "c0"
)

# Report ID なしの標準 4 バイトマウス HID ディスクリプタ (buttons, dx, dy, wheel)
AOA_MOUSE_DESCRIPTOR = bytes.fromhex(
    "05010902a1010901a100"
    "05091901290515002501950575018102"
    "950175038103"
    "05010930093109381581257f750895038106"
    "c0c0"
)

# libusb_device_descriptor の先頭フィールド (VID/PID 取得用)
class _LibusbDeviceDescriptor(ctypes.Structure):
    _fields_ = [
        ("bLength", ctypes.c_uint8),
        ("bDescriptorType", ctypes.c_uint8),
        ("bcdUSB", ctypes.c_uint16),
        ("bDeviceClass", ctypes.c_uint8),
        ("bDeviceSubClass", ctypes.c_uint8),
        ("bDeviceProtocol", ctypes.c_uint8),
        ("bMaxPacketSize0", ctypes.c_uint8),
        ("idVendor", ctypes.c_uint16),
        ("idProduct", ctypes.c_uint16),
        ("bcdDevice", ctypes.c_uint16),
        ("iManufacturer", ctypes.c_uint8),
        ("iProduct", ctypes.c_uint8),
        ("iSerialNumber", ctypes.c_uint8),
        ("bNumConfigurations", ctypes.c_uint8),
    ]


class AoaHidTransport:
    """ctypes で libusb-1.0 を直接呼び出し AOA v2 HID を制御するトランスポート。"""

    def __init__(self, timeout_ms: int = 500):
        libname = ctypes.util.find_library("usb-1.0")
        if not libname:
            raise RuntimeError("libusb-1.0 が見つかりません")
        self._lib = ctypes.CDLL(libname)
        self._lib.libusb_get_device_list.argtypes = [
            ctypes.c_void_p,
            ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)),
        ]
        self._lib.libusb_get_device_list.restype = ctypes.c_ssize_t
        self._lib.libusb_free_device_list.argtypes = [
            ctypes.POINTER(ctypes.c_void_p),
            ctypes.c_int,
        ]
        self._lib.libusb_get_device_descriptor.argtypes = [
            ctypes.c_void_p,
            ctypes.POINTER(_LibusbDeviceDescriptor),
        ]
        self._lib.libusb_open.argtypes = [
            ctypes.c_void_p,
            ctypes.POINTER(ctypes.c_void_p),
        ]
        self._lib.libusb_close.argtypes = [ctypes.c_void_p]
        self._lib.libusb_control_transfer.argtypes = [
            ctypes.c_void_p,
            ctypes.c_uint8,
            ctypes.c_uint8,
            ctypes.c_uint16,
            ctypes.c_uint16,
            ctypes.c_void_p,
            ctypes.c_uint16,
            ctypes.c_uint,
        ]
        self._lib.libusb_control_transfer.restype = ctypes.c_int
        self._ctx = ctypes.c_void_p()
        if self._lib.libusb_init(ctypes.byref(self._ctx)) != 0:
            raise RuntimeError("libusb_init に失敗しました")
        self._handle = None
        self._timeout_ms = timeout_ms
        self.device_label = ""

    def _ctrl(self, req_type: int, req: int, val: int, idx: int, data: bytes | None = None) -> int:
        if not self._handle:
            raise OSError("AOA デバイス未接続")
        if data:
            buf = (ctypes.c_ubyte * len(data))(*data)
            ptr = ctypes.cast(buf, ctypes.c_void_p)
            length = len(data)
        else:
            ptr = None
            length = 0
        return self._lib.libusb_control_transfer(
            self._handle, req_type, req, val, idx, ptr, length, self._timeout_ms
        )

    def probe_and_open(self) -> bool:
        """接続中の USB デバイスから AOA v2 対応 Android 端末を探して HID 登録する。"""
        self.close()
        dev_list = ctypes.POINTER(ctypes.c_void_p)()
        count = self._lib.libusb_get_device_list(self._ctx, ctypes.byref(dev_list))
        if count < 0:
            return False
        try:
            for i in range(count):
                dev = dev_list[i]
                desc = _LibusbDeviceDescriptor()
                if self._lib.libusb_get_device_descriptor(dev, ctypes.byref(desc)) != 0:
                    continue
                # Linux root hub (1d6b) や一般的な非スマホ固定クラスをスキップ
                if desc.idVendor == 0x1D6B or desc.bDeviceClass == 9:
                    continue
                handle = ctypes.c_void_p()
                if self._lib.libusb_open(dev, ctypes.byref(handle)) != 0:
                    continue
                buf = (ctypes.c_ubyte * 2)()
                rc = self._lib.libusb_control_transfer(
                    handle, 0xC0, AOA_REQ_GET_PROTOCOL, 0, 0, buf, 2, self._timeout_ms
                )
                ver = (buf[0] | (buf[1] << 8)) if rc == 2 else 0
                if ver >= 2:
                    self._handle = handle
                    self.device_label = f"{desc.idVendor:04x}:{desc.idProduct:04x} (AOA v{ver})"
                    if self._register_hid_devices():
                        return True
                    self.close()
                else:
                    self._lib.libusb_close(handle)
        finally:
            self._lib.libusb_free_device_list(dev_list, 1)
        return False

    def _register_hid_devices(self) -> bool:
        """Keyboard (ID=1) と Mouse (ID=2) の HID ディスクリプタを登録する。"""
        for hid_id, desc in (
            (HID_ID_KEYBOARD, AOA_KEYBOARD_DESCRIPTOR),
            (HID_ID_MOUSE, AOA_MOUSE_DESCRIPTOR),
        ):
            # 前回残存の登録があれば掃除してから再登録
            self._ctrl(0x40, AOA_REQ_UNREGISTER_HID, hid_id, 0)
            if self._ctrl(0x40, AOA_REQ_REGISTER_HID, hid_id, len(desc)) < 0:
                return False
            if self._ctrl(0x40, AOA_REQ_SET_HID_REPORT_DESC, hid_id, 0, desc) < 0:
                return False
        # Android カーネル側で仮想 HID デバイスが生成されるまで短時間待機
        time.sleep(0.25)
        return True

    def send_keyboard(self, report: bytes):
        """8 バイトのキーボード HID レポートを送信する。"""
        rc = self._ctrl(0x40, AOA_REQ_SEND_HID_EVENT, HID_ID_KEYBOARD, 0, report)
        if rc < 0:
            raise OSError(f"AOA keyboard send failed: {rc}")

    def send_mouse(self, report: bytes):
        """4 バイトのマウス HID レポートを送信する。"""
        rc = self._ctrl(0x40, AOA_REQ_SEND_HID_EVENT, HID_ID_MOUSE, 0, report)
        if rc < 0:
            raise OSError(f"AOA mouse send failed: {rc}")

    def close(self):
        """登録済み HID を解除して USB ハンドルを閉じる。"""
        if self._handle:
            try:
                self._ctrl(0x40, AOA_REQ_UNREGISTER_HID, HID_ID_KEYBOARD, 0)
                self._ctrl(0x40, AOA_REQ_UNREGISTER_HID, HID_ID_MOUSE, 0)
            except OSError:
                pass
            self._lib.libusb_close(self._handle)
            self._handle = None
            self.device_label = ""

    def shutdown(self):
        """libusb コンテキストを解放する。"""
        self.close()
        if self._ctx:
            self._lib.libusb_exit(self._ctx)
            self._ctx = None


def parse_args() -> argparse.Namespace:
    """コマンドライン引数を解析する。"""
    ap = argparse.ArgumentParser(description="USB AOA v2 有線 HID サーバー (lapdock)")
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
        "--poll-interval",
        type=float,
        default=2.0,
        help="AOA デバイス再検出間隔 (秒, デフォルト 2.0)",
    )
    ap.add_argument(
        "--probe",
        action="store_true",
        help="AOA v2 対応端末の検出のみ実行して終了",
    )
    return ap.parse_args()


def forward_aoa_session(
    transport,
    devices,
    escape_codes: set,
    mouse_scale: float = 1.0,
    trackpoint_scale: float = 2.5,
    rescan_fn=None,
    rescan_interval: float = 5.0,
    stop_check=None,
):
    """evdev 入力を AOA v2 HID トランスポートへ転送するセッションループ。"""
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

    def _send_kbd():
        # hid_codec の 10B (0xA1, 0x01, 8B) から Report ID 以降の 8B を送信
        transport.send_keyboard(kbd.to_hid_report()[2:])

    def _send_mouse(sdx: int = 0, sdy: int = 0, swheel: int = 0):
        # hid_codec の 6B (0xA1, 0x02, 4B) から Report ID 以降の 4B を送信
        transport.send_mouse(mouse.to_hid_report(sdx, sdy, swheel)[2:])

    try:
        set_grab(devices, True)
        sel = selectors.DefaultSelector()
        for dev in devices:
            sel.register(dev.fd, selectors.EVENT_READ, dev)
        try:
            while not (stop_check and stop_check()):
                ready = sel.select(timeout=1.0)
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
                    dev = key.data
                    try:
                        events = dev.read()
                    except OSError:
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
                        continue
                    for ev in events:
                        if ev.type == EV_ABS or (
                            ev.type == EV_KEY
                            and ev.code in (BTN_TOUCH, BTN_TOOL_FINGER, BTN_TOOL_DOUBLETAP)
                        ):
                            tdx, tdy, tw, tap_button = _translator(dev).handle_event(
                                ev.type, ev.code, ev.value
                            )
                            dx += tdx
                            dy += tdy
                            wheel += tw
                            if grabbed and tap_button is not None:
                                mouse.update_button(tap_button, True)
                                _send_mouse()
                                mouse.update_button(tap_button, False)
                                _send_mouse()
                        elif ev.type == EV_KEY:
                            if ev.value == 2:
                                continue
                            pressed = ev.value != 0
                            pressed_raw.add(ev.code) if pressed else pressed_raw.discard(ev.code)
                            if escape_codes.issubset(pressed_raw) and ev.value == 1:
                                grabbed = not grabbed
                                set_grab(devices, grabbed)
                                kbd.reset()
                                mouse.reset()
                                _send_kbd()
                                _send_mouse()
                                LOG.info(
                                    "Input mode switched: %s",
                                    "REMOTE (phone)" if grabbed else "LOCAL (ubuntu)",
                                )
                                continue
                            if grabbed:
                                if ev.code in MODIFIER_MAP or ev.code in KEY_MAP:
                                    kbd.update_key(ev.code, pressed)
                                    _send_kbd()
                                if ev.code in MouseState.BUTTON_MAP:
                                    mouse.update_button(ev.code, pressed)
                                    _send_mouse()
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
                            if grabbed and (dx or dy or wheel):
                                sdx = scale_delta(dx, mouse_scale)
                                sdy = scale_delta(dy, mouse_scale)
                                _send_mouse(sdx, sdy, wheel)
                                dx = dy = wheel = 0
        finally:
            sel.close()
    except OSError as exc:
        LOG.info("AOA session ended: %s", exc)
    finally:
        set_grab(devices, False)
        close_devices(devices)


def serve_forever(args):
    """AOA v2 デバイスを監視し、検出したら有線 HID セッションを開始する。"""
    stop = False

    def handler(signum, frame):  # noqa: ARG001
        nonlocal stop
        stop = True

    signal.signal(signal.SIGINT, handler)
    signal.signal(signal.SIGTERM, handler)
    escape_codes = {int(k) for k in args.escape_keys.split(",")}
    transport = AoaHidTransport()
    LOG.info("Waiting for USB AOA v2 Android device...")
    try:
        while not stop:
            if not transport.probe_and_open():
                time.sleep(args.poll_interval)
                continue
            LOG.info("AOA v2 HID connected: %s", transport.device_label)
            keyboards, pointers = discover_input_devices()

            def _rescan_new(exclude_paths):
                k, p = discover_input_devices(exclude_paths=exclude_paths)
                return k + p

            try:
                forward_aoa_session(
                    transport,
                    keyboards + pointers,
                    escape_codes,
                    mouse_scale=args.mouse_scale,
                    trackpoint_scale=args.trackpoint_scale,
                    rescan_fn=_rescan_new,
                    stop_check=lambda: stop,
                )
            finally:
                transport.close()
                LOG.info("AOA v2 HID disconnected; waiting for reconnect...")
    finally:
        transport.shutdown()


def main():
    logging.basicConfig(
        level=logging.INFO,
        format="[%(asctime)s] [lapdock-aoa-hid] %(message)s",
    )
    args = parse_args()
    if args.probe:
        transport = AoaHidTransport()
        try:
            if transport.probe_and_open():
                print(f"OK: {transport.device_label}")
            else:
                print("NO AOA v2 DEVICE FOUND")
                raise SystemExit(1)
        finally:
            transport.shutdown()
        return
    serve_forever(args)


if __name__ == "__main__":
    main()