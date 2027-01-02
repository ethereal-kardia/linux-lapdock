# linux-lapdock (EtherealLapdock)

ThinkPad (Ubuntu ベアメタル、例: ThinkPad P1 Gen 4 / tpg1) を、**USB-C ケーブル 1 本（USB デバッグ / ADB・USB テザリング不要・スマホ側非 root）** で Android スマホ（Galaxy S24 FE 等）の独立デスクトップ Lapdock にするツールセットです。

- **映像**: `scrcpy --new-display` により独立仮想ディスプレイを生成し、`labwc` 上でフルスクリーン表示
- **入力**: `scrcpy` UHID（内蔵キーボード & TrackPoint / タッチパッド）および外部 Bluetooth マウスの仮想ディスプレイ自動紐付け
- **デスクトップ UI**: Android アプリ `EtherealLapdock`（`DesktopOverlayService`）と `WindowMgrServer` によるタスクバー・タイトルバー・Recents・`Win+矢印` スナップ
- **本体画面制御 (旧 EtherealWindow を統合・廃止済み)**: Display 0 の画面回転ガード（`RotationOverlayService` + クイック設定タイル + 再起動時自動復帰）および物理キーボードによる左右分割スナップ・最大化（`WindowSnapAccessibilityService`、仮想ディスプレイフォーカス時は自動スルー）

## アーキテクチャ

```mermaid
flowchart LR
    P[スマホ<br/>Galaxy S24 FE 等] <-->|USB-C (ADB)<br/>映像 + UHID入力 + WindowMgr| U[Ubuntu ThinkPad<br/>scrcpy_lapdock_server.py]
    U -->|labwc + scrcpy<br/>--new-display| V[独立デスクトップ<br/>フルスクリーン表示]
    U -->|InputAssocHelper| M[外部マウス<br/>仮想ディスプレイ自動紐付け]
    P -->|DesktopOverlayService| D[タスクバー / タイトルバー /<br/>Recents / スナップ]
```

- **USB 接続のみ（USB テザリング不要）**: USB-C ケーブルを接続するだけで `linux-lapdock-scrcpy.service` が ADB 端末を自動検出し、独立仮想ディスプレイとデスクトップ UI を立ち上げます。
- **ウィンドウ管理**: `WindowMgrServer`（ポート 27190）と `DesktopOverlayService` が連携し、タスクバー（上下左右配置）・タイトルバードラッグ/最大化/最小化・Recents パネル・`labwc` 直結の `Win+矢印` / `Win+Tab` ショートカットを提供します。
- **メイン画面にもタスクバー**: 設定の「メイン画面にもタスクバーを表示」を ON にすると、ラップドック接続中もスマホ本体のメイン画面 (Display 0) にタスクバー・タイトルバー・スタートメニューを表示します（`MainDisplayOverlayService` / `:mainoverlay` プロセス。配置・サイズ・自動隠蔽はメイン画面専用の設定で、ラップドック側とは独立）。本体画面の回転にも追従し、再起動後は通常のロック解除で自動復帰します（設定トグルは不要）。
- **給電保護**: USB-C PD が非給電状態になった場合は `power_role=source` の自動復旧を試みます。

## 主なファイル構成

| ファイル | 説明 |
| --- | --- |
| `scrcpy_lapdock_server.py` | 常駐型 `scrcpy` + `labwc` 独立デスクトップ＆外部マウス自動紐付け・PD 復旧サーバー |
| `config/labwc/rc.xml` | `labwc` キーバインド設定（`Win+矢印` スナップ、`Win+Tab` Recents 等） |
| `tools/lapdock-snap-key.sh` | `labwc` からのキーイベントを `DesktopOverlayService` へ転送するブリッジ |
| `tools/window_mgr/` | Android 側ウィンドウ操作サーバー `WindowMgrServer` |
| `android-app/` | Android コンパニオンアプリ `EtherealLapdock`（タスクバー・タイトルバー・設定 UI・本体画面回転ガード＆スナップ統合） |
| `standby_ui.sh` | tty1 待機ダッシュボード (`linux-lapdock-standby.service`) |
| `install.sh` | Ubuntu 向けインストーラ（`--dry-run`, `--uninstall` 対応） |

## セットアップ手順 (Ubuntu 側)

```bash
git clone <このリポジトリの URL>
cd linux-lapdock
sudo ./install.sh
```

サービス確認:

```bash
systemctl status linux-lapdock-scrcpy.service
systemctl status linux-lapdock-standby.service
```

## スマホ側の準備と使い方

1. スマホ側で **USB デバッグ (ADB)** を ON にし、Android アプリ `EtherealLapdock` をインストール
2. ThinkPad とスマホを USB-C ケーブルで接続（初回のみ USB デバッグを許可）
3. 自動で独立デスクトップ（仮想ディスプレイ + タスクバー + タイトルバー）がフルスクリーン表示されます
4. 主なショートカット: `Win+←/→/↑/↓`（スナップ・最大化・最小化）、`Win+Tab`（Recents パネル）

## 動作確認・テスト

```bash
python3 -m unittest discover -s tests -v   # Python 単体テスト
./install.sh --dry-run                     # インストーラの Dry Run
```