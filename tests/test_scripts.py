"""usb_video_watcher.sh と install.sh の動作・バリデーション検証テスト。"""

import os
import subprocess
import tempfile
import unittest

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WATCHER = os.path.join(REPO_ROOT, "usb_video_watcher.sh")
INSTALLER = os.path.join(REPO_ROOT, "install.sh")


class TestWatcherScript(unittest.TestCase):
    """usb_video_watcher.sh の --check と設定バリデーションを検証する。"""

    def test_check_mode_succeeds(self):
        res = subprocess.run(
            [WATCHER, "--check"],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("VIDEO_URL_TEMPLATE=", res.stdout)
        self.assertIn("チェック完了", res.stdout)

    def test_invalid_poll_interval_fails(self):
        with tempfile.NamedTemporaryFile("w", suffix=".conf", delete=False) as tf:
            tf.write('POLL_INTERVAL="0"\n')
            conf_path = tf.name
        try:
            res = subprocess.run(
                [WATCHER, "-c", conf_path, "--check"],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("POLL_INTERVAL", res.stderr)
        finally:
            os.unlink(conf_path)

    def test_missing_host_placeholder_fails(self):
        with tempfile.NamedTemporaryFile("w", suffix=".conf", delete=False) as tf:
            tf.write('VIDEO_URL_TEMPLATE="http://192.168.42.129:8080/stream"\n')
            conf_path = tf.name
        try:
            res = subprocess.run(
                [WATCHER, "-c", conf_path, "--check"],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("{HOST}", res.stderr)
        finally:
            os.unlink(conf_path)


class TestInstallScript(unittest.TestCase):
    """install.sh の --dry-run / --uninstall --dry-run を検証する。"""

    def test_dry_run_install(self):
        res = subprocess.run(
            [INSTALLER, "--dry-run"],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("bluetoothd -P input", res.stdout)
        self.assertIn('Environment="BT_DEVICE_NAME=Linux Lapdock"', res.stdout)
        self.assertIn("linux-lapdock-hid.service", res.stdout)
        self.assertIn("linux-lapdock-video.service", res.stdout)

    def test_dry_run_headless_install(self):
        res = subprocess.run(
            [INSTALLER, "--headless", "--dry-run"],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("20-lapdock-usb.network", res.stdout)
        self.assertIn("UseRoutes=no", res.stdout)

    def test_dry_run_uninstall(self):
        res = subprocess.run(
            [INSTALLER, "--uninstall", "--dry-run"],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertIn("/etc/lapdock.conf is kept", res.stdout)
        self.assertIn("Uninstall complete.", res.stdout)


if __name__ == "__main__":
    unittest.main()