#!/usr/bin/env python3
"""常駐型 scrcpy + labwc 独立デスクトップ＆外部マウス自動紐付けサーバー。"""

from __future__ import annotations

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import re
import shlex
import signal
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Callable, Optional

_SCRCPY_UNIQUE_ID_RE = re.compile(r"virtual:com\.android\.shell,2000,scrcpy,(\d+)")
_SCRCPY_DISPLAY_ID_RE = re.compile(r'Display\s+(\d+)\s+name="scrcpy"')
_EVENTHUB_HEADER_RE = re.compile(r"^\s+\d+:\s+.+$")


def detect_drm_resolution(drm_root: Path = Path("/sys/class/drm")) -> tuple[int, int]:
    """DRM sysfs から接続中モニターの最大解像度 (width, height) を返す。"""
    best: Optional[tuple[int, int]] = None
    if not drm_root.exists():
        return (1920, 1080)
    for entry in sorted(drm_root.iterdir()):
        if not entry.is_dir() or "-" not in entry.name or not entry.name.startswith("card"):
            continue
        status_file = entry / "status"
        modes_file = entry / "modes"
        if not status_file.exists() or not modes_file.exists():
            continue
        try:
            if status_file.read_text(encoding="utf-8").strip().lower() != "connected":
                continue
            for line in modes_file.read_text(encoding="utf-8").splitlines():
                m = re.match(r"^\s*(\d+)x(\d+)", line)
                if not m:
                    continue
                w, h = int(m.group(1)), int(m.group(2))
                if w > 0 and h > 0 and (best is None or w * h > best[0] * best[1]):
                    best = (w, h)
        except OSError:
            continue
    return best if best is not None else (1920, 1080)


def parse_adb_devices(output: str) -> list[str]:
    """`adb devices` 出力から接続状態が `device` のシリアル一覧を返す。"""
    serials: list[str] = []
    for line in output.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("List of devices"):
            continue
        parts = stripped.split()
        if len(parts) >= 2 and parts[1] == "device":
            serials.append(parts[0])
    return serials


def parse_latest_scrcpy_unique_id(dumpsys_display: str) -> Optional[str]:
    """`dumpsys display` から末尾番号が最大の scrcpy 仮想ディスプレイ uniqueId を返す。"""
    best_num = -1
    best_id: Optional[str] = None
    for m in _SCRCPY_UNIQUE_ID_RE.finditer(dumpsys_display):
        num = int(m.group(1))
        if num > best_num:
            best_num = num
            best_id = m.group(0)
    return best_id


def parse_latest_scrcpy_display_id(dumpsys_containers: str) -> Optional[int]:
    """`dumpsys activity containers` から最大の scrcpy 仮想ディスプレイ ID を返す。"""
    best_id: Optional[int] = None
    for m in _SCRCPY_DISPLAY_ID_RE.finditer(dumpsys_containers):
        did = int(m.group(1))
        if best_id is None or did > best_id:
            best_id = did
    return best_id


def is_device_unpowered(dumpsys_battery: str) -> bool:
    """`dumpsys battery` で AC/USB/Wireless/Dock いずれも非給電 (false) なら True を返す。"""
    seen_any = False
    for line in dumpsys_battery.splitlines():
        stripped = line.strip()
        for prefix in ("AC powered:", "USB powered:", "Wireless powered:", "Dock powered:"):
            if stripped.startswith(prefix):
                seen_any = True
                val = stripped.split(":", 1)[1].strip().lower()
                if val == "true":
                    return False
    return seen_any


def find_connected_typec_power_role_paths(typec_root: Path = Path("/sys/class/typec")) -> list[Path]:
    """パートナー接続中の USB-C ポートの `power_role` sysfs パス一覧を返す。"""
    if not typec_root.exists():
        return []
    paths: list[Path] = []
    for entry in sorted(typec_root.iterdir()):
        if not entry.name.startswith("port") or "-" in entry.name:
            continue
        partner = typec_root / f"{entry.name}-partner"
        role_file = entry / "power_role"
        if partner.exists() and role_file.exists():
            paths.append(role_file)
    return paths


def _ensure_usb_power_source(
    adb_bin: str,
    serial: str,
    typec_root: Path = Path("/sys/class/typec"),
) -> bool:
    """接続端末が非給電なら USB-C ポートの power_role を source に書き戻して PD 再ネゴシエーションを試みる。"""
    batt_res = _run_cmd([adb_bin, "-s", serial, "shell", "dumpsys", "battery"], timeout=8.0)
    if batt_res.returncode != 0 or not is_device_unpowered(batt_res.stdout):
        return False
    triggered = False
    for role_path in find_connected_typec_power_role_paths(typec_root):
        try:
            role_path.write_text("source\n", encoding="utf-8")
            print(f"[scrcpy-lapdock] Detected unpowered device; requested PD source on {role_path}", flush=True)
            triggered = True
        except OSError as exc:
            print(f"[scrcpy-lapdock] PD source recovery failed on {role_path}: {exc}", file=sys.stderr, flush=True)
    return triggered


def parse_external_mouse_descriptors(dumpsys_input: str) -> list[str]:
    """`dumpsys input` の EventHub セクションから外部マウス (scrcpy UHID 除く) の Descriptor を抽出する。"""
    descriptors: list[str] = []
    seen: set[str] = set()

    cur_classes = ""
    cur_descriptor = ""
    cur_location = ""
    in_block = False

    def flush() -> None:
        if not in_block:
            return
        tokens = {t.strip() for t in cur_classes.split("|") if t.strip()}
        if "CURSOR" in tokens and "EXTERNAL" in tokens:
            if cur_descriptor and not cur_location.startswith("scrcpy:"):
                if cur_descriptor not in seen:
                    seen.add(cur_descriptor)
                    descriptors.append(cur_descriptor)

    for line in dumpsys_input.splitlines():
        if _EVENTHUB_HEADER_RE.match(line):
            flush()
            in_block = True
            cur_classes = ""
            cur_descriptor = ""
            cur_location = ""
            continue
        if not in_block:
            continue
        stripped = line.strip()
        if not stripped or (line and not line[0].isspace()):
            flush()
            in_block = False
            continue
        if stripped.startswith("Classes:"):
            cur_classes = stripped.split(":", 1)[1].strip()
        elif stripped.startswith("Descriptor:"):
            cur_descriptor = stripped.split(":", 1)[1].strip()
        elif stripped.startswith("Location:"):
            cur_location = stripped.split(":", 1)[1].strip()
    flush()
    return descriptors


_NATURAL_SCROLL_RE = re.compile(
    r"(<naturalScroll>\s*)(yes|no|true|false|1|0)(\s*</naturalScroll>)",
    re.IGNORECASE,
)


def read_labwc_natural_scroll(rc_xml_text: str) -> bool:
    """labwc rc.xml の <naturalScroll> 設定値を真偽値で返す。"""
    m = _NATURAL_SCROLL_RE.search(rc_xml_text)
    if not m:
        return False
    return m.group(2).strip().lower() in ("yes", "true", "1")


def update_labwc_natural_scroll(rc_xml_text: str, enabled: bool) -> str:
    """labwc rc.xml の <naturalScroll> を yes/no に更新した XML 文字列を返す。"""
    val = "yes" if enabled else "no"
    if _NATURAL_SCROLL_RE.search(rc_xml_text):
        return _NATURAL_SCROLL_RE.sub(rf"\g<1>{val}\g<3>", rc_xml_text, count=1)
    touchpad_open = re.search(r'<device\s+category="touchpad"\s*>', rc_xml_text)
    if touchpad_open:
        pos = touchpad_open.end()
        return rc_xml_text[:pos] + f"\n      <naturalScroll>{val}</naturalScroll>" + rc_xml_text[pos:]
    block = (
        "  <libinput>\n"
        '    <device category="touchpad">\n'
        f"      <naturalScroll>{val}</naturalScroll>\n"
        "    </device>\n"
        "  </libinput>\n"
    )
    if "</labwc_config>" in rc_xml_text:
        return rc_xml_text.replace("</labwc_config>", block + "</labwc_config>", 1)
    return rc_xml_text + "\n" + block


def apply_labwc_natural_scroll(
    rc_xml_path: Path,
    enabled: bool,
    labwc_proc: Optional[subprocess.Popen[bytes]] = None,
) -> bool:
    """rc.xml を更新し、稼働中の labwc へ SIGHUP を送って無停止反映する。"""
    try:
        current = rc_xml_path.read_text(encoding="utf-8") if rc_xml_path.exists() else "<labwc_config>\n</labwc_config>\n"
        updated = update_labwc_natural_scroll(current, enabled)
        rc_xml_path.parent.mkdir(parents=True, exist_ok=True)
        rc_xml_path.write_text(updated, encoding="utf-8")
        if labwc_proc is not None and labwc_proc.poll() is None:
            labwc_proc.send_signal(signal.SIGHUP)
        print(f"[scrcpy-lapdock] Updated naturalScroll={'yes' if enabled else 'no'} in {rc_xml_path}", flush=True)
        return True
    except OSError as exc:
        print(f"[scrcpy-lapdock] Failed to update naturalScroll: {exc}", file=sys.stderr, flush=True)
        return False


def start_host_settings_server(
    port: int,
    rc_xml_path: Path,
    active_proc_ref: list[Optional[subprocess.Popen[bytes]]],
) -> Optional[ThreadingHTTPServer]:
    """Android 側から adb reverse 経由でホスト設定（naturalScroll）を切り替える極小 HTTP サーバー。"""
    if port <= 0:
        return None
    lock = threading.Lock()

    class HostSettingsHandler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: object) -> None:
            return

        def _send_json(self, code: int, payload: dict[str, object]) -> None:
            body = json.dumps(payload).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self) -> None:
            if self.path.split("?", 1)[0] != "/host/settings":
                self._send_json(404, {"ok": False, "error": "not found"})
                return
            with lock:
                text = rc_xml_path.read_text(encoding="utf-8") if rc_xml_path.exists() else ""
                enabled = read_labwc_natural_scroll(text)
            self._send_json(200, {"ok": True, "naturalScroll": enabled})

        def do_POST(self) -> None:
            if self.path.split("?", 1)[0] != "/host/settings":
                self._send_json(404, {"ok": False, "error": "not found"})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                raw = self.rfile.read(max(0, min(length, 4096))).decode("utf-8")
                data = json.loads(raw) if raw else {}
            except Exception:
                self._send_json(400, {"ok": False, "error": "invalid json"})
                return
            if "naturalScroll" not in data or not isinstance(data["naturalScroll"], bool):
                self._send_json(400, {"ok": False, "error": "naturalScroll boolean required"})
                return
            enabled = bool(data["naturalScroll"])
            with lock:
                ok = apply_labwc_natural_scroll(rc_xml_path, enabled, active_proc_ref[0])
            self._send_json(200 if ok else 500, {"ok": ok, "naturalScroll": enabled})

    try:
        server = ThreadingHTTPServer(("127.0.0.1", port), HostSettingsHandler)
    except OSError as exc:
        print(f"[scrcpy-lapdock] Host settings server bind failed on :{port}: {exc}", file=sys.stderr, flush=True)
        return None
    t = threading.Thread(target=server.serve_forever, daemon=True)
    t.start()
    print(f"[scrcpy-lapdock] Host settings API listening on 127.0.0.1:{port}", flush=True)
    return server


def build_labwc_command(
    scrcpy_bin: str,
    labwc_bin: str,
    labwc_config_dir: str,
    serial: str,
    width: int,
    height: int,
    dpi: int,
    bitrate: str,
    max_fps: int,
    keep_vd_system_decorations: bool = False,
) -> list[str]:
    """scrcpy 終了時に labwc も自動終了させる起動コマンドを構築する。"""
    scrcpy_args = [
        scrcpy_bin,
        "--serial",
        serial,
        f"--new-display={width}x{height}/{dpi}",
        "--display-ime-policy=local",
        "--fullscreen",
        "--no-audio",
        f"--video-bit-rate={bitrate}",
        f"--max-fps={max_fps}",
        "--mouse=uhid",
        "--keyboard=uhid",
        "--shortcut-mod=rsuper",
    ]
    if not keep_vd_system_decorations:
        scrcpy_args.append("--no-vd-system-decorations")
    scrcpy_cmd = " ".join(shlex.quote(a) for a in scrcpy_args)
    exit_cmd = f"{shlex.quote(labwc_bin)} -e"
    startup_cmd = f"sh -c {shlex.quote(f'{scrcpy_cmd}; {exit_cmd}')}"
    return [labwc_bin, "-C", labwc_config_dir, "-s", startup_cmd]


class InputAssociationSyncer:
    """外部マウス Descriptor と最新 scrcpy 仮想ディスプレイ uniqueId の紐付け差分を管理する。"""

    def __init__(self) -> None:
        self._bound: dict[str, str] = {}

    def reset(self) -> None:
        self._bound.clear()

    def sync_once(
        self,
        serial: str,
        dumpsys_display: str,
        dumpsys_input: str,
        bind_fn: Callable[[str, str], None],
    ) -> list[tuple[str, str]]:
        del serial
        unique_id = parse_latest_scrcpy_unique_id(dumpsys_display)
        if not unique_id:
            return []
        descriptors = parse_external_mouse_descriptors(dumpsys_input)
        applied: list[tuple[str, str]] = []
        for desc in descriptors:
            if self._bound.get(desc) == unique_id:
                continue
            bind_fn(desc, unique_id)
            self._bound[desc] = unique_id
            applied.append((desc, unique_id))
        return applied


def _run_cmd(args: list[str], timeout: float = 10.0) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        args,
        capture_output=True,
        text=True,
        timeout=timeout,
        check=False,
    )


def _default_adb_bin() -> str:
    bundled = Path("/usr/local/opt/scrcpy/adb")
    return str(bundled) if bundled.exists() else "adb"


def _parse_resolution_override(value: str) -> Optional[tuple[int, int]]:
    if not value:
        return None
    m = re.match(r"^\s*(\d+)x(\d+)\s*$", value)
    if not m:
        raise ValueError(f"Invalid --resolution format: {value!r} (expected WxH)")
    return (int(m.group(1)), int(m.group(2)))


def _assoc_worker(
    adb_bin: str,
    serial: str,
    poll_interval: float,
    stop_event: threading.Event,
    syncer: InputAssociationSyncer,
) -> None:
    def bind_fn(descriptor: str, unique_id: str) -> None:
        cmd = (
            "CLASSPATH=/data/local/tmp/input_assoc.dex "
            f"app_process / InputAssocHelper add-desc {shlex.quote(descriptor)} {shlex.quote(unique_id)}"
        )
        res = _run_cmd([adb_bin, "-s", serial, "shell", cmd], timeout=10.0)
        if res.returncode == 0:
            print(f"[scrcpy-lapdock] Bound external mouse {descriptor} -> {unique_id}", flush=True)
        else:
            print(
                f"[scrcpy-lapdock] Failed to bind {descriptor} -> {unique_id}: {res.stderr.strip()}",
                file=sys.stderr,
                flush=True,
            )

    configured_display_id: Optional[int] = None
    last_pd_check = 0.0
    last_overlay_check = 0.0
    while not stop_event.is_set():
        try:
            now = time.monotonic()
            if now - last_pd_check >= 30.0:
                _ensure_usb_power_source(adb_bin, serial)
                last_pd_check = now
            disp_res = _run_cmd([adb_bin, "-s", serial, "shell", "dumpsys", "display"], timeout=10.0)
            inp_res = _run_cmd([adb_bin, "-s", serial, "shell", "dumpsys", "input"], timeout=10.0)
            if disp_res.returncode == 0 and inp_res.returncode == 0:
                syncer.sync_once(serial, disp_res.stdout, inp_res.stdout, bind_fn)
            cont_res = _run_cmd([adb_bin, "-s", serial, "shell", "dumpsys", "activity", "containers"], timeout=10.0)
            if cont_res.returncode == 0:
                did = parse_latest_scrcpy_display_id(cont_res.stdout)
                need_configure = did is not None and did != configured_display_id
                need_overlay_restart = False
                if did is not None and not need_configure and now - last_overlay_check >= 10.0:
                    # DesktopOverlayService が死んでいたら (アプリ更新など) 自動で立ち直す
                    last_overlay_check = now
                    svc_res = _run_cmd(
                        [adb_bin, "-s", serial, "shell", "dumpsys", "activity", "services", "dev.ethereal.lapdock"],
                        timeout=8.0,
                    )
                    if svc_res.returncode != 0 or "DesktopOverlayService" not in svc_res.stdout:
                        need_overlay_restart = True
                        print(
                            f"[scrcpy-lapdock] DesktopOverlayService missing on display {did}; restarting",
                            flush=True,
                        )
                if need_configure or need_overlay_restart:
                    if need_configure:
                        _run_cmd(
                            [adb_bin, "-s", serial, "shell", "cmd", "window", "set-display-windowing-mode", "-d", str(did), "5"],
                            timeout=10.0,
                        )
                    _run_cmd(
                        [
                            adb_bin, "-s", serial, "shell", "am", "start-foreground-service",
                            "-n", "dev.ethereal.lapdock/.DesktopOverlayService",
                            "--ei", "display_id", str(did),
                        ],
                        timeout=10.0,
                    )
                    configured_display_id = did
                    print(f"[scrcpy-lapdock] Configured freeform + overlay for display {did}", flush=True)
        except Exception as exc:
            print(f"[scrcpy-lapdock] assoc sync warning: {exc}", file=sys.stderr, flush=True)
        stop_event.wait(poll_interval)


def _window_mgr_worker(
    adb_bin: str,
    serial: str,
    port: int,
    stop_event: threading.Event,
) -> None:
    """S24 FE 側で WindowMgrServer (com.android.shell) を常駐維持する。"""
    while not stop_event.is_set():
        proc: Optional[subprocess.Popen[str]] = None
        try:
            _run_cmd([adb_bin, "-s", serial, "shell", "pkill", "-f", "WindowMgrServer"], timeout=5.0)
            cmd = (
                "CLASSPATH=/data/local/tmp/window_mgr.dex "
                f"app_process / WindowMgrServer --port {int(port)}"
            )
            proc = subprocess.Popen(
                [adb_bin, "-s", serial, "shell", cmd],
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
            )
            print(f"[scrcpy-lapdock] Started WindowMgrServer on port {port}", flush=True)
            while not stop_event.is_set() and proc.poll() is None:
                stop_event.wait(1.0)
        except Exception as exc:
            print(f"[scrcpy-lapdock] window_mgr warning: {exc}", file=sys.stderr, flush=True)
        finally:
            if proc is not None and proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=3.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
        if not stop_event.is_set():
            stop_event.wait(2.0)


def run_daemon(args: argparse.Namespace) -> int:
    runtime_dir = Path(os.environ.get("XDG_RUNTIME_DIR", "/run/cage-runtime"))
    runtime_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(runtime_dir, 0o700)

    stop_all = threading.Event()
    active_proc: list[Optional[subprocess.Popen[bytes]]] = [None]

    def handle_signal(signum: int, _frame: object) -> None:
        print(f"[scrcpy-lapdock] Received signal {signum}, shutting down...", flush=True)
        stop_all.set()
        proc = active_proc[0]
        if proc is not None and proc.poll() is None:
            proc.terminate()

    signal.signal(signal.SIGTERM, handle_signal)
    signal.signal(signal.SIGINT, handle_signal)

    res_override = _parse_resolution_override(args.resolution)
    syncer = InputAssociationSyncer()
    rc_xml_path = Path(args.labwc_config_dir) / "rc.xml"
    host_api_server = start_host_settings_server(args.host_api_port, rc_xml_path, active_proc)

    print("[scrcpy-lapdock] Daemon started; waiting for ADB device...", flush=True)
    while not stop_all.is_set():
        try:
            adb_res = _run_cmd([args.adb_bin, "devices"], timeout=5.0)
            serials = parse_adb_devices(adb_res.stdout) if adb_res.returncode == 0 else []
        except Exception as exc:
            print(f"[scrcpy-lapdock] adb devices error: {exc}", file=sys.stderr, flush=True)
            serials = []

        if not serials:
            stop_all.wait(args.poll_interval)
            continue

        serial = serials[0]
        width, height = res_override if res_override else detect_drm_resolution()
        print(f"[scrcpy-lapdock] Device {serial} connected; starting {width}x{height}/{args.dpi}", flush=True)

        dex_path = Path(args.dex_path)
        if dex_path.exists():
            push_res = _run_cmd([args.adb_bin, "-s", serial, "push", str(dex_path), "/data/local/tmp/input_assoc.dex"])
            if push_res.returncode != 0:
                print(f"[scrcpy-lapdock] dex push warning: {push_res.stderr.strip()}", file=sys.stderr, flush=True)

        wm_dex_path = Path(args.window_mgr_dex_path)
        wm_dex_ready = False
        if wm_dex_path.exists():
            wm_push = _run_cmd([args.adb_bin, "-s", serial, "push", str(wm_dex_path), "/data/local/tmp/window_mgr.dex"])
            if wm_push.returncode == 0:
                wm_dex_ready = True
            else:
                print(f"[scrcpy-lapdock] window_mgr dex push warning: {wm_push.stderr.strip()}", file=sys.stderr, flush=True)

        if args.host_api_port > 0:
            rev = _run_cmd(
                [args.adb_bin, "-s", serial, "reverse", f"tcp:{args.host_api_port}", f"tcp:{args.host_api_port}"],
                timeout=5.0,
            )
            if rev.returncode != 0:
                print(f"[scrcpy-lapdock] adb reverse warning: {rev.stderr.strip()}", file=sys.stderr, flush=True)

        cmd = build_labwc_command(
            scrcpy_bin=args.scrcpy_bin,
            labwc_bin=args.labwc_bin,
            labwc_config_dir=args.labwc_config_dir,
            serial=serial,
            width=width,
            height=height,
            dpi=args.dpi,
            bitrate=args.bitrate,
            max_fps=args.max_fps,
            keep_vd_system_decorations=args.keep_vd_system_decorations,
        )

        syncer.reset()
        assoc_stop = threading.Event()
        assoc_thread = threading.Thread(
            target=_assoc_worker,
            args=(args.adb_bin, serial, args.poll_interval, assoc_stop, syncer),
            daemon=True,
        )
        wm_thread: Optional[threading.Thread] = None
        if wm_dex_ready:
            wm_thread = threading.Thread(
                target=_window_mgr_worker,
                args=(args.adb_bin, serial, args.window_mgr_port, assoc_stop),
                daemon=True,
            )

        try:
            proc = subprocess.Popen(cmd)
            active_proc[0] = proc
            assoc_thread.start()
            if wm_thread is not None:
                wm_thread.start()
            proc.wait()
        finally:
            active_proc[0] = None
            assoc_stop.set()
            assoc_thread.join(timeout=3.0)
            if wm_thread is not None:
                wm_thread.join(timeout=3.0)
            syncer.reset()

        if not stop_all.is_set():
            print("[scrcpy-lapdock] Session ended; waiting for next connection...", flush=True)
            stop_all.wait(args.poll_interval)

    if host_api_server is not None:
        host_api_server.shutdown()
        host_api_server.server_close()
    return 0


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="EtherealLapdock scrcpy + labwc daemon")
    parser.add_argument("--adb-bin", default=_default_adb_bin())
    parser.add_argument("--scrcpy-bin", default="/usr/local/bin/scrcpy")
    parser.add_argument("--labwc-bin", default="/usr/bin/labwc")
    parser.add_argument("--labwc-config-dir", default="/etc/lapdock-labwc")
    parser.add_argument("--dex-path", default="/opt/linux-lapdock/input_assoc.dex")
    parser.add_argument("--window-mgr-dex-path", default="/opt/linux-lapdock/window_mgr.dex")
    parser.add_argument("--window-mgr-port", type=int, default=27190)
    parser.add_argument("--host-api-port", type=int, default=27191)
    parser.add_argument("--keep-vd-system-decorations", action="store_true")
    parser.add_argument("--resolution", default="")
    parser.add_argument("--dpi", type=int, default=240)
    parser.add_argument("--bitrate", default="16M")
    parser.add_argument("--max-fps", type=int, default=60)
    parser.add_argument("--poll-interval", type=float, default=2.0)
    return parser


def main() -> int:
    args = build_arg_parser().parse_args()
    return run_daemon(args)


if __name__ == "__main__":
    raise SystemExit(main())