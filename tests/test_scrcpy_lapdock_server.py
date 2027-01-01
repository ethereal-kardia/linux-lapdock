"""scrcpy_lapdock_server.py の単体テスト。"""

from pathlib import Path

import scrcpy_lapdock_server as srv


def test_detect_drm_resolution_prefers_largest_connected(tmp_path: Path) -> None:
    conn1 = tmp_path / "card1-eDP-1"
    conn1.mkdir()
    (conn1 / "status").write_text("connected\n", encoding="utf-8")
    (conn1 / "modes").write_text("1920x1200\n3840x2400\n", encoding="utf-8")

    conn2 = tmp_path / "card1-HDMI-A-1"
    conn2.mkdir()
    (conn2 / "status").write_text("disconnected\n", encoding="utf-8")
    (conn2 / "modes").write_text("7680x4320\n", encoding="utf-8")

    assert srv.detect_drm_resolution(tmp_path) == (3840, 2400)


def test_detect_drm_resolution_fallback(tmp_path: Path) -> None:
    assert srv.detect_drm_resolution(tmp_path) == (1920, 1080)


def test_parse_adb_devices_filters_ready_only() -> None:
    sample = (
        "List of devices attached\n"
        "R5CXB2E939E\tdevice\n"
        "ABC123456\tunauthorized\n"
        "DEF789012\toffline\n"
        "\n"
    )
    assert srv.parse_adb_devices(sample) == ["R5CXB2E939E"]


def test_parse_latest_scrcpy_unique_id() -> None:
    sample = (
        'uniqueId "virtual:com.android.shell,2000,scrcpy,9"\n'
        'uniqueId "virtual:com.android.shell,2000,scrcpy,12"\n'
        'uniqueId "virtual:com.android.shell,2000,scrcpy,10"\n'
    )
    assert srv.parse_latest_scrcpy_unique_id(sample) == "virtual:com.android.shell,2000,scrcpy,12"
    assert srv.parse_latest_scrcpy_unique_id("no virtual display") is None


def test_parse_external_mouse_descriptors() -> None:
    sample = """
    93: Naga V2 HS Mouse
      Classes: CURSOR | EXTERNAL
      Path: /dev/input/event9
      Enabled: true
      Descriptor: 5de7a0d1982bd3f029425147a8e25365abf27693
      Location: 58:79:e0:b3:c6:6d

    97: Naga V2 HS Keyboard
      Classes: KEYBOARD | ALPHAKEY | EXTERNAL
      Path: /dev/input/event13
      Enabled: true
      Descriptor: 23f93aa9609d9689a438984b3a8ffd62e7cc0908
      Location: 58:79:e0:b3:c6:6d

    101: scrcpy
      Classes: CURSOR | EXTERNAL
      Path: /dev/input/event15
      Enabled: true
      Descriptor: aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
      Location: scrcpy:28538

    1: sec_touchscreen
      Classes: TOUCH | TOUCH_MT
      Path: /dev/input/event1
      Enabled: true
      Descriptor: bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
      Location: i2c-16
    """
    assert srv.parse_external_mouse_descriptors(sample) == [
        "5de7a0d1982bd3f029425147a8e25365abf27693"
    ]


def test_build_labwc_command() -> None:
    cmd = srv.build_labwc_command(
        scrcpy_bin="/usr/local/bin/scrcpy",
        labwc_bin="/usr/bin/labwc",
        labwc_config_dir="/etc/lapdock-labwc",
        serial="R5CXB2E939E",
        width=3840,
        height=2400,
        dpi=240,
        bitrate="16M",
        max_fps=60,
    )
    assert cmd[:4] == ["/usr/bin/labwc", "-C", "/etc/lapdock-labwc", "-s"]
    startup = cmd[4]
    assert "--serial R5CXB2E939E" in startup
    assert "--new-display=3840x2400/240" in startup
    assert "--display-ime-policy=local" in startup
    assert "--mouse=uhid" in startup
    assert "--keyboard=uhid" in startup
    assert "--shortcut-mod=rsuper" in startup
    assert "--no-vd-system-decorations" in startup
    assert "/usr/bin/labwc -e" in startup

    cmd_keep = srv.build_labwc_command(
        scrcpy_bin="/usr/local/bin/scrcpy",
        labwc_bin="/usr/bin/labwc",
        labwc_config_dir="/etc/lapdock-labwc",
        serial="R5CXB2E939E",
        width=3840,
        height=2400,
        dpi=240,
        bitrate="16M",
        max_fps=60,
        keep_vd_system_decorations=True,
    )
    startup_keep = cmd_keep[4]
    assert "--no-vd-system-decorations" not in startup_keep
    assert "--serial R5CXB2E939E" in startup_keep


def test_parse_latest_scrcpy_display_id() -> None:
    sample = (
        "Display 25 name=\"scrcpy\"\n"
        "Display 28 name=\"scrcpy\"\n"
        "Display 3 name=\"sec_touchscreen\"\n"
    )
    assert srv.parse_latest_scrcpy_display_id(sample) == 28
    assert srv.parse_latest_scrcpy_display_id("no virtual display") is None


def test_input_association_syncer_deduplicates_and_rebinds_on_new_display() -> None:
    syncer = srv.InputAssociationSyncer()
    calls: list[tuple[str, str]] = []

    dumpsys_input = """
    93: Naga V2 HS Mouse
      Classes: CURSOR | EXTERNAL
      Descriptor: desc_naga
      Location: 58:79:e0:b3:c6:6d
    """
    disp_12 = "virtual:com.android.shell,2000,scrcpy,12"
    disp_13 = "virtual:com.android.shell,2000,scrcpy,13"

    first = syncer.sync_once("SER", disp_12, dumpsys_input, lambda d, u: calls.append((d, u)))
    assert first == [("desc_naga", disp_12)]
    assert len(calls) == 1

    second = syncer.sync_once("SER", disp_12, dumpsys_input, lambda d, u: calls.append((d, u)))
    assert second == []
    assert len(calls) == 1

    third = syncer.sync_once("SER", disp_13, dumpsys_input, lambda d, u: calls.append((d, u)))
    assert third == [("desc_naga", disp_13)]
    assert len(calls) == 2

    syncer.reset()
    fourth = syncer.sync_once("SER", disp_13, dumpsys_input, lambda d, u: calls.append((d, u)))
    assert fourth == [("desc_naga", disp_13)]
    assert len(calls) == 3


def test_is_device_unpowered() -> None:
    unpowered = (
        "Current Battery Service state:\n"
        "  AC powered: false\n"
        "  USB powered: false\n"
        "  Wireless powered: false\n"
        "  Dock powered: false\n"
    )
    assert srv.is_device_unpowered(unpowered) is True

    charging = (
        "  AC powered: true\n"
        "  USB powered: false\n"
    )
    assert srv.is_device_unpowered(charging) is False

    assert srv.is_device_unpowered("") is False


def test_find_connected_typec_power_role_paths(tmp_path: Path) -> None:
    port0 = tmp_path / "port0"
    port0.mkdir()
    (port0 / "power_role").write_text("sink\n", encoding="utf-8")

    port1 = tmp_path / "port1"
    port1.mkdir()
    (port1 / "power_role").write_text("source\n", encoding="utf-8")
    (tmp_path / "port1-partner").mkdir()

    assert srv.find_connected_typec_power_role_paths(tmp_path) == [
        tmp_path / "port1" / "power_role"
    ]


def test_read_and_update_natural_scroll_existing_tag() -> None:
    xml = (
        "<labwc_config>\n"
        "  <libinput>\n"
        '    <device category="touchpad">\n'
        "      <naturalScroll>no</naturalScroll>\n"
        "    </device>\n"
        "  </libinput>\n"
        "</labwc_config>\n"
    )
    assert srv.read_labwc_natural_scroll(xml) is False

    updated_on = srv.update_labwc_natural_scroll(xml, True)
    assert "<naturalScroll>yes</naturalScroll>" in updated_on
    assert "<naturalScroll>no</naturalScroll>" not in updated_on
    assert srv.read_labwc_natural_scroll(updated_on) is True

    updated_off = srv.update_labwc_natural_scroll(updated_on, False)
    assert "<naturalScroll>no</naturalScroll>" in updated_off
    assert srv.read_labwc_natural_scroll(updated_off) is False


def test_update_natural_scroll_inserts_into_touchpad_device() -> None:
    xml = (
        "<labwc_config>\n"
        "  <libinput>\n"
        '    <device category="touchpad">\n'
        "      <tapToClick>yes</tapToClick>\n"
        "    </device>\n"
        "  </libinput>\n"
        "</labwc_config>\n"
    )
    assert srv.read_labwc_natural_scroll(xml) is False

    updated = srv.update_labwc_natural_scroll(xml, True)
    assert '<device category="touchpad">\n      <naturalScroll>yes</naturalScroll>' in updated
    assert srv.read_labwc_natural_scroll(updated) is True


def test_update_natural_scroll_inserts_libinput_block_when_missing() -> None:
    xml = (
        "<labwc_config>\n"
        "  <core>\n"
        "    <gap>0</gap>\n"
        "  </core>\n"
        "</labwc_config>\n"
    )
    assert srv.read_labwc_natural_scroll(xml) is False

    updated = srv.update_labwc_natural_scroll(xml, True)
    assert (
        "  <libinput>\n"
        '    <device category="touchpad">\n'
        "      <naturalScroll>yes</naturalScroll>\n"
        "    </device>\n"
        "  </libinput>\n"
        "</labwc_config>"
    ) in updated
    assert srv.read_labwc_natural_scroll(updated) is True