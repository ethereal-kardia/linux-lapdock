import io
import os
import sys
import threading
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import aoa_lapdock_server as mod  # noqa: E402


class _FakePipeProc:
    def __init__(self, cmd, stdin=None):
        self.cmd = cmd
        self.stdin = io.BytesIO()
        self.pid = 4242
        self.terminated = False
        self.killed = False
        self._rc = None

    def poll(self):
        return self._rc

    def terminate(self):
        self.terminated = True
        self._rc = 0

    def kill(self):
        self.killed = True
        self._rc = -9

    def wait(self, timeout=None):
        if self._rc is None:
            self._rc = 0
        return self._rc


class _FakeTransport:
    def __init__(self, chunks):
        self._chunks = list(chunks)
        self.keyframe_requests = 0

    def send_keyframe_request(self, timeout_ms=200):
        self.keyframe_requests += 1
        return True

    def read_video_chunk(self, size=16384, timeout_ms=500):
        if not self._chunks:
            raise OSError("EOF")
        item = self._chunks.pop(0)
        if isinstance(item, BaseException):
            raise item
        return item


class TestAoaLapdockVideoLoop(unittest.TestCase):
    def test_starts_player_on_first_chunk_and_pipes_bytes(self):
        transport = _FakeTransport([b"", b"\x00\x00\x00\x01sps", b"\x00\x00\x00\x01idr"])
        created = []
        captured = []

        def fake_popen(cmd, stdin=None):
            p = _FakePipeProc(cmd, stdin=stdin)
            orig_close = p.stdin.close

            def record_close():
                captured.append(p.stdin.getvalue())
                orig_close()

            p.stdin.close = record_close
            created.append(p)
            return p

        stop_ev = threading.Event()
        disc_ev = threading.Event()
        mod.run_video_loop(
            transport,
            ["mpv", "-"],
            stop_ev,
            disc_ev,
            idle_timeout=2.5,
            popen_fn=fake_popen,
        )

        self.assertTrue(disc_ev.is_set())
        self.assertEqual(len(created), 1)
        self.assertEqual(captured[0], b"\x00\x00\x00\x01sps\x00\x00\x00\x01idr")
        # 開始時1回 + mpv起動時1回
        self.assertEqual(transport.keyframe_requests, 2)
        self.assertTrue(created[0].terminated)

    def test_idle_timeout_stops_player_without_disconnect(self):
        now = [10.0]

        def fake_monotonic():
            return now[0]

        class _TimeSteppingTransport(_FakeTransport):
            def read_video_chunk(self, size=16384, timeout_ms=500):
                val = super().read_video_chunk(size=size, timeout_ms=timeout_ms)
                if val == b"":
                    now[0] += 1.5
                return val

        transport = _TimeSteppingTransport(
            [b"\x00\x00\x00\x01frame1", b"", b"", OSError("usb unplugged")]
        )
        created = []

        def fake_popen(cmd, stdin=None):
            p = _FakePipeProc(cmd, stdin=stdin)
            created.append(p)
            return p

        stop_ev = threading.Event()
        disc_ev = threading.Event()
        mod.run_video_loop(
            transport,
            ["mpv", "-"],
            stop_ev,
            disc_ev,
            idle_timeout=2.5,
            popen_fn=fake_popen,
            monotonic_fn=fake_monotonic,
        )

        self.assertEqual(len(created), 1)
        self.assertTrue(created[0].terminated)
        self.assertTrue(disc_ev.is_set())

    def test_constants_and_default_video_cmd(self):
        self.assertEqual(mod.AOA_VID, 0x18D1)
        self.assertIn(0x2D00, mod.AOA_PIDS)
        self.assertIn(0x2D01, mod.AOA_PIDS)
        self.assertEqual(len(mod.AOA_STRINGS), 6)
        self.assertTrue(mod.AOA_STRINGS[0].startswith(b"Ethereal"))
        self.assertTrue(mod.AOA_STRINGS[1].startswith(b"EtherealLapdock"))
        self.assertTrue(mod.DEFAULT_VIDEO_CMD.endswith(" -"))

    def test_detect_drm_resolution_and_notify(self):
        import tempfile

        with tempfile.TemporaryDirectory() as tmp:
            conn = os.path.join(tmp, "card1-eDP-1")
            os.makedirs(conn)
            with open(os.path.join(conn, "status"), "w", encoding="utf-8") as f:
                f.write("connected\n")
            with open(os.path.join(conn, "modes"), "w", encoding="utf-8") as f:
                f.write("3840x2400\n1920x1200\n")
            self.assertEqual(mod.detect_drm_resolution(tmp), (3840, 2400))

        notified = []

        class _ResTransport(_FakeTransport):
            def send_host_resolution(self, width, height, timeout_ms=200):
                notified.append((width, height))
                return True

        transport = _ResTransport([b"\x00\x00\x00\x01sps"])
        stop_ev = threading.Event()
        disc_ev = threading.Event()
        mod.run_video_loop(
            transport,
            ["mpv", "-"],
            stop_ev,
            disc_ev,
            popen_fn=lambda cmd, stdin=None: _FakePipeProc(cmd, stdin=stdin),
            host_resolution=(3840, 2400),
        )
        self.assertEqual(notified, [(3840, 2400), (3840, 2400)])


if __name__ == "__main__":
    unittest.main()