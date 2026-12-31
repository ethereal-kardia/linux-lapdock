import os
import unittest
from types import SimpleNamespace

import aoa_hid_server
from bt_hid_server import EV_KEY, EV_REL, EV_SYN, REL_X, REL_Y


class _FakePipeDevice:
    def __init__(self, name: str, path: str, event_batches):
        self.name = name
        self.path = path
        self._batches = list(event_batches)
        self._r, self._w = os.pipe()
        os.write(self._w, b"1")
        self.grabbed = False

    @property
    def fd(self):
        return self._r

    def grab(self):
        self.grabbed = True

    def ungrab(self):
        self.grabbed = False

    def read(self):
        if self._batches:
            batch = self._batches.pop(0)
            if not self._batches:
                os.read(self._r, 1)
            return batch
        raise OSError("EOF")

    def close(self):
        for fd in (self._r, self._w):
            try:
                os.close(fd)
            except OSError:
                pass


class _FakeTransport:
    def __init__(self):
        self.keyboard_reports = []
        self.mouse_reports = []

    def send_keyboard(self, report: bytes):
        self.keyboard_reports.append(report)

    def send_mouse(self, report: bytes):
        self.mouse_reports.append(report)


class TestAoaHidServer(unittest.TestCase):
    def test_keyboard_skips_repeat_and_sends_8_byte_reports(self):
        events = [
            SimpleNamespace(type=EV_KEY, code=30, value=1),  # A down
            SimpleNamespace(type=EV_KEY, code=30, value=2),  # A repeat (skip)
            SimpleNamespace(type=EV_KEY, code=30, value=0),  # A up
        ]
        dev = _FakePipeDevice("AT Keyboard", "/dev/input/event3", [events])
        tr = _FakeTransport()
        ticks = [0]

        def stop_after_one():
            ticks[0] += 1
            return ticks[0] > 2

        aoa_hid_server.forward_aoa_session(
            tr, [dev], escape_codes={97, 1}, stop_check=stop_after_one
        )
        self.assertEqual(len(tr.keyboard_reports), 2)
        self.assertTrue(all(len(r) == 8 for r in tr.keyboard_reports))
        self.assertEqual(tr.keyboard_reports[0][2], 0x04)  # HID A
        self.assertEqual(tr.keyboard_reports[1][2], 0x00)  # Released

    def test_trackpoint_boost_sends_4_byte_mouse_report(self):
        events = [
            SimpleNamespace(type=EV_REL, code=REL_X, value=4),
            SimpleNamespace(type=EV_REL, code=REL_Y, value=-2),
            SimpleNamespace(type=EV_SYN, code=0, value=0),
        ]
        dev = _FakePipeDevice("TPPS/2 Elan TrackPoint", "/dev/input/event7", [events])
        tr = _FakeTransport()
        ticks = [0]

        def stop_after_one():
            ticks[0] += 1
            return ticks[0] > 2

        aoa_hid_server.forward_aoa_session(
            tr,
            [dev],
            escape_codes={97, 1},
            mouse_scale=1.0,
            trackpoint_scale=2.5,
            stop_check=stop_after_one,
        )
        self.assertEqual(len(tr.mouse_reports), 1)
        self.assertEqual(len(tr.mouse_reports[0]), 4)
        # dx = round(4 * 2.5) = 10, dy = round(-2 * 2.5) = -5 (0xFB)
        self.assertEqual(tr.mouse_reports[0], bytes([0x00, 10, (-5) & 0xFF, 0x00]))


if __name__ == "__main__":
    unittest.main()