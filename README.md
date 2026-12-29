# linux-lapdock

ThinkPad (Ubuntu ベアメタル、例: ThinkPad P1 Gen 4 / tpg1) を、**追加ハードウェアなし・adb なし・スマホ側非 root** で Android スマホ（Galaxy S24 FE 等）のソフト Lapdock にするツールセットです。

- 映像: スマホの画面を Ubuntu 上でフルスクリーン表示（`mpv`）
- 入力: Ubuntu 内蔵キーボード & TrackPoint をスマホへ Bluetooth HID として送信
- ネットワーク: Ubuntu 側の Wi-Fi 接続はそのまま維持（スマホとの通信はローカルのみ）

## アーキテクチャ

```mermaid
flowchart LR
    P[スマホ<br/>Galaxy S24 FE 等] -->|USB-C テザリング<br/>RNDIS/NCM| U[Ubuntu ThinkPad<br/>linux-lapdock]
    U -->|usb_video_watcher.sh<br/>+ mpv| V[映像フルスクリーン表示]
    K[内蔵キーボード /<br/>TrackPoint evdev] --> B[bt_hid_server.py<br/>BlueZ L2CAP PSM 17/19]
    B -->|標準 Bluetooth HID<br/>複合機器| P
    W[Ubuntu Wi-Fi] -->|インターネット| I[インターネット]
```

- **映像**: スマホ → USB-C テザリング (RNDIS/NCM)。`ipv4.never-default yes` を適用し、映像専用の有線 LAN 化する。Ubuntu 側で `usb_video_watcher.sh` が IF を監視し、`mpv` を自動起動/停止する。
- **入力**: Ubuntu 内蔵キーボード & TrackPoint (`evdev`) を grab し、`bt_hid_server.py` が BlueZ 経由で Bluetooth HID（L2CAP PSM 17/19、標準 HID 複合機器として認識）としてスマホへ送信する。
- **インターネット**: Ubuntu 側の Wi-Fi 接続をそのまま維持。スマホ経由のルートはインターフェース ローカルのみ。

## ファイル構成

| ファイル | 説明 |
| --- | --- |
| `hid_codec.py` | BlueZ HID SDP レコード生成、6KRO Keyboard / Mouse HID レポートエンコーダ |
| `bt_hid_server.py` | evdev 入力を grab して Bluetooth HID 送信する常駐サーバー（`RightCtrl+Esc` 脱出トグル） |
| `usb_video_watcher.sh` | USB テザリング IF 監視・`never-default` 自動設定・`mpv` 自動起動/停止 |
| `install.sh` | Ubuntu 向けワンコマンドインストーラ（`--dry-run`, `--uninstall` 対応） |
| `lapdock.conf.example` | `/etc/lapdock.conf` 用設定テンプレート |
| `tests/test_hid_codec.py` | `hid_codec.py` 単体テスト (JIS キー対応含む 27 tests) |
| `tests/test_bt_hid_server.py` | `bt_hid_server.py` 制御チャネル・脱出トグル・感度テスト (6 tests) |
| `tests/test_scripts.py` | `usb_video_watcher.sh` / `install.sh` 検証テスト (5 tests) |

## セットアップ手順 (Ubuntu 側)

```bash
git clone <このリポジトリの URL>
cd linux-lapdock
sudo ./install.sh
```

一般ユーザーで映像ウォッチャーを有効化:

```bash
systemctl --user daemon-reload
systemctl --user enable --now linux-lapdock-video.service
```

設定カスタマイズ: `/etc/lapdock.conf` を編集（`VIDEO_URL_TEMPLATE`, `VIEWER_CMD` 等）。

## スマホ側の準備と使い方

1. Bluetooth 設定で `Linux Lapdock` とペアリング（初回ペアリングで見つからない場合は `sudo python3 /opt/linux-lapdock/bt_hid_server.py --discoverable` または `bluetoothctl discoverable on`）
2. USB-C ケーブルで接続し、USB テザリングを ON
3. スマホ側で画面ミラーリング/配信アプリ（例: ScreenStream 等の HTTP MJPEG / RTSP 配信）を起動すると、Ubuntu 側で自動フルスクリーン表示
4. 脱出ホットキー: `RightCtrl + Esc` でローカル Ubuntu 操作とスマホ操作をトグル切替

## 動作確認・テスト

```bash
python3 -m unittest discover -s tests -v   # 単体テスト
./usb_video_watcher.sh --check             # ドライランチェック
./install.sh --dry-run                     # インストーラの Dry Run
python3 bt_hid_server.py --list-devices    # BlueZ デバイス一覧
```