"""hid_codec モジュールの unittest。"""

import unittest
import xml.etree.ElementTree as ET

from hid_codec import (
    HID_REPORT_DESCRIPTOR_HEX,
    KEY_MAP,
    MODIFIER_MAP,
    KeyboardState,
    MouseState,
    build_sdp_record,
)


class TestBuildSdpRecord(unittest.TestCase):
    """build_sdp_record が有効な SDP XML を生成し、正しい値を含むことを確認する。"""

    def _attributes(self, xml_str):
        """SDP XML をパースし {attribute id: 要素} の辞書にして返す。"""
        root = ET.fromstring(xml_str)
        self.assertEqual(root.tag, "record")
        return {attr.get("id"): attr for attr in root.findall("attribute")}

    def test_valid_xml_and_record_root(self):
        root = ET.fromstring(build_sdp_record())
        self.assertEqual(root.tag, "record")

    def test_default_device_name(self):
        attrs = self._attributes(build_sdp_record())
        self.assertEqual(
            attrs["0x0100"].find("text").get("value"), "Linux Lapdock"
        )

    def test_custom_device_name(self):
        attrs = self._attributes(build_sdp_record("My Lapdock"))
        self.assertEqual(
            attrs["0x0100"].find("text").get("value"), "My Lapdock"
        )

    def test_device_name_is_xml_escaped(self):
        name = "A <B> & C"
        root = ET.fromstring(build_sdp_record(name))
        text = root.find("attribute[@id='0x0100']/text")
        self.assertEqual(text.get("value"), name)

    def test_service_uuid_attributes(self):
        attrs = self._attributes(build_sdp_record())
        # 0x0001: Browser UUID (0x1105) / 0x0009: Bluetooth HID (0x1124)
        self.assertEqual(
            attrs["0x0009"]
            .find("sequence/sequence/uuid")
            .get("value"),
            "0x1124",
        )
        self.assertEqual(
            attrs["0x0001"]
            .find("sequence/uuid")
            .get("value"),
            "0x1124",
        )

    def test_report_descriptor_hex_attribute(self):
        attrs = self._attributes(build_sdp_record())
        # 0x0206 (HID Parser): sequence > sequence > uint8(0x22) + text(hex)
        inner = attrs["0x0206"].find("sequence").find("sequence")
        self.assertEqual(inner.find("uint8").get("value"), "0x22")
        text = inner.find("text")
        self.assertEqual(text.get("encoding"), "hex")
        self.assertEqual(text.get("value"), HID_REPORT_DESCRIPTOR_HEX)

    def test_descriptor_contains_keyboard_and_mouse_collections(self):
        xml_str = build_sdp_record()
        # keyboard (Usage 0x06: 050719e0...) と mouse (Usage 0x02: 05010902...) の両コレクションを含む
        self.assertIn("050719e0", xml_str)
        self.assertIn("05010902", xml_str)


class TestKeyboardState(unittest.TestCase):
    """KeyboardState の 6KRO 動作とレポート生成を確認する。"""

    def setUp(self):
        self.kb = KeyboardState()

    def test_initial_report_is_empty(self):
        self.assertEqual(
            self.kb.to_hid_report(),
            bytes([0xA1, 0x01, 0x00, 0x00, 0, 0, 0, 0, 0, 0]),
        )

    def test_single_key_press(self):
        self.assertTrue(self.kb.update_key(44, True))  # Z
        report = self.kb.to_hid_report()
        self.assertEqual(len(report), 10)
        self.assertEqual(report[0], 0xA1)
        self.assertEqual(report[1], 0x01)
        self.assertEqual(report[2], 0x00)  # 修飾ビットなし
        self.assertEqual(report[3], 0x00)  # 予約
        self.assertEqual(report[4], KEY_MAP[44])
        self.assertEqual(report[5:], b"\x00" * 5)

    def test_duplicate_press_returns_false(self):
        self.assertTrue(self.kb.update_key(44, True))
        self.assertFalse(self.kb.update_key(44, True))

    def test_release(self):
        self.kb.update_key(44, True)
        self.assertTrue(self.kb.update_key(44, False))
        report = self.kb.to_hid_report()
        self.assertEqual(report[2:], bytes([0x00] * 8))

    def test_release_unpressed_key_returns_false(self):
        self.assertFalse(self.kb.update_key(44, False))

    def test_ctrl_shift_a(self):
        self.assertTrue(self.kb.update_key(29, True))  # LEFTCTRL
        self.assertTrue(self.kb.update_key(42, True))  # LEFTSHIFT
        self.assertTrue(self.kb.update_key(30, True))  # A
        report = self.kb.to_hid_report()
        expected_mod = MODIFIER_MAP[29] | MODIFIER_MAP[42]  # 0x01|0x02=0x03
        self.assertEqual(report[2], expected_mod)
        self.assertEqual(report[4], KEY_MAP[30])  # 0x04
        self.assertEqual(report[5:], b"\x00" * 5)

    def test_modifier_release(self):
        self.kb.update_key(29, True)
        self.kb.update_key(42, True)
        self.kb.update_key(29, False)
        report = self.kb.to_hid_report()
        self.assertEqual(report[2], MODIFIER_MAP[42])

    def test_six_kro_limit(self):
        codes = [30, 48, 46, 32, 18, 33, 34]  # A,B,C,D,E,F,G
        for code in codes[:6]:
            self.assertTrue(self.kb.update_key(code, True))
        # 7 キー目は無視される
        self.assertFalse(self.kb.update_key(codes[6], True))
        report = self.kb.to_hid_report()
        expected = bytes([KEY_MAP[c] for c in codes[:6]])
        self.assertEqual(report[4:], expected)

    def test_key_slot_frees_after_release(self):
        codes = [30, 48, 46, 32, 18, 33]
        for code in codes:
            self.kb.update_key(code, True)
        self.kb.update_key(codes[0], False)  # 最初のキーを離す
        self.assertTrue(self.kb.update_key(34, True))  # G が格子に入る
        report = self.kb.to_hid_report()
        expected = bytes([KEY_MAP[c] for c in codes[1:]] + [KEY_MAP[34]])
        self.assertEqual(report[4:], expected)

    def test_reset(self):
        self.kb.update_key(44, True)
        self.kb.update_key(29, True)
        self.kb.update_key(42, True)
        self.kb.reset()
        self.assertEqual(
            self.kb.to_hid_report(),
            bytes([0xA1, 0x01, 0x00, 0x00, 0, 0, 0, 0, 0, 0]),
        )

    def test_jis_keys_mapping_and_report(self):
        """ThinkPad JIS キー (ろ/カタカナひらがな/￥/変換/無変換/全角半角) が正しく HID コード化される。"""
        jis_expected = {
            89: 0x87,
            93: 0x88,
            124: 0x89,
            92: 0x8A,
            94: 0x8B,
            85: 0x35,
        }
        for evdev_code, hid_code in jis_expected.items():
            self.kb.reset()
            self.assertTrue(self.kb.update_key(evdev_code, True))
            report = self.kb.to_hid_report()
            self.assertEqual(report[4], hid_code)
        # Descriptor が 0xFF まで許容する 2-byte Logical/Usage Max を含むこと
        self.assertIn("26ff00", HID_REPORT_DESCRIPTOR_HEX)
        self.assertIn("2aff00", HID_REPORT_DESCRIPTOR_HEX)


class TestMouseState(unittest.TestCase):
    """MouseState のボタン・移動・ホイールのレポート生成を確認する。"""

    def setUp(self):
        self.ms = MouseState()

    def test_initial_report_is_empty(self):
        self.assertEqual(
            self.ms.to_hid_report(),
            bytes([0xA1, 0x02, 0x00, 0x00, 0x00, 0x00]),
        )

    def test_left_button_press(self):
        self.assertTrue(self.ms.update_button(272, True))  # BTN_LEFT
        report = self.ms.to_hid_report()
        self.assertEqual(len(report), 6)
        self.assertEqual(report[0], 0xA1)
        self.assertEqual(report[1], 0x02)
        self.assertEqual(report[2], MouseState.BUTTON_MAP[272])
        self.assertEqual(report[3:], b"\x00\x00\x00")

    def test_multiple_buttons(self):
        self.ms.update_button(272, True)   # LEFT
        self.ms.update_button(273, True)   # MIDDLE
        self.ms.update_button(274, True)   # RIGHT
        report = self.ms.to_hid_report()
        self.assertEqual(report[2], 0x01 | 0x02 | 0x04)

    def test_button_release(self):
        self.ms.update_button(272, True)
        self.assertTrue(self.ms.update_button(272, False))
        self.assertEqual(self.ms.to_hid_report()[2], 0x00)

    def test_duplicate_and_invalid_button_returns_false(self):
        self.assertTrue(self.ms.update_button(272, True))
        self.assertFalse(self.ms.update_button(272, True))   # 再度押し: 変化なし
        self.assertTrue(self.ms.update_button(272, False))   # 離す
        self.assertFalse(self.ms.update_button(272, False))  # すでに離し: 変化なし
        self.assertFalse(self.ms.update_button(999, True))   # 未知のコード

    def test_movement_encoding(self):
        report = self.ms.to_hid_report(dx=10, dy=-20)
        self.assertEqual(report[3], 10)
        self.assertEqual(report[4], (-20) & 0xFF)

    def test_movement_clamp(self):
        report = self.ms.to_hid_report(dx=200, dy=-300, wheel=500)
        self.assertEqual(report[3], 127)           # +127 -> 0x7F
        self.assertEqual(report[4], (-127) & 0xFF) # -127 -> 0x81
        self.assertEqual(report[5], 127)           # wheel +500 -> +127

    def test_wheel(self):
        report = self.ms.to_hid_report(wheel=-1)
        self.assertEqual(report[5], 0xFF)
        report = self.ms.to_hid_report(wheel=3)
        self.assertEqual(report[5], 3)

    def test_reset(self):
        self.ms.update_button(272, True)
        self.ms.reset()
        report = self.ms.to_hid_report()
        self.assertEqual(report[2], 0x00)
        self.assertEqual(report[3:], b"\x00\x00\x00")

    def test_side_and_extra_buttons(self):
        """5ボタンマウス (BTN_SIDE=戻る / BTN_EXTRA=進む) のビットを確認する。"""
        self.assertTrue(self.ms.update_button(275, True))  # BTN_SIDE
        self.assertTrue(self.ms.update_button(276, True))  # BTN_EXTRA
        self.assertEqual(self.ms.to_hid_report()[2], 0x08 | 0x10)
        self.assertIn("05091901290515002501950575018102", HID_REPORT_DESCRIPTOR_HEX)

    def test_keypad_keys_for_naga(self):
        """Razer Naga V2 等のテンキー入力 (KP1..KP0/KPENTER) が HID 化される。"""
        kb = KeyboardState()
        for ev_code, hid_code in ((79, 0x59), (82, 0x62), (96, 0x58), (74, 0x56)):
            kb.reset()
            self.assertTrue(kb.update_key(ev_code, True))
            self.assertEqual(kb.to_hid_report()[4], hid_code)


if __name__ == "__main__":
    unittest.main()