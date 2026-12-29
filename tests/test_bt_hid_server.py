"""bt_hid_server モジュールの単体テスト (dbus/evdev 非依存)。"""

import os
import socket
import types
import unittest

import bt_hid_server


class FakeInputDevice:
    """pipe ベースのフェイク evdev デバイス。"""

    def __init__(self, event_batches):
        self._r, self._w = os.pipe()
        self.fd = self._r
        self._batches = list(event_batches)
        self.grab_history = []
        self.closed = False
        if self._batches:
            os.write(self._w, b"1")

    def grab(self):
        self.grab_history.append(True)

    def ungrab(self):
        self.grab_history.append(False)

    def read(self):
        os.read(self._r, 1)
        batch = self._batches.pop(0) if self._batches else []
        if self._batches:
            os.write(self._w, b"1")
        return batch

    def close(self):
        if not self.closed:
            self.closed = True
            os.close(self._r)
            os.close(self._w)


def _ev(ev_type, code, value):
    return types.SimpleNamespace(type=ev_type, code=code, value=value)


class TestBtHidServerHelpers(unittest.TestCase):
    """scale_delta と handle_control_packet のテスト。"""

    def test_scale_delta(self):
        self.assertEqual(bt_hid_server.scale_delta(0, 2.0), 0)
        self.assertEqual(bt_hid_server.scale_delta(10, 1.5), 15)
        self.assertEqual(bt_hid_server.scale_delta(-10, 0.5), -5)
        self.assertEqual(bt_hid_server.scale_delta(1, 0.2), 1)
        self.assertEqual(bt_hid_server.scale_delta(-1, 0.2), -1)

    def test_handle_control_packet_empty_disconnects(self):
        s1, s2 = socket.socketpair()
        try:
            self.assertFalse(bt_hid_server.handle_control_packet(s1, b""))
        finally:
            s1.close()
            s2.close()

    def test_handle_control_packet_unplug_disconnects(self):
        s1, s2 = socket.socketpair()
        try:
            self.assertFalse(bt_hid_server.handle_control_packet(s1, b"\x15"))
        finally:
            s1.close()
            s2.close()

    def test_handle_control_packet_suspend_no_reply(self):
        s1, s2 = socket.socketpair()
        try:
            s2.settimeout(0.05)
            self.assertTrue(bt_hid_server.handle_control_packet(s1, b"\x13"))
            with self.assertRaises(socket.timeout):
                s2.recv(16)
        finally:
            s1.close()
            s2.close()

    def test_handle_control_packet_set_protocol_replies_success(self):
        s1, s2 = socket.socketpair()
        try:
            self.assertTrue(bt_hid_server.handle_control_packet(s1, b"\x71"))
            self.assertEqual(s2.recv(16), b"\x00")
        finally:
            s1.close()
            s2.close()


class TestForwardSession(unittest.TestCase):
    """forward_session のイベントループ・脱出トグル・制御チャネル統合テスト。"""

    def test_forward_key_escape_toggle_and_ctrl_unplug(self):
        intr_srv, intr_cli = socket.socketpair()
        ctrl_srv, ctrl_cli = socket.socketpair()
        intr_cli.settimeout(1.0)
        ctrl_cli.settimeout(1.0)

        # バッチ1: KEY_A(30) 押下 → リモートへ送信
        # バッチ2: RightCtrl(97)+Esc(1) 押下 → LOCAL へトグル + リセット送信
        # バッチ3: LOCAL 中の KEY_B(48) 押下 → 無視される
        batches = [
            [_ev(bt_hid_server.EV_KEY, 30, 1)],
            [
                _ev(bt_hid_server.EV_KEY, 97, 1),
                _ev(bt_hid_server.EV_KEY, 1, 1),
            ],
            [_ev(bt_hid_server.EV_KEY, 48, 1)],
        ]
        dev = FakeInputDevice(batches)

        # 制御チャネルへ SET_PROTOCOL (0x71) のあとに UNPLUG (0x15) を送る
        # イベント処理後に切断されるようスレッドではなく順次応答後に切断
        import threading
        import time

        def peer_ctrl():
            time.sleep(0.05)
            ctrl_cli.send(b"\x71")
            resp = ctrl_cli.recv(16)
            self.assertEqual(resp, b"\x00")
            time.sleep(0.05)
            ctrl_cli.send(b"\x15")

        t = threading.Thread(target=peer_ctrl)
        t.start()
        try:
            bt_hid_server.forward_session(
                intr_srv,
                [dev],
                escape_codes={97, 1},
                c_ctrl=ctrl_srv,
                mouse_scale=1.0,
            )
        finally:
            t.join(timeout=2.0)
            intr_srv.close()
            ctrl_srv.close()

        # 送信されたレポートを回収
        received = b""
        intr_cli.settimeout(0.1)
        while True:
            try:
                chunk = intr_cli.recv(1024)
                if not chunk:
                    break
                received += chunk
            except socket.timeout:
                break
        intr_cli.close()
        ctrl_cli.close()

        # 最低でも KEY_A(0x04) のレポートと脱出時リセットが含まれること
        self.assertIn(bytes([0xA1, 0x01, 0x00, 0x00, 0x04, 0, 0, 0, 0, 0]), received)
        # KEY_B(0x05) は LOCAL モード中なので送信されないこと
        self.assertNotIn(bytes([0xA1, 0x01, 0x00, 0x00, 0x05, 0, 0, 0, 0, 0]), received)
        # grab(True) -> escape(False) -> finally(False) かつ dev.close() 済み
        self.assertEqual(dev.grab_history[0], True)
        self.assertEqual(dev.grab_history[-1], False)
        self.assertTrue(dev.closed)


if __name__ == "__main__":
    unittest.main()