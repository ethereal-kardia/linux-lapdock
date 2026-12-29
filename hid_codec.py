"""HID コーデックモジュール。

Bluetooth HID サービス用の SDP レコード生成、HID レポート記述子、
evdev キーコード -> HID キーコード変換表、およびキーボード/マウス
状態の HID レポートへの変換を提供する。
"""

from xml.sax.saxutils import escape

# Bluetooth HID サービスの標準 UUID
HID_UUID = "00001124-0000-1000-8000-00805f9b34fb"

# レポート ID: キーボード = 0x01, マウス = 0x02
REPORT_ID_KEYBOARD = 0x01
REPORT_ID_MOUSE = 0x02

# HID レポート記述子 (16 進文字列)。
#.keyboard (Usage Page 0x07, Keyboard) とマウス (Usage Page 0x01, Mouse) を含む。
HID_REPORT_DESCRIPTOR_HEX = (
    "05010906a1018501"
    "050719e029e715002501750195088102"
    "950175088103"
    "95067508150026ff00050719002aff008100"
    "c0"
    "05010902a10185020901a100"
    "05091901290515002501950575018102"
    "950175038103"
    "05010930093109381581257f750895038106"
    "c0c0"
)

# SDP レコード XML テンプレート。
# {name}: XML エスケープ済みデバイス名, {descriptor}: レポート記述子の 16 進文字列
_SDP_TEMPLATE = """<?xml version="1.0" encoding="UTF-8" ?>
<record>
  <attribute id="0x0001"><sequence><uuid value="0x1124"/></sequence></attribute>
  <attribute id="0x0004"><sequence><sequence><uuid value="0x0100"/><uint16 value="0x0011"/></sequence><sequence><uuid value="0x0011"/></sequence></sequence></attribute>
  <attribute id="0x0005"><sequence><uuid value="0x1002"/></sequence></attribute>
  <attribute id="0x0006"><sequence><uint16 value="0x656e"/><uint16 value="0x006a"/><uint16 value="0x0100"/></sequence></attribute>
  <attribute id="0x0009"><sequence><sequence><uuid value="0x1124"/><uint16 value="0x0100"/></sequence></sequence></attribute>
  <attribute id="0x000d"><sequence><sequence><sequence><uuid value="0x0100"/><uint16 value="0x0013"/></sequence><sequence><uuid value="0x0011"/></sequence></sequence></sequence></attribute>
  <attribute id="0x0100"><text value="{name}"/></attribute>
  <attribute id="0x0101"><text value="Virtual Keyboard and Mouse"/></attribute>
  <attribute id="0x0102"><text value="linux-lapdock"/></attribute>
  <attribute id="0x0200"><uint16 value="0x0100"/></attribute>
  <attribute id="0x0201"><uint16 value="0x0111"/></attribute>
  <attribute id="0x0202"><uint8 value="0x40"/></attribute>
  <attribute id="0x0203"><uint8 value="0x00"/></attribute>
  <attribute id="0x0204"><boolean value="true"/></attribute>
  <attribute id="0x0205"><boolean value="true"/></attribute>
  <attribute id="0x0206"><sequence><sequence><uint8 value="0x22"/><text encoding="hex" value="{descriptor}"/></sequence></sequence></attribute>
  <attribute id="0x0207"><sequence><sequence><uint16 value="0x0409"/><uint16 value="0x0100"/></sequence></sequence></attribute>
  <attribute id="0x020b"><uint16 value="0x0100"/></attribute>
  <attribute id="0x020c"><uint16 value="0x0c80"/></attribute>
  <attribute id="0x020d"><boolean value="false"/></attribute>
  <attribute id="0x020e"><boolean value="true"/></attribute>
</record>"""


def build_sdp_record(device_name: str = "Linux Lapdock") -> str:
    """Bluetooth HID サービスの SDP レコードを XML 文字列として生成する。

    device_name を xml.sax.saxutils.escape でエスケープし、
    SDP テンプレートへデバイス名とレポート記述子を埋め込んで返す。
    """
    return _SDP_TEMPLATE.format(
        name=escape(device_name),
        descriptor=HID_REPORT_DESCRIPTOR_HEX,
    )


# evdev モディファイアキーコード -> HID 修飾ビット
# 29=LEFTCTRL, 42=LEFTSHIFT, 56=LEFTALT, 125=LEFTMETA,
# 97=RIGHTCTRL, 54=RIGHTSHIFT, 100=RIGHTALT, 126=RIGHTMETA
MODIFIER_MAP = {
    29: 0x01,
    42: 0x02,
    56: 0x04,
    125: 0x08,
    97: 0x10,
    54: 0x20,
    100: 0x40,
    126: 0x80,
}

# evdev キーコード -> HID キーコード (USB HID Usage Table)
KEY_MAP = {
    # A-Z
    30: 0x04, 48: 0x05, 46: 0x06, 32: 0x07, 18: 0x08, 33: 0x09,
    34: 0x0A, 35: 0x0B, 23: 0x0C, 36: 0x0D, 37: 0x0E, 38: 0x0F,
    50: 0x10, 49: 0x11, 24: 0x12, 25: 0x13, 16: 0x14, 19: 0x15,
    31: 0x16, 20: 0x17, 22: 0x18, 47: 0x19, 17: 0x1A, 45: 0x1B,
    21: 0x1C, 44: 0x1D,
    # 1-0
    2: 0x1E, 3: 0x1F, 4: 0x20, 5: 0x21, 6: 0x22, 7: 0x23,
    8: 0x24, 9: 0x25, 10: 0x26, 11: 0x27,
    # Control/Symbols
    28: 0x28, 1: 0x29, 14: 0x2A, 15: 0x2B, 57: 0x2C, 12: 0x2D,
    13: 0x2E, 26: 0x2F, 27: 0x30, 43: 0x31, 39: 0x33, 40: 0x34,
    41: 0x35, 51: 0x36, 52: 0x37, 53: 0x38, 58: 0x39,
    # F1-F12
    59: 0x3A, 60: 0x3B, 61: 0x3C, 62: 0x3D, 63: 0x3E, 64: 0x3F,
    65: 0x40, 66: 0x41, 67: 0x42, 68: 0x43, 87: 0x44, 88: 0x45,
    # Nav & System
    99: 0x46, 70: 0x47, 119: 0x48,
    110: 0x49, 102: 0x4A, 104: 0x4B, 111: 0x4C, 107: 0x4D,
    109: 0x4E, 106: 0x4F, 105: 0x50, 108: 0x51, 103: 0x52,
    127: 0x65,  # KEY_COMPOSE / Application
    # JIS (ThinkPad JP layout: ろ, カタカナひらがな, ￥, 変換, 無変換, 全角/半角)
    89: 0x87,   # KEY_RO -> International1
    93: 0x88,   # KEY_KATAKANAHIRAGANA -> International2
    124: 0x89,  # KEY_YEN -> International3
    92: 0x8A,   # KEY_HENKAN -> International4
    94: 0x8B,   # KEY_MUHENKAN -> International5
    85: 0x35,   # KEY_ZENKAKUHANKAKU -> Grave/Tilde (半角/全角)
    # Keypad / Numpad (Razer Naga V2 12-button side grid Numpad mode)
    69: 0x53, 98: 0x54, 55: 0x55, 74: 0x56, 78: 0x57, 96: 0x58,
    79: 0x59, 80: 0x5A, 81: 0x5B, 75: 0x5C, 76: 0x5D, 77: 0x5E,
    71: 0x5F, 72: 0x60, 73: 0x61, 82: 0x62, 83: 0x63,
}


class KeyboardState:
    """キーボードの押下状態を管理し、HID キーボードレポートを生成するクラス。

    修飾キーはビットマスクとして、非修飾キーは最大 6 キー (6KRO)
    までスロットに格納する。7 キー目以降の押下は無視される。
    """

    # 6KRO: レポートに格納できる非修飾キーの最大数
    MAX_KEYS = 6

    def __init__(self):
        """空の状態 (全キー離し) で初期化する。"""
        self._modifiers = 0
        self._keys = []

    def update_key(self, evdev_code: int, pressed: bool) -> bool:
        """キーの状態を更新する。

        修飾キーならビットを立て/消し、非修飾キーならスロットに
        追加/削除する (6KRO 上限に達している場合は追加を無視)。
        状態が実際に変化した場合は True、変化がなければ False を返す。
        """
        if evdev_code in MODIFIER_MAP:
            bit = MODIFIER_MAP[evdev_code]
            if pressed:
                if self._modifiers & bit:
                    return False
                self._modifiers |= bit
                return True
            if not self._modifiers & bit:
                return False
            self._modifiers &= ~bit
            return True
        if pressed:
            if evdev_code in self._keys:
                return False
            if len(self._keys) >= self.MAX_KEYS:
                return False  # 6KRO: 7 キー目以降は無視
            self._keys.append(evdev_code)
            return True
        if evdev_code not in self._keys:
            return False
        self._keys.remove(evdev_code)
        return True

    def reset(self):
        """全キーを離した状態にリセットする。"""
        self._modifiers = 0
        self._keys = []

    def to_hid_report(self) -> bytes:
        """10 バイトの HID キーボードレポートを生成して返す。

        形式: 0xA1, レポート ID (0x01), 修飾ビット, 予約 (0x00), k1..k6
        """
        slots = [0x00] * self.MAX_KEYS
        for i, code in enumerate(self._keys[: self.MAX_KEYS]):
            slots[i] = KEY_MAP.get(code, 0x00)
        return bytes(
            [0xA1, REPORT_ID_KEYBOARD, self._modifiers, 0x00] + slots
        )


class MouseState:
    """マウスのボタン状態を管理し、HID マウスレポートを生成するクラス。"""

    # evdev ボタンコード -> HID ボタンビット
    # 272=BTN_LEFT, 273=BTN_MIDDLE, 274=BTN_RIGHT, 275=BTN_SIDE(戻る), 276=BTN_EXTRA(進む)
    BUTTON_MAP = {272: 0x01, 273: 0x02, 274: 0x04, 275: 0x08, 276: 0x10}

    def __init__(self):
        """全ボタン離しの状態で初期化する。"""
        self._buttons = 0

    def update_button(self, evdev_code: int, pressed: bool) -> bool:
        """ボタンビットを設定/解除する。

        状態が実際に変化した場合は True、変化がなければ False を返す。
        未知の evdev コードの場合も False を返す。
        """
        bit = self.BUTTON_MAP.get(evdev_code)
        if bit is None:
            return False
        if pressed:
            if self._buttons & bit:
                return False
            self._buttons |= bit
            return True
        if not self._buttons & bit:
            return False
        self._buttons &= ~bit
        return True

    def reset(self):
        """全ボタンを離した状態にリセットする。"""
        self._buttons = 0

    def to_hid_report(self, dx: int = 0, dy: int = 0, wheel: int = 0) -> bytes:
        """6 バイトの HID マウスレポートを生成して返す。

        形式: 0xA1, レポート ID (0x02), ボタンビット, dx, dy, ホイール。
        dx/dy/wheel は -127..127 にクランプし、2の補数 1 バイト
        (符号付き 8 ビット) としてエンコードする。
        """
        dx = max(-127, min(127, dx))
        dy = max(-127, min(127, dy))
        wheel = max(-127, min(127, wheel))
        return bytes(
            [
                0xA1,
                REPORT_ID_MOUSE,
                self._buttons,
                dx & 0xFF,
                dy & 0xFF,
                wheel & 0xFF,
            ]
        )