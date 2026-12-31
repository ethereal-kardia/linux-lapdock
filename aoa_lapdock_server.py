#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""USB AOA v2 統合サーバー: 同一プロセス・同一 libusb ハンドルで映像と HID を同時転送する。

1 本の USB ケーブルで Android 端末 (EtherealLapdock) を USB Accessory Mode
(18d1:2d00 / 2d01) に切り替え、Interface 0 の Bulk IN から受信した H.264
バイトストリームを mpv の標準入力へ流しつつ、EP0 Control Transfer で
キーボード・マウス・TrackPoint・タッチパッド入力を AOA v2 HID として転送する。
"""

import argparse
import ctypes
import ctypes.util
import glob
import logging
import os
import re
import shlex
import signal
import subprocess
import threading
import time

from aoa_hid_server import (
    AOA_KEYBOARD_DESCRIPTOR,
    AOA_MOUSE_DESCRIPTOR,
    AOA_REQ_GET_PROTOCOL,
    AOA_REQ_REGISTER_HID,
    AOA_REQ_SEND_HID_EVENT,
    AOA_REQ_SET_HID_REPORT_DESC,
    AOA_REQ_UNREGISTER_HID,
    HID_ID_KEYBOARD,
    HID_ID_MOUSE,
    _LibusbDeviceDescriptor,
    forward_aoa_session,
)
from bt_hid_server import discover_input_devices

LOG = logging.getLogger("lapdock-aoa")

AOA_VID = 0x18D1
AOA_PIDS = (0x2D00, 0x2D01)
AOA_REQ_SEND_STRING = 52
AOA_REQ_START = 53

AOA_STRINGS = (
    b"Ethereal\x00",
    b"EtherealLapdock\x00",
    b"Linux Lapdock Display & HID\x00",
    b"1.0\x00",
    b"https://github.com/ethereal-kardia/linux-lapdock\x00",
    b"ETHEREAL-LAPDOCK-01\x00",
)

LIBUSB_ERROR_TIMEOUT = -7
DEFAULT_BULK_IN_EP = 0x81
DEFAULT_BULK_OUT_EP = 0x01
DEFAULT_VIDEO_CMD = (
    "mpv --profile=low-latency --no-cache --untimed --no-demuxer-thread "
    "--demuxer=lavf --demuxer-lavf-format=h264 "
    "--demuxer-lavf-o=fflags=+nobuffer+discardcorrupt "
    "--demuxer-lavf-probesize=32 --demuxer-lavf-analyzeduration=0 "
    "--no-correct-pts --container-fps-override=60 "
    "--vd-lavc-threads=1 --vd-lavc-o=flags=+low_delay "
    "--video-latency-hacks=yes --hwdec=no "
    "--vo=gpu --gpu-context=drm --opengl-swapinterval=0 -"
)


class AoaLapdockTransport:
    """AOA v2 の Bulk 映像受信と EP0 HID 転送を同一 libusb ハンドルで制御する。"""

    def __init__(
        self,
        timeout_ms: int = 500,
        bulk_in_ep: int = DEFAULT_BULK_IN_EP,
        bulk_out_ep: int = DEFAULT_BULK_OUT_EP,
    ):
        libname = ctypes.util.find_library("usb-1.0")
        if not libname:
            raise RuntimeError("libusb-1.0 が見つかりません")
        self._lib = ctypes.CDLL(libname)
        self._lib.libusb_init.argtypes = [ctypes.POINTER(ctypes.c_void_p)]
        self._lib.libusb_init.restype = ctypes.c_int
        self._lib.libusb_exit.argtypes = [ctypes.c_void_p]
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
        self._lib.libusb_claim_interface.argtypes = [ctypes.c_void_p, ctypes.c_int]
        self._lib.libusb_claim_interface.restype = ctypes.c_int
        self._lib.libusb_release_interface.argtypes = [ctypes.c_void_p, ctypes.c_int]
        self._lib.libusb_release_interface.restype = ctypes.c_int
        self._lib.libusb_kernel_driver_active.argtypes = [ctypes.c_void_p, ctypes.c_int]
        self._lib.libusb_kernel_driver_active.restype = ctypes.c_int
        self._lib.libusb_detach_kernel_driver.argtypes = [ctypes.c_void_p, ctypes.c_int]
        self._lib.libusb_detach_kernel_driver.restype = ctypes.c_int
        self._lib.libusb_bulk_transfer.argtypes = [
            ctypes.c_void_p,
            ctypes.c_uint8,
            ctypes.c_void_p,
            ctypes.c_int,
            ctypes.POINTER(ctypes.c_int),
            ctypes.c_uint,
        ]
        self._lib.libusb_bulk_transfer.restype = ctypes.c_int
        self._ctx = ctypes.c_void_p()
        if self._lib.libusb_init(ctypes.byref(self._ctx)) != 0:
            raise RuntimeError("libusb_init に失敗しました")
        self._handle = None
        self._claimed = False
        self.hid_ready = False
        self._timeout_ms = timeout_ms
        self.bulk_in_ep = bulk_in_ep
        self.bulk_out_ep = bulk_out_ep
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

    def _open_accessory_device(self) -> bool:
        """18d1:2d00/2d01 のアクセスリモード端末をオープンし HID 登録する。"""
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
                if desc.idVendor != AOA_VID or desc.idProduct not in AOA_PIDS:
                    continue
                handle = ctypes.c_void_p()
                if self._lib.libusb_open(dev, ctypes.byref(handle)) != 0:
                    continue
                self._handle = handle
                if self._lib.libusb_kernel_driver_active(self._handle, 0) == 1:
                    self._lib.libusb_detach_kernel_driver(self._handle, 0)
                if self._lib.libusb_claim_interface(self._handle, 0) != 0:
                    self.close()
                    continue
                self._claimed = True
                self.hid_ready = self._register_hid_devices()
                mode = "AOA Bulk+HID" if self.hid_ready else "AOA Bulk only"
                self.device_label = f"{desc.idVendor:04x}:{desc.idProduct:04x} ({mode})"
                return True
            return False
        finally:
            self._lib.libusb_free_device_list(dev_list, 1)

    def _switch_to_accessory_mode(self) -> bool:
        """AOA v2 対応 (未切替) 端末に字符串を送ってアクセスリモードへ切替える。"""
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
                if desc.idVendor == 0x1D6B or desc.bDeviceClass == 9 or desc.idVendor == AOA_VID:
                    continue
                handle = ctypes.c_void_p()
                if self._lib.libusb_open(dev, ctypes.byref(handle)) != 0:
                    continue
                buf = (ctypes.c_ubyte * 2)()
                rc = self._lib.libusb_control_transfer(
                    handle, 0xC0, AOA_REQ_GET_PROTOCOL, 0, 0, buf, 2, self._timeout_ms
                )
                ver = (buf[0] | (buf[1] << 8)) if rc == 2 else 0
                if ver < 2:
                    self._lib.libusb_close(handle)
                    continue
                ok = True
                for str_idx, s in enumerate(AOA_STRINGS):
                    sbuf = (ctypes.c_ubyte * len(s))(*s)
                    if self._lib.libusb_control_transfer(
                        handle, 0x40, AOA_REQ_SEND_STRING, str_idx, 0, sbuf, len(s), self._timeout_ms
                    ) < 0:
                        ok = False
                        break
                if ok:
                    self._lib.libusb_control_transfer(
                        handle, 0x40, AOA_REQ_START, 0, 0, None, 0, self._timeout_ms
                    )
                    LOG.info(
                        "AOA accessory mode switch sent: %04x:%04x (v%d)",
                        desc.idVendor,
                        desc.idProduct,
                        ver,
                    )
                self._lib.libusb_close(handle)
                if ok:
                    return True
            return False
        finally:
            self._lib.libusb_free_device_list(dev_list, 1)

    def probe_and_open(self, switch_timeout: float = 5.0) -> bool:
        """アクセスリモード端末を検出・オープンする。未切替なら AOA 切替を試みてから再接続待機する。"""
        self.close()
        if self._open_accessory_device():
            return True
        if not self._switch_to_accessory_mode():
            return False
        deadline = time.monotonic() + switch_timeout
        while time.monotonic() < deadline:
            if self._open_accessory_device():
                return True
            time.sleep(0.3)
        return False

    def _register_hid_devices(self) -> bool:
        """Keyboard (ID=1) と Mouse (ID=2) の HID ディスクリプタを登録する。"""
        for hid_id, desc in (
            (HID_ID_KEYBOARD, AOA_KEYBOARD_DESCRIPTOR),
            (HID_ID_MOUSE, AOA_MOUSE_DESCRIPTOR),
        ):
            self._ctrl(0x40, AOA_REQ_UNREGISTER_HID, hid_id, 0)
            if self._ctrl(0x40, AOA_REQ_REGISTER_HID, hid_id, len(desc)) < 0:
                return False
            if self._ctrl(0x40, AOA_REQ_SET_HID_REPORT_DESC, hid_id, 0, desc) < 0:
                return False
        time.sleep(0.25)
        return True

    def send_keyboard(self, report: bytes):
        """8 バイトのキーボード HID レポートを EP0 経由で送信する。"""
        rc = self._ctrl(0x40, AOA_REQ_SEND_HID_EVENT, HID_ID_KEYBOARD, 0, report)
        if rc < 0:
            raise OSError(f"AOA keyboard send failed: {rc}")

    def send_mouse(self, report: bytes):
        """4 バイトのマウス HID レポートを EP0 経由で送信する。"""
        rc = self._ctrl(0x40, AOA_REQ_SEND_HID_EVENT, HID_ID_MOUSE, 0, report)
        if rc < 0:
            raise OSError(f"AOA mouse send failed: {rc}")

    def read_video_chunk(self, size: int = 16384, timeout_ms: int = 500) -> bytes:
        """Bulk IN エンドポイントから H.264 バイトストリームを 1 チャンク読み取る。"""
        if not self._handle:
            raise OSError("AOA デバイス未接続")
        buf = (ctypes.c_ubyte * size)()
        transferred = ctypes.c_int(0)
        rc = self._lib.libusb_bulk_transfer(
            self._handle, self.bulk_in_ep, buf, size, ctypes.byref(transferred), timeout_ms
        )
        if transferred.value > 0:
            return bytes(buf[: transferred.value])
        if rc == 0 or rc == LIBUSB_ERROR_TIMEOUT:
            return b""
        raise OSError(f"AOA bulk read failed: {rc}")

    def send_keyframe_request(self, timeout_ms: int = 200) -> bool:
        """Bulk OUT エンドポイントへ b'K' (1 バイト) を送ってキーフレームを要求する。"""
        if not self._handle:
            return False
        data = (ctypes.c_ubyte * 1)(ord("K"))
        transferred = ctypes.c_int(0)
        rc = self._lib.libusb_bulk_transfer(
            self._handle, self.bulk_out_ep, data, 1, ctypes.byref(transferred), timeout_ms
        )
        return rc == 0 and transferred.value == 1

    def send_host_resolution(self, width: int, height: int, timeout_ms: int = 200) -> bool:
        """Bulk OUT エンドポイントへホスト解像度通知 ('R<W>x<H>\n') を送信する。"""
        if not self._handle or width <= 0 or height <= 0:
            return False
        payload = f"R{width}x{height}\n".encode("ascii")
        data = (ctypes.c_ubyte * len(payload))(*payload)
        transferred = ctypes.c_int(0)
        rc = self._lib.libusb_bulk_transfer(
            self._handle,
            self.bulk_out_ep,
            data,
            len(payload),
            ctypes.byref(transferred),
            timeout_ms,
        )
        return rc == 0 and transferred.value == len(payload)

    def close(self):
        """登録済み HID を解除し、Interface をリリースして USB ハンドルを閉じる。"""
        if self._handle:
            if self.hid_ready:
                try:
                    self._ctrl(0x40, AOA_REQ_UNREGISTER_HID, HID_ID_KEYBOARD, 0)
                    self._ctrl(0x40, AOA_REQ_UNREGISTER_HID, HID_ID_MOUSE, 0)
                except OSError:
                    pass
                self.hid_ready = False
            if self._claimed:
                self._lib.libusb_release_interface(self._handle, 0)
                self._claimed = False
            self._lib.libusb_close(self._handle)
            self._handle = None
            self.device_label = ""

    def shutdown(self):
        """close 後に libusb コンテキストを解放する。"""
        self.close()
        if self._ctx:
            self._lib.libusb_exit(self._ctx)
            self._ctx = None


def parse_resolution_arg(text: str) -> tuple[int, int] | None:
    """'3840x2400' のような解像度文字列を (width, height) にパースする。"""
    m = re.fullmatch(r"\s*(\d{3,5})\s*[xX]\s*(\d{3,5})\s*", text or "")
    if not m:
        return None
    w, h = int(m.group(1)), int(m.group(2))
    if w < 320 or h < 240:
        return None
    return (w, h)


def detect_drm_resolution(drm_root: str = "/sys/class/drm") -> tuple[int, int] | None:
    """/sys/class/drm 配下の接続中コネクタからネイティブ解像度 (W, H) を自動取得する。"""
    pattern = os.path.join(drm_root, "card*-*")
    for conn_dir in sorted(glob.glob(pattern)):
        status_path = os.path.join(conn_dir, "status")
        modes_path = os.path.join(conn_dir, "modes")
        try:
            with open(status_path, "r", encoding="utf-8") as sf:
                if sf.read().strip() != "connected":
                    continue
            with open(modes_path, "r", encoding="utf-8") as mf:
                for line in mf:
                    res = parse_resolution_arg(line.strip())
                    if res is not None:
                        return res
        except OSError:
            continue
    return None


def _stop_player(proc):
    """mpv プロセスを stdin クローズ → terminate → wait の順で正常終了させる。"""
    if proc is None:
        return
    try:
        proc.stdin.close()
    except OSError:
        pass
    if proc.poll() is None:
        proc.terminate()
    try:
        proc.wait(timeout=2.0)
    except subprocess.TimeoutExpired:
        proc.kill()
        try:
            proc.wait(timeout=1.0)
        except subprocess.TimeoutExpired:
            pass


def run_video_loop(
    transport,
    video_cmd: list[str],
    stop_event: threading.Event,
    disconnect_event: threading.Event,
    idle_timeout: float = 2.5,
    read_size: int = 16384,
    read_timeout_ms: int = 500,
    popen_fn=subprocess.Popen,
    monotonic_fn=time.monotonic,
    host_resolution: tuple[int, int] | None = None,
):
    """Bulk IN の H.264 ストリームを mpv の stdin へ流し込む映像ループ。"""
    if host_resolution is not None and hasattr(transport, "send_host_resolution"):
        try:
            transport.send_host_resolution(host_resolution[0], host_resolution[1])
        except Exception:  # noqa: BLE001
            pass
    try:
        transport.send_keyframe_request()
    except Exception:  # noqa: BLE001
        pass
    proc = None
    last_data_at = 0.0
    try:
        while not stop_event.is_set() and not disconnect_event.is_set():
            try:
                chunk = transport.read_video_chunk(size=read_size, timeout_ms=read_timeout_ms)
            except OSError as exc:
                LOG.warning("AOA bulk read error: %s", exc)
                disconnect_event.set()
                break
            if chunk:
                last_data_at = monotonic_fn()
                if proc is None or proc.poll() is not None:
                    _stop_player(proc)
                    proc = popen_fn(video_cmd, stdin=subprocess.PIPE)
                    LOG.info("映像プレーヤーを起動しました (pid=%s)", proc.pid)
                    if host_resolution is not None and hasattr(transport, "send_host_resolution"):
                        try:
                            transport.send_host_resolution(host_resolution[0], host_resolution[1])
                        except Exception:  # noqa: BLE001
                            pass
                    try:
                        transport.send_keyframe_request()
                    except Exception:  # noqa: BLE001
                        pass
                try:
                    proc.stdin.write(chunk)
                    proc.stdin.flush()
                except (BrokenPipeError, OSError):
                    _stop_player(proc)
                    proc = None
            else:
                if proc is not None and (monotonic_fn() - last_data_at) >= idle_timeout:
                    LOG.info(
                        "映像ストリーム停止検知 (idle %.1f 秒): プレーヤーを正常終了します",
                        monotonic_fn() - last_data_at,
                    )
                    _stop_player(proc)
                    proc = None
    finally:
        _stop_player(proc)


def parse_args() -> argparse.Namespace:
    """コマンドライン引数を解析する。"""
    ap = argparse.ArgumentParser(description="USB AOA v2 統合サーバー (映像 + 有線 HID)")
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
        "--idle-timeout",
        type=float,
        default=2.5,
        help="映像ストリーム停止とみなす無通信秒数 (デフォルト 2.5)",
    )
    ap.add_argument(
        "--video-cmd",
        default=DEFAULT_VIDEO_CMD,
        help="映像ビューアコマンド (stdin '-' 読込, デフォルト mpv 低遅延設定)",
    )
    ap.add_argument(
        "--no-video",
        action="store_true",
        help="映像転送を無効化し HID のみ動作させる (デバッグ用)",
    )
    ap.add_argument(
        "--resolution",
        default="",
        help="Android へ通知するホスト解像度 WxH (未指定時は /sys/class/drm から自動検出)",
    )
    ap.add_argument(
        "--probe",
        action="store_true",
        help="AOA モード切替＆検出のみ実行して終了",
    )
    return ap.parse_args()


def serve_forever(args):
    """AOA デバイスを監視し、検出したら映像ループと HID セッションを並行実行する。"""
    stop_event = threading.Event()

    def handler(signum, frame):  # noqa: ARG001
        stop_event.set()

    signal.signal(signal.SIGINT, handler)
    signal.signal(signal.SIGTERM, handler)
    escape_codes = {int(k) for k in args.escape_keys.split(",")}
    video_cmd_list = shlex.split(args.video_cmd)
    host_resolution = (
        parse_resolution_arg(args.resolution) if args.resolution else detect_drm_resolution()
    )
    if host_resolution is not None:
        LOG.info("ホスト解像度を検出: %dx%d", host_resolution[0], host_resolution[1])
    transport = AoaLapdockTransport()
    LOG.info("Waiting for USB AOA v2 Android device...")
    try:
        while not stop_event.is_set():
            if not transport.probe_and_open():
                time.sleep(args.poll_interval)
                continue
            LOG.info("AOA デバイス接続: %s", transport.device_label)
            disconnect_event = threading.Event()
            video_thread = None
            if not args.no_video:
                video_thread = threading.Thread(
                    target=run_video_loop,
                    args=(
                        transport,
                        video_cmd_list,
                        stop_event,
                        disconnect_event,
                        args.idle_timeout,
                    ),
                    kwargs={"host_resolution": host_resolution},
                    daemon=True,
                )
                video_thread.start()
            keyboards, pointers = discover_input_devices()

            def _rescan_new(exclude_paths):
                k, p = discover_input_devices(exclude_paths=exclude_paths)
                return k + p

            try:
                if transport.hid_ready:
                    forward_aoa_session(
                        transport,
                        keyboards + pointers,
                        escape_codes,
                        mouse_scale=args.mouse_scale,
                        trackpoint_scale=args.trackpoint_scale,
                        rescan_fn=_rescan_new,
                        stop_check=lambda: stop_event.is_set() or disconnect_event.is_set(),
                    )
                else:
                    LOG.info("AOA HID unavailable on this device; running Bulk video only.")
                    while not stop_event.is_set() and not disconnect_event.is_set():
                        time.sleep(0.5)
            finally:
                disconnect_event.set()
                if video_thread is not None:
                    video_thread.join(timeout=3.0)
                transport.close()
                LOG.info("AOA セッション終了; 再接続を待機します...")
    finally:
        transport.shutdown()


def main():
    logging.basicConfig(
        level=logging.INFO,
        format="[%(asctime)s] [lapdock-aoa] %(message)s",
    )
    args = parse_args()
    if args.probe:
        transport = AoaLapdockTransport()
        try:
            if transport.probe_and_open():
                print(f"OK: {transport.device_label}")
            else:
                print("NO AOA DEVICE FOUND")
                raise SystemExit(1)
        finally:
            transport.shutdown()
        return
    serve_forever(args)


if __name__ == "__main__":
    main()