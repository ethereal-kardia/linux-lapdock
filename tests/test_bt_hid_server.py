"""bt_hid_server モジュールの単体テスト (dbus/evdev 非依存)。"""

import os
import socket
import types
import unittest

import bt_hid_server


class FakeInputDevice:
    """pipe ベースのフェイク evdev デバイス。"""

    def __init__(self, event_batches, path="/dev/input/event0", name="Fake Device", unplug_after=False):
        self._r, self._w = os.pipe()
        self.fd = self._r
        self.path = path
        self.name = name
        self._batches = list(event_batches)
        self._unplug_after = unplug_after
        self.grab_history = []
        self.closed = False
        if self._batches or self._unplug_after:
            os.write(self._w, b"1")

    def grab(self):
        self.grab_history.append(True)

    def ungrab(self):
        self.grab_history.append(False)

    def read(self):
        os.read(self._r, 1)
        if not self._batches:
            if self._unplug_after:
                raise OSError(19, "No such device")
            return []
        batch = self._batches.pop(0)
        if self._batches or self._unplug_after:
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

    def test_hotplug_add_and_remove_naga_mouse(self):
        """セッション中に 2.4GHz USB マウス (Naga V2) を後から挿して入力し、抜去しても落ちない。"""
        import threading
        import time

        intr_srv, intr_cli = socket.socketpair()
        ctrl_srv, ctrl_cli = socket.socketpair()
        intr_cli.settimeout(1.0)
        ctrl_cli.settimeout(1.0)

        # 初期デバイスは空（後から Naga V2 が挿さる想定）
        naga_dev = FakeInputDevice(
            [
                # BTN_SIDE(275) 押下 + KP1(79) 押下 のあと ENODEV で抜去される
                [
                    _ev(bt_hid_server.EV_KEY, 275, 1),
                    _ev(bt_hid_server.EV_KEY, 79, 1),
                ],
            ],
            path="/dev/input/event99",
            name="Razer Naga V2 HyperSpeed",
            unplug_after=True,
        )
        added_once = False

        def fake_rescan(excluded):
            nonlocal added_once
            if not added_once and "/dev/input/event99" not in excluded:
                added_once = True
                return [naga_dev]
            return []

        def peer_ctrl():
            time.sleep(0.15)
            ctrl_cli.send(b"\x15")  # VIRTUAL_CABLE_UNPLUG で終了

        t = threading.Thread(target=peer_ctrl)
        t.start()
        try:
            bt_hid_server.forward_session(
                intr_srv,
                [],
                escape_codes={97, 1},
                c_ctrl=ctrl_srv,
                mouse_scale=1.0,
                rescan_fn=fake_rescan,
                rescan_interval=0.02,
            )
        finally:
            t.join(timeout=2.0)
            intr_srv.close()
            ctrl_srv.close()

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

        # ホットプラグ追加された Naga V2 の BTN_SIDE (0x08) と KP1 (0x59) が送信されること
        self.assertIn(bytes([0xA1, 0x02, 0x08, 0, 0, 0]), received)
        self.assertIn(bytes([0xA1, 0x01, 0x00, 0x00, 0x59, 0, 0, 0, 0, 0]), received)
        # 抜去 (ENODEV) 時に安全にクローズされていること
        self.assertTrue(naga_dev.closed)
        self.assertIn(True, naga_dev.grab_history)


class TestTouchpadTranslator(unittest.TestCase):
    """TouchpadTranslator の移動・スクロール・タップクリック変換テスト。"""

    def test_one_finger_move(self):
        t = bt_hid_server.TouchpadTranslator()
        t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_X, 100, now=0.0)
        # delta 30 * 0.35 = 10.5 -> dx=10, 残差 0.5
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_X, 130, now=0.01)
        self.assertEqual((dx, dy, wheel, tap), (10, 0, 0, None))
        # 残差 0.5 + delta 2*0.35=0.7 -> 1.2 -> dx=1 (小数残差蓄積)
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_X, 132, now=0.02)
        self.assertEqual((dx, dy, wheel, tap), (1, 0, 0, None))
        # Y 軸も同様に移動量へ変換
        t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_Y, 200, now=0.03)
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_Y, 240, now=0.04)
        self.assertEqual((dx, dy, wheel, tap), (0, 14, 0, None))

    def test_two_finger_scroll(self):
        t = bt_hid_server.TouchpadTranslator(scroll_step=45.0)
        t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOOL_DOUBLETAP, 1, now=0.0)
        t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_Y, 100, now=0.01)
        # delta 90 / 45 = 2.0 -> wheel=2
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_Y, 190, now=0.02)
        self.assertEqual((dx, dy, wheel, tap), (0, 0, 2, None))
        # 2本指でも X 移動はポインタ変換されない
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_ABS, bt_hid_server.ABS_X, 300, now=0.03)
        self.assertEqual((dx, dy, wheel, tap), (0, 0, 0, None))

    def test_one_finger_tap_left_click(self):
        t = bt_hid_server.TouchpadTranslator()
        t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOUCH, 1, now=0.0)
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOUCH, 0, now=0.1)
        self.assertEqual((dx, dy, wheel, tap), (0, 0, 0, bt_hid_server.BTN_LEFT))

    def test_two_finger_tap_right_click(self):
        t = bt_hid_server.TouchpadTranslator()
        t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOOL_DOUBLETAP, 1, now=0.0)
        t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOUCH, 1, now=0.0)
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOUCH, 0, now=0.1)
        self.assertEqual((dx, dy, wheel, tap), (0, 0, 0, bt_hid_server.BTN_RIGHT))

    def test_long_press_no_tap(self):
        t = bt_hid_server.TouchpadTranslator()
        t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOUCH, 1, now=0.0)
        # tap_max_sec (0.22) を超えたリリースではクリックしない
        dx, dy, wheel, tap = t.handle_event(bt_hid_server.EV_KEY, bt_hid_server.BTN_TOUCH, 0, now=0.5)
        self.assertEqual(tap, None)


if __name__ == "__main__":
    unittest.main()