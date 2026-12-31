# Ethereal Desktop Tile UI 実装計画書（朝5時自律完走プラン）

- **対応設計書**: `docs/superpowers/specs/2026-12-31-ethereal-desktop-tile-ui-design.md`
- **実行方式**: agy が司令塔（設計・厳密仕様書作成・ビルド＆実機検証・git diff 監査・コミット）を担当し、コード実装はすべてローカル OpenCode ワーカー（`opencode_worker`）へ「1指示書＝1スコープ」で委託する。

---

## Milestone 1: `window_mgr.dex` + `scrcpy_lapdock_server.py` 常駐基盤 (`linux-lapdock`)

### Task 1.1: `tools/window_mgr/WindowMgrServer.java` & `build.sh`
- **新規作成**:
  - `tools/window_mgr/WindowMgrServer.java`（Java 11, 標準ライブラリ + Android リフレクションのみ、外部依存ゼロ）
  - `tools/window_mgr/build.sh`（Docker `ghcr.io/cirruslabs/android-sdk:36` で `javac --release 11` + `d8` → `window_mgr.dex` 生成）
- **実装機能**:
  - `ServerSocket(27190, 50, InetAddress.getByName("127.0.0.1"))` の軽量マルチスレッド HTTP/JSON サーバー
  - `GET /health`
  - `GET /state`（`dumpsys activity containers` / `dumpsys display` + `IActivityTaskManager` で displayId, 解像度, workArea, titleBarHeightPx, focusedTaskId, tasks[] を返す）
  - `POST /workarea`（メモリ保持 + JSON 応答）
  - `POST /display/freeform`（`cmd window set-display-windowing-mode -d <id> 5`）
  - `POST /task/resize`（`am task resize <id> <l> <t> <r> <b>` / `IActivityTaskManager.resizeTask`）
  - `POST /task/focus`, `POST /task/minimize`, `POST /task/close`, `POST /task/launch`
- **検証ゲート**:
  - `bash tools/window_mgr/build.sh` 成功（`window_mgr.dex` 生成）
  - S24 FE 実機へ `adb push` して起動 → `GET /health`, `GET /state`, `POST /display/freeform`, `POST /task/resize` の実機応答と `dumpsys activity containers` での bounds 変化を確認

### Task 1.2: `scrcpy_lapdock_server.py` + `tests/test_scrcpy_lapdock_server.py`
- **変更**:
  - `build_labwc_command`: デフォルトで `--no-vd-system-decorations` を付与（`keep_vd_system_decorations: bool = False` で切替可）
  - `--window-mgr-dex-path`（既定 `/opt/linux-lapdock/window_mgr.dex`）および `--window-mgr-port`（既定 `27190`）引数追加
  - 接続時に `window_mgr.dex` を `/data/local/tmp/window_mgr.dex` へ push し、専用バックグラウンドスレッドで `WindowMgrServer` を起動・生存監視し、仮想ディスプレイ検出時に `POST /display/freeform` と `EtherealLapdock` デスクトップサービス起動インテントを送信
- **検証ゲート**:
  - `PYTHONPATH=. pytest -q` 全 PASS

---

## Milestone 2: `EtherealWindow` タイル・スナップエンジン (`~/workspace/ethereal-window`)

### Task 2.1: `TileSnapPlanner.kt` + `TileSnapPlannerTest.kt`
- **新規作成**:
  - `app/src/main/java/jp/kirin/ethereal/window/TileSnapPlanner.kt`
  - `app/src/test/java/jp/kirin/ethereal/window/TileSnapPlannerTest.kt`
- **実装機能**:
  - `TileRect(left, top, right, bottom)`, `TileSnapAction` (`LEFT`, `RIGHT`, `UP`, `DOWN`, `TOP_LEFT`, `TOP_RIGHT`, `BOTTOM_LEFT`, `BOTTOM_RIGHT`, `MAXIMIZE`, `RESTORE`, `MINIMIZE`)
  - 作業領域 `workArea` と `titleBarHeightPx`・`gapPx` を差し引いた正確なタイル矩形計算
  - Windows 11 風の状態遷移（左/右半分 → 上下で 1/4 → 最大化/復元 → 最小化）
  - 下タスクバー・左タスクバー両方の `workArea` に対する単体テスト全パターン

### Task 2.2: `WindowMgrClient.kt` + `WindowSnapAccessibilityService.kt` + `AndroidManifest.xml`
- **新規作成/変更**:
  - `WindowMgrClient.kt`: `127.0.0.1:27190` との軽量 HTTP 通信（`HttpURLConnection`、外部ライブラリ不要）
  - `WindowSnapAccessibilityService.kt`:
    - `onKeyEvent` 時にフォーカスウィンドウの `displayId` を判定し、仮想ディスプレイ（`displayId != 0`）かつ `window_mgr` 稼働時は `TileSnapPlanner` 経由で `resizeTask` / `minimizeTask` を実行（Display 0 は従来通り）
    - BroadcastReceiver で `jp.kirin.ethereal.window.ACTION_SNAP_TASK`（`taskId`, `action`, `displayId`）を受信して `TileSnapPlanner` を実行
    - タスクごとの `previousBounds` をメモリ保持して復元に対応
  - `AndroidManifest.xml`: `INTERNET` 権限・`usesCleartextTraffic="true"`（または `network_security_config` で `127.0.0.1` 許可）追加
- **検証ゲート**:
  - Docker SDK 36 で `:app:testDebugUnitTest :app:assembleRelease` 成功
  - S24 FE へインストールし、`adb shell am broadcast -a jp.kirin.ethereal.window.ACTION_SNAP_TASK ...` で仮想ディスプレイ上の実タスクが左半分・右半分・4分割・最大化・最小化に動くことを実証

---

## Milestone 3: `EtherealLapdock` タスクバー UI・スタートメニュー・Lapdock 設定画面 (`linux-lapdock/android-app`)

### Task 3.1: `DesktopPrefs.kt` + `WorkAreaCalculator.kt` + `LapdockWindowMgrClient.kt` + 単体テスト
- **新規作成**:
  - `DesktopPrefs.kt`（`TaskbarPosition.BOTTOM | LEFT`, サイズ, 自動隠蔽, タイトルバー ON/OFF・高さ, ギャップ, ピン留めパッケージ一覧）
  - `WorkAreaCalculator.kt`（仮想ディスプレイ解像度 + タスクバー位置/幅/自動隠蔽 → `workArea` 矩形計算の純粋関数）
  - `LapdockWindowMgrClient.kt`（`127.0.0.1:27190` クライアント）
  - `WorkAreaCalculatorTest.kt`（下/左/自動隠蔽/境界値テスト）

### Task 3.2: `DesktopOverlayService.kt`（タスクバー + スタートメニュー）+ `DesktopSettingsActivity.kt`
- **新規作成/変更**:
  - `DesktopOverlayService.kt`:
    - `DisplayManager` で `scrcpy` 仮想ディスプレイを検知し、`createDisplayContext(display)` で仮想画面専用の `WindowManager` オーバーレイ（`TYPE_APPLICATION_OVERLAY`）を構築
    - Windows 風タスクバー（下＝横長 / 左＝縦長をライブ切替）：スタートボタン、ピン留め＆起動中アプリ一覧（左クリック＝起動/フォーカス/最小化トグル、右クリック・長押し＝ピン留め/スナップ（`EtherealWindow` へ Broadcast）/閉じる）、トレイ（時計・バッテリー・接続バッジ・⚙設定ボタン）
    - 自前スタートメニュー ポップアップ（検索バー・ピン留め・全ランチャーアプリ一覧、`POST /task/launch` で仮想ディスプレイへ Freeform 起動）
    - 仮想ディスプレイの `workArea` を `POST /workarea` へ自動同期
  - `DesktopSettingsActivity.kt`:
    - ⚙ボタン／右クリックから `ActivityOptions.setLaunchDisplayId(virtualDisplayId)` で Lapdock 画面上に直接起動（`MainActivity` からも開ける）
    - タスクバー左/下切替・サイズ・自動隠蔽・タイトルバー設定・ギャップ・`EtherealWindow` 設定起動ボタンを実装し、変更をライブ反映
  - `AndroidManifest.xml`: `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`（または `MAIN/LAUNCHER` queries）, `DesktopOverlayService`, `DesktopSettingsActivity` 登録
- **検証ゲート**:
  - Docker SDK 36 で `:app:testDebugUnitTest :app:assembleRelease` 成功
  - S24 FE 実機インストール＆`SYSTEM_ALERT_WINDOW` 許可＆仮想ディスプレイ上のタスクバー表示・左/下切替・設定画面起動・アプリ起動を確認

---

## Milestone 4: `EtherealLapdock` ミニマルタイトルバー + `tpg1` 配備 + 統合検証

### Task 4.1: `TitleBarOverlayManager.kt`（ミニマルタイトルバー）統合
- **新規作成/変更**:
  - `TitleBarOverlayManager.kt`: `GET /state` の表示中 Freeform タスクそれぞれの上端 `(left, top - titleBarHeightPx, right, top)` にミニマルタイトルバーオーバーレイを追従描画（アプリアイコン・アプリ名・左/右スナップ・最小化・最大化/復元・閉じる）
  - スナップ・最大化ボタンは `EtherealWindow` (`ACTION_SNAP_TASK`) へ Broadcast 委譲、最小化・閉じるは `window_mgr.dex` へ直接送信
  - `DesktopOverlayService.kt` に統合（設定で ON/OFF・高さ変更がライブ反映）
  - 単体テスト（タイトルバー座標計算・重なり防止・非表示タスクのクリーンアップ）追加

### Task 4.2: `tpg1` 配備 + 全体統合実機検証 + 最終コミット＆記録
- `tpg1` へ `scrcpy_lapdock_server.py`, `window_mgr.dex` を配備し、`linux-lapdock-scrcpy.service` 再起動
- S24 FE 実機で以下を一気通貫検証：
  1. DeX (`DexTaskbarWindow` / `SecondaryLauncher`) が一切出ていないこと（`--no-vd-system-decorations`）
  2. `EtherealLapdock` タスクバーが仮想ディスプレイに表示され、左/下切替と `workArea` 同期が動くこと
  3. スタートメニューからアプリ2本を起動 → ミニマルタイトルバーが上端に出ること
  4. `EtherealWindow` 経由で左半分・右半分・4分割・最大化・最小化が正確に動き、タイトルバーが追従すること
  5. Lapdock 画面上で設定画面が開いてライブ反映すること
  6. 外部 BT マウス紐付け・S24 FE 非ロック状態が維持されていること
- 両リポジトリ（`linux-lapdock`, `ethereal-window`）を clean commit し、詳細な進捗レポート＆`keep.py` メモ保存で完了。
