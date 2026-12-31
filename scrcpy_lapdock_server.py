#!/usr/bin/env python3
"""常駐型 scrcpy + labwc 独立デスクトップ＆外部マウス自動紐付けサーバー。"""

from __future__ import annotations

import argparse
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
    ]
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

    while not stop_event.is_set():
        try:
            disp_res = _run_cmd([adb_bin, "-s", serial, "shell", "dumpsys", "display"], timeout=10.0)
            inp_res = _run_cmd([adb_bin, "-s", serial, "shell", "dumpsys", "input"], timeout=10.0)
            if disp_res.returncode == 0 and inp_res.returncode == 0:
                syncer.sync_once(serial, disp_res.stdout, inp_res.stdout, bind_fn)
        except Exception as exc:
            print(f"[scrcpy-lapdock] assoc sync warning: {exc}", file=sys.stderr, flush=True)
        stop_event.wait(poll_interval)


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
        )

        syncer.reset()
        assoc_stop = threading.Event()
        assoc_thread = threading.Thread(
            target=_assoc_worker,
            args=(args.adb_bin, serial, args.poll_interval, assoc_stop, syncer),
            daemon=True,
        )

        try:
            proc = subprocess.Popen(cmd)
            active_proc[0] = proc
            assoc_thread.start()
            proc.wait()
        finally:
            active_proc[0] = None
            assoc_stop.set()
            assoc_thread.join(timeout=3.0)
            syncer.reset()

        if not stop_all.is_set():
            print("[scrcpy-lapdock] Session ended; waiting for next connection...", flush=True)
            stop_all.wait(args.poll_interval)

    return 0


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="EtherealLapdock scrcpy + labwc daemon")
    parser.add_argument("--adb-bin", default=_default_adb_bin())
    parser.add_argument("--scrcpy-bin", default="/usr/local/bin/scrcpy")
    parser.add_argument("--labwc-bin", default="/usr/bin/labwc")
    parser.add_argument("--labwc-config-dir", default="/etc/lapdock-labwc")
    parser.add_argument("--dex-path", default="/opt/linux-lapdock/input_assoc.dex")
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