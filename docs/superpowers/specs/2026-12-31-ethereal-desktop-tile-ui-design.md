# Ethereal Desktop Tile UI 設計書 (DeX 非依存・完全自前デスクトップ環境)

- **作成日**: 2026-12-31
- **対象リポジトリ**:
  - `~/workspace/linux-lapdock` (`tpg1` ホストデーモン + `window_mgr.dex` + `EtherealLapdock` Android アプリ)
  - `~/workspace/ethereal-window` (`EtherealWindow` Android アプリ — スナップ動作エンジン)
- **検証実機**: Samsung Galaxy S24 FE (`R5CXB2E939E`, Android 16 / One UI) + ThinkPad (`tpg1`, `labwc + scrcpy 5.2`, `3840x2400`)

---

## 1. ゴールと設計原則

Samsung DeX（`DexTaskbarWindow` / `SecondaryLauncher`）に一切依存せず、`scrcpy --no-vd-system-decorations` で生成した純粋な仮想ディスプレイ（`3840x2400` 等のホスト DRM ネイティブ解像度）上に、**Windows 風タスクバー＋ミニマルタイトルバー＋キーボード主導タイル／スナップ環境**を 100% 自前実装で完結させる。

### 確定した責務分離
1. **`tpg1` + `window_mgr.dex` (`linux-lapdock`)**:
   - 仮想ディスプレイ生成（`--no-vd-system-decorations`）、仮想ディスプレイ単体の Freeform モード化（`set-display-windowing-mode -d <displayId> 5`）、外部 BT マウス自動紐付け（`input_assoc.dex`）。
   - `com.android.shell` 権限で常駐するローカル HTTP/JSON ウィンドウ制御デーモン **`window_mgr.dex`**（`127.0.0.1:27190`）の提供。
2. **`EtherealLapdock` Android アプリ (`linux-lapdock/android-app`)**:
   - 仮想ディスプレイ上の **タスクバー（左/下オプション切替・Windows 風操作感）**、**自前スタートメニュー**、**ミニマルタイトルバー**、および **Lapdock 画面上で直接開いてライブ反映できるデスクトップ設定画面**。
   - スマホ直結 BT マウス（`Naga V2 HS Mouse`）と `tpg1` タッチパッドの両方で同じ仮想画面内からクリック操作できること。
3. **`EtherealWindow` Android アプリ (`~/workspace/ethereal-window`)**:
   - **スナップ動作の唯一の真実（Single Source of Truth）**。
   - `Win + ← / → / ↑ / ↓` キーボードフックおよび `EtherealLapdock` からのスナップ要求 Broadcast（`jp.kirin.ethereal.window.ACTION_SNAP_TASK`）を受け取り、Display 0 では従来の SplitScreen、仮想ディスプレイ（`window_mgr.dex` 稼働時）では **`TileSnapPlanner`** で正確なタイル座標を計算して `window_mgr.dex` へ `POST /task/resize` を実行する。

---

## 2. システムアーキテクチャ & データフロー

```mermaid
flowchart LR
    subgraph TPG1["tpg1 (Linux ホスト)"]
        SVC["scrcpy_lapdock_server.py"]
        LABWC["labwc + scrcpy 5.2\n(--no-vd-system-decorations)"]
    end

    subgraph S24["S24 FE (Android 仮想ディスプレイ 3840x2400)"]
        DEX["window_mgr.dex\n(com.android.shell 常駐\n127.0.0.1:27190 HTTP API)"]
        LAPDOCK["EtherealLapdock\nタスクバー(左/下) +\nスタートメニュー +\nミニマルタイトルバー +\nLapdock設定画面"]
        WINDOW["EtherealWindow\nWin+矢印フック +\nTileSnapPlanner"]
        APPS["各 Android アプリ\n(Freeform タイル配置)"]
    end

    SVC -->|"仮想画面生成 + BTマウス紐付け"| LABWC
    SVC -->|"adb app_process 常駐起動\n+ display windowingMode=5"| DEX
    LAPDOCK -->|"WorkArea登録 / focus / minimize / close / launch"| DEX
    LAPDOCK -->|"ACTION_SNAP_TASK Broadcast"| WINDOW
    WINDOW -->|"GET /state & POST /task/resize"| DEX
    DEX -->|"IActivityTaskManager / am / cmd window"| APPS
```

---

## 3. コンポーネント詳細仕様

### 3.1 `window_mgr.dex` (`linux-lapdock/tools/window_mgr/WindowMgrServer.java`)
- **起動方法**: `CLASSPATH=/data/local/tmp/window_mgr.dex app_process / WindowMgrServer --port 27190`
- **バインド**: `127.0.0.1:27190` のみ（外部 NIC 非公開）。
- **API エンドポイント（JSON）**:
  - `GET /health` → `{"ok": true, "version": "1"}`
  - `GET /state?displayId=<id>`（`displayId` 省略時は最新 `scrcpy` 仮想ディスプレイを自動検出）
    - レスポンス:
      ```json
      {
        "ok": true,
        "displayId": 28,
        "displayWidth": 3840,
        "displayHeight": 2400,
        "workArea": {"left": 0, "top": 0, "right": 3840, "bottom": 2328},
        "titleBarHeightPx": 48,
        "focusedTaskId": 329,
        "tasks": [
          {
            "taskId": 329,
            "packageName": "com.tailscale.ipn",
            "activity": "com.tailscale.ipn/.MainActivity",
            "bounds": {"left": 0, "top": 48, "right": 1920, "bottom": 2328},
            "windowingMode": 5,
            "focused": true,
            "visible": true
          }
        ]
      }
      ```
  - `POST /workarea` — body: `{"displayId": 28, "left": 0, "top": 0, "right": 3840, "bottom": 2328, "titleBarHeightPx": 48}`
  - `POST /display/freeform` — body: `{"displayId": 28}` → 仮想ディスプレイを `windowingMode=5` (Freeform) に設定
  - `POST /task/resize` — body: `{"taskId": 329, "left": 0, "top": 48, "right": 1920, "bottom": 2328}` → Freeform 化を確認し `IActivityTaskManager.resizeTask`（フォールバック `am task resize`）を実行
  - `POST /task/focus` — body: `{"taskId": 329}` → `IActivityTaskManager.setFocusedTask` + `moveTaskToFront`
  - `POST /task/minimize` — body: `{"taskId": 329}` → `IActivityTaskManager.moveTaskToBack`（または非フォーカス/バックグラウンド移動）
  - `POST /task/close` — body: `{"taskId": 329}` → `IActivityTaskManager.removeTask`
  - `POST /task/launch` — body: `{"packageName": "com.microsoft.emmx", "displayId": 28, "bounds": {...}}` → `am start --display <id> --windowingMode 5` で起動し、必要なら指定矩形にリサイズ
- **実機実証済みの Android 16 挙動**:
  - `cmd window set-display-windowing-mode -d <displayId> 5` で仮想ディスプレイ単位で Freeform 化可能。
  - `am start --display <id> --windowingMode 5` と `am task resize <taskId> <l> <t> <r> <b>` が S24 FE 実機（Display 28）で確実に動作することを事前確認済み。

### 3.2 `scrcpy_lapdock_server.py` (`linux-lapdock`)
- `--no-vd-system-decorations` フラグをデフォルト有効化（オプション `--keep-vd-system-decorations` で切替可能）。
- 仮想ディスプレイ生成後、`input_assoc.dex` に加えて `window_mgr.dex` を `/data/local/tmp/window_mgr.dex` へ push し、バックグラウンドスレッドで常駐起動・生存監視（落ちたら自動再起動）および仮想ディスプレイへの `freeform` モード適用を行う。
- `EtherealLapdock` のデスクトップオーバーレイサービス起動インテント（`dev.ethereal.lapdock.ACTION_START_DESKTOP`）を仮想ディスプレイ ID 付きで送信する。

### 3.3 `EtherealWindow` スナップ動作エンジン (`~/workspace/ethereal-window`)
- **`TileSnapPlanner.kt`（純粋ロジック・単体テスト 100% カバー）**:
  - 入力: `action` (`SNAP_LEFT`, `SNAP_RIGHT`, `MAXIMIZE`, `DOWN_ACTION`, `SNAP_TOP_LEFT`, `SNAP_TOP_RIGHT`, `SNAP_BOTTOM_LEFT`, `SNAP_BOTTOM_RIGHT`, `RESTORE`), `currentBounds: TileRect`, `workArea: TileRect`, `titleBarHeightPx: Int`, `gapPx: Int`, `previousBounds: TileRect?`
  - 出力: `TileSnapResult`（`Resize(bounds)` / `Minimize` / `NoOp`）
  - **Windows 11 風スナップ状態遷移**:
    - 作業領域内のタイル有効領域 = `(workArea.left, workArea.top + titleBarHeightPx, workArea.right, workArea.bottom)`（各タイル上端にミニマルタイトルバー用の余白を確保）
    - `SNAP_LEFT`: 左半分（すでに左半分なら維持、右半分なら左半分へ移動）
    - `SNAP_RIGHT`: 右半分
    - `MAXIMIZE` (`Win + ↑`): 左半分にいる時は **左上 1/4**、右半分にいる時は **右上 1/4**、1/4 または通常時は **最大化（WorkArea 全体）**
    - `DOWN_ACTION` (`Win + ↓`): 最大化中なら **復元**（`previousBounds` または中央 70%）、左半分にいる時は **左下 1/4**、右半分にいる時は **右下 1/4**、1/4 または復元済みなら **最小化**
- **`WindowMgrClient.kt`**: `127.0.0.1:27190` への非同期 HTTP クライアント（タイムアウト 400ms、失敗時は例外を握りつぶしてフォールバック／エラー通知）。
- **`WindowSnapAccessibilityService.kt`**:
  - `onKeyEvent` でショートカット検知時、フォーカスウィンドウの `displayId` を確認（`displayId != Display.DEFAULT_DISPLAY` かつ `WindowMgrClient.isAvailable()` が true なら仮想ディスプレイ用 `TileSnapPlanner` を実行、そうでなければ従来の Display 0 SplitScreen を実行）。
  - BroadcastReceiver で `jp.kirin.ethereal.window.ACTION_SNAP_TASK`（extras: `taskId`, `action`, `displayId`）を受け取り、同じ `TileSnapPlanner` 経由で `EtherealLapdock` のタイトルバー／タスクバー右クリックからのスナップ指示も一元処理する。

### 3.4 `EtherealLapdock` デスクトップ UI (`linux-lapdock/android-app`)
- **`DesktopPrefs.kt`**:
  - `taskbarPosition`: `BOTTOM` (デフォルト) | `LEFT`
  - `taskbarSizeDp`: 44〜64（デフォルト 52dp）
  - `taskbarAutoHide`: `Boolean`（デフォルト `false`）
  - `titleBarEnabled`: `Boolean`（デフォルト `true`）
  - `titleBarHeightDp`: 28〜40（デフォルト 32dp）
  - `tileGapPx`: 0〜16（デフォルト 4px）
  - `pinnedPackages`: `List<String>`（デフォルト: 主要アプリ数個）
- **`DesktopOverlayService.kt`**（Foreground Service + `DisplayManager.DisplayListener`）:
  - `scrcpy` 仮想ディスプレイを自動検出し、`createDisplayContext(display)` 上の `WindowManager`（`TYPE_APPLICATION_OVERLAY`）に以下を描画する（Display 0 には一切出さない）。
  - **タスクバー（Windows ツールバー風）**:
    - 位置設定（`BOTTOM`＝横長 / `LEFT`＝縦長）に応じてレイアウト方向を動的切替し、`POST /workarea` で即座に `window_mgr.dex` へ反映。
    - 左端/上端: **スタートボタン**（押すと自前スタートメニューをポップアップ）
    - 中央: **ピン留め＆起動中アプリ一覧**（アプリアイコン＋アクティブインジケータ。左クリック＝未起動なら起動／非フォーカスならフォーカス／フォーカス中なら最小化トグル。右クリック or 長押し＝コンテキストメニュー：ピン留め切替・左/右/最大化スナップ（`EtherealWindow` へ Broadcast）・閉じる）
    - 右端/下端: **システムトレイ**（時計・バッテリー残量・IME/接続状態バッジ・⚙設定ボタン）
  - **自前スタートメニュー ポップアップ**:
    - 検索ボックス（インクリメンタル絞り込み＋Enter起動）＋ピン留めグリッド＋全インストール済みランチャーアプリ一覧。選択すると `POST /task/launch` で仮想ディスプレイに Freeform 起動。
  - **ミニマルタイトルバー オーバーレイ**:
    - `GET /state` を 300ms〜500ms ポーリング（または操作直後に即時更新）し、仮想ディスプレイ上で表示中（`visible=true`）の各 Freeform タスクの上端 `(bounds.left, bounds.top - titleBarHeightPx, bounds.right, bounds.top)` に細いバーを描画。
    - 内容: アプリアイコン・アプリ名・左/右スナップ小ボタン・最小化・最大化/復元・閉じる（スナップ/最大化は `EtherealWindow` の `ACTION_SNAP_TASK` Broadcast へ委譲）。
- **`DesktopSettingsActivity.kt`**:
  - タスクバーの⚙ボタン・右クリック「タスクバー設定」から `ActivityOptions.setLaunchDisplayId(virtualDisplayId)` で **Lapdock 画面上に直接開く**（スマホ本体 `MainActivity` からも同じ画面を開ける）。
  - 全設定項目（タスクバー左/下切替・サイズ・自動隠蔽・タイトルバー ON/OFF・高さ・ギャップ・ピン留め管理）を変更すると即座にライブ反映。
  - 「スナップ設定 (`EtherealWindow`) を開く」ボタンで `EtherealWindow` の `MainActivity` も仮想ディスプレイ上へ直接起動可能。

---

## 4. エラー処理・安全策

- **権限・フォールバック**:
  - `SYSTEM_ALERT_WINDOW` 未許可時は設定画面への誘導＋`adb shell appops set dev.ethereal.lapdock SYSTEM_ALERT_WINDOW allow` で自動許可可能。
  - `window_mgr.dex` 切断時はタスクバーのトレイバッジを警告表示にし、3秒間隔で自動再接続。
- **スマホ本体（Display 0）非干渉**:
  - 仮想ディスプレイが存在しない時・Display 0 操作時は、オーバーレイを生成せず、`EtherealWindow` も既存の Display 0 SplitScreen 動作を 100% 維持する。
- **ロック防止（長時間検証時）**:
  - 検証中は `screen_off_timeout` / `lock_screen_lock_after_timeout` を延長維持し、ロック画面が出ない状態を保つ。

---

## 5. テスト・検証ゲート

1. **M1 ゲート**: `window_mgr.dex` ビルド成功 + `pytest` 全 PASS + S24 FE 実機で `curl http://127.0.0.1:27190/state` と `POST /task/resize` で実タスク座標変化を確認。
2. **M2 ゲート**: `EtherealWindow` の `TileSnapPlannerTest` / `ShortcutLogicTest` 全 PASS + APK ビルド成功 + S24 FE 実機インストール＆`ACTION_SNAP_TASK` / `Win+矢印` で仮想ディスプレイ上タスクが左右2分割・4分割・最大化・最小化することを確認。
3. **M3 ゲート**: `EtherealLapdock` の `DesktopPrefsTest` / `WorkAreaCalculatorTest` 全 PASS + APK ビルド成功 + S24 FE 実機で仮想ディスプレイ上にタスクバー表示・左/下切替・スタートメニュー起動・Lapdock 上設定画面表示を確認。
4. **M4 ゲート**: ミニマルタイトルバー表示・ボタン操作（スナップ→`EtherealWindow` 委譲・最小化・閉じる）＋ `tpg1` 常駐サービス配備＋全体統合動作確認＋両リポジトリの clean commit 完了。
