package dev.ethereal.lapdock

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.ethereal.lapdock.window.RotationOverlayService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

open class DesktopOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "ethereal_desktop_overlay"
        private const val NOTIF_ID = 2002
        const val EXTRA_DISPLAY_ID = "display_id"
        const val ACTION_TOGGLE_START_MENU = "dev.ethereal.lapdock.ACTION_TOGGLE_START_MENU"
        const val ACTION_CYCLE_TASK = "dev.ethereal.lapdock.ACTION_CYCLE_TASK"
        const val ACTION_SNAP_FOCUSED_TASK = "dev.ethereal.lapdock.ACTION_SNAP_FOCUSED_TASK"
        const val ACTION_TOGGLE_RECENTS = "dev.ethereal.lapdock.ACTION_TOGGLE_RECENTS"
        const val ACTION_SHOW_NOTICE = "dev.ethereal.lapdock.ACTION_SHOW_NOTICE"
    }

    protected open val isMainDisplayInstance: Boolean get() = false
    protected open val notificationId: Int get() = NOTIF_ID

    protected open fun resolveTargetDisplay(dm: DisplayManager, requestedDisplayId: Int): Display? =
        if (requestedDisplayId > 0) {
            dm.getDisplay(requestedDisplayId)
        } else {
            dm.displays
                .filter { it.displayId != Display.DEFAULT_DISPLAY }
                .maxByOrNull { it.displayId }
        }

    private data class LauncherApp(
        val packageName: String,
        val label: String,
    )

    private sealed interface ToolbarEntry {
        data class App(val pkg: String) : ToolbarEntry
        data class Link(val link: TaskbarLink) : ToolbarEntry
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val client = LapdockWindowMgrClient()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    private var targetDisplayId: Int = -1
    private var displayCtx: Context? = null
    private var displayWm: WindowManager? = null
    private var displayWidth: Int = 3840
    private var displayHeight: Int = 2400

    private var taskbarRoot: ViewGroup? = null
    private var autoHideTriggerView: View? = null
    private var appContainer: LinearLayout? = null
    private var toolbarContainer: LinearLayout? = null
    private var toolbarSeparatorView: View? = null
    private var toolbarBoxesContainer: LinearLayout? = null
    private var folderBrowserView: View? = null
    private var folderBrowserRequestSeq: Int = 0
    private var taskbarLayoutParams: WindowManager.LayoutParams? = null
    private val appLabelCache = HashMap<String, String>()
    private var manualTaskOrder: List<String> = emptyList()
    private var isDraggingTaskbar: Boolean = false
    private var lastContextMenuShownMs: Long = 0L
    private var lastToolbarVisiblePackages: List<String> = emptyList()
    private var lastOrderedRunningPackages: List<String> = emptyList()
    private var clockView: TextView? = null
    private var batteryView: TextView? = null
    private var statusDot: View? = null

    private var startMenuView: View? = null
    private var recentsPanelView: View? = null
    private var taskSwitcherHudView: View? = null
    private var noticeHudView: View? = null
    private var titleBarManager: TitleBarOverlayManager? = null
    private var lastState: DesktopState? = null
    private var lastLaunchedHomePkg: String? = null
    private var cachedApps: List<LauncherApp> = emptyList()
    private var prefsReceiverRegistered = false
    private var shortcutReceiverRegistered = false
    private var pollingActive = false

    private val hideHudRunnable = Runnable { removeTaskSwitcherHud() }
    private val hideNoticeRunnable = Runnable { removeNoticeHud() }
    private val autoHideCollapseRunnable = Runnable {
        if (prefTaskbarAutoHide() && startMenuView == null && recentsPanelView == null) {
            taskbarRoot?.visibility = View.GONE
        }
    }

    private val systemShortcutReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isMainDisplayInstance) return
            when (intent?.action) {
                ACTION_TOGGLE_START_MENU -> mainHandler.post { toggleStartMenu() }
                ACTION_CYCLE_TASK -> {
                    val reverse = intent.getBooleanExtra("reverse", false)
                    mainHandler.post { cycleFocusedTask(reverse) }
                }
                ACTION_SNAP_FOCUSED_TASK -> {
                    val action = intent.getStringExtra("action") ?: return
                    mainHandler.post { snapFocusedTask(action) }
                }
                ACTION_TOGGLE_RECENTS -> mainHandler.post { toggleRecentsPanel() }
                ACTION_SHOW_NOTICE -> {
                    val text = intent.getStringExtra("text") ?: return
                    mainHandler.post { showNoticeHud(text) }
                }
            }
        }
    }

    private val prefsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DesktopPrefs.ACTION_PREFS_CHANGED) return
            mainHandler.post {
                if (isMainDisplayInstance && !DesktopPrefs.mainDisplayOverlay(this@DesktopOverlayService)) {
                    stopSelf()
                    return@post
                }
                rebuildTaskbar()
                titleBarManager?.invalidateBars()
                lastState?.let { st ->
                    val enabled = DesktopPrefs.titleBarEnabled(this@DesktopOverlayService)
                    val titleBarPx = if (enabled) {
                        dpToPx(DesktopPrefs.titleBarHeightDp(this@DesktopOverlayService))
                    } else {
                        0
                    }
                    titleBarManager?.update(st, enabled, titleBarPx)
                }
                ensureHomeAppFullscreen(force = false)
                if (!isMainDisplayInstance) MainDisplayOverlayService.sync(this@DesktopOverlayService)
            }
        }
    }

    private fun currentTitleBarPx(): Int = if (DesktopPrefs.titleBarEnabled(this)) {
        dpToPx(DesktopPrefs.titleBarHeightDp(this))
    } else {
        0
    }

    private fun computeCurrentWorkArea(): WorkAreaRect {
        val pos = prefTaskbarPosition()
        val barPx = dpToPx(prefTaskbarSizeDp(pos))
        val autoHide = prefTaskbarAutoHide()
        return WorkAreaCalculator.compute(
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            position = pos,
            taskbarSizePx = barPx,
            autoHide = autoHide,
        )
    }

    /**
     * 本体画面の回転などで対象ディスプレイの実サイズが変わっていたら
     * displayWidth/displayHeight を更新して true を返す (メイン画面の回転追従)。
     */
    private fun refreshDisplaySizeIfChanged(): Boolean {
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val d = dm.getDisplay(targetDisplayId) ?: return false
        val sz = Point()
        @Suppress("DEPRECATION")
        d.getRealSize(sz)
        if (sz.x <= 0 || sz.y <= 0) return false
        if (sz.x == displayWidth && sz.y == displayHeight) return false
        displayWidth = sz.x
        displayHeight = sz.y
        return true
    }

    private fun reapplyTitleBars() {
        lastState?.let { st ->
            val enabled = DesktopPrefs.titleBarEnabled(this)
            val titleBarPx = if (enabled) dpToPx(DesktopPrefs.titleBarHeightDp(this)) else 0
            titleBarManager?.update(st, enabled, titleBarPx)
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!pollingActive) return
            if (refreshDisplaySizeIfChanged()) {
                // 回転で表示サイズが変わった: タスクバーを作り直し、作業領域も新しい寸法で再通知する
                rebuildTaskbar()
                titleBarManager?.invalidateBars()
                reapplyTitleBars()
            }
            ioExecutor.execute {
                val raw = client.fetchState(targetDisplayId)
                val st = if (raw != null && targetDisplayId >= 0 && displayWidth > 0 && displayHeight > 0) {
                    val expectedWa = computeCurrentWorkArea()
                    val expectedTb = currentTitleBarPx()
                    if (raw.workArea != expectedWa || raw.titleBarHeightPx != expectedTb) {
                        client.postWorkArea(targetDisplayId, expectedWa, expectedTb)
                    }
                    raw.copy(workArea = expectedWa, titleBarHeightPx = expectedTb)
                } else {
                    raw
                }
                mainHandler.post {
                    lastState = st
                    updateTaskbarState(st)
                }
            }
            mainHandler.postDelayed(this, 600L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(notificationId, buildNotification("Ethereal Desktop 待機中"))
        if (!prefsReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                prefsReceiver,
                IntentFilter(DesktopPrefs.ACTION_PREFS_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            prefsReceiverRegistered = true
        }
        if (!shortcutReceiverRegistered) {
            val sysFilter = IntentFilter().apply {
                addAction(ACTION_TOGGLE_START_MENU)
                addAction(ACTION_CYCLE_TASK)
                addAction(ACTION_SNAP_FOCUSED_TASK)
                addAction(ACTION_TOGGLE_RECENTS)
                addAction(ACTION_SHOW_NOTICE)
            }
            ContextCompat.registerReceiver(
                this,
                systemShortcutReceiver,
                sysFilter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            shortcutReceiverRegistered = true
        }
        ioExecutor.execute {
            cachedApps = queryLauncherApps()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reqId = intent?.getIntExtra(EXTRA_DISPLAY_ID, -1) ?: -1
        attachToVirtualDisplay(reqId)
        return START_STICKY
    }

    override fun onDestroy() {
        pollingActive = false
        mainHandler.removeCallbacksAndMessages(null)
        if (prefsReceiverRegistered) {
            runCatching { unregisterReceiver(prefsReceiver) }
            prefsReceiverRegistered = false
        }
        if (shortcutReceiverRegistered) {
            runCatching { unregisterReceiver(systemShortcutReceiver) }
            shortcutReceiverRegistered = false
        }
        titleBarManager?.clear()
        titleBarManager = null
        removeTaskSwitcherHud()
        removeNoticeHud()
        removeRecentsPanel()
        removeStartMenu()
        removeAutoHideTrigger()
        removeTaskbar()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun attachToVirtualDisplay(requestedDisplayId: Int) {
        if (!Settings.canDrawOverlays(this)) return
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val display = resolveTargetDisplay(dm, requestedDisplayId) ?: return

        targetDisplayId = display.displayId
        val size = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        displayWidth = if (size.x > 0) size.x else 3840
        displayHeight = if (size.y > 0) size.y else 2400

        titleBarManager?.clear()
        displayCtx = createDisplayContext(display)
        displayWm = displayCtx?.getSystemService(WINDOW_SERVICE) as? WindowManager
        val ctx = displayCtx
        val wm = displayWm
        if (ctx != null && wm != null) {
            titleBarManager = TitleBarOverlayManager(
                serviceContext = this,
                displayContext = ctx,
                windowManager = wm,
                client = client,
                ioExecutor = ioExecutor,
                displayId = targetDisplayId,
            )
        }

        rebuildTaskbar()
        ensureHomeAppFullscreen(force = true)
        if (!pollingActive) {
            pollingActive = true
            mainHandler.post(pollRunnable)
        }
        // ラップドック側インスタンス起動時に、メイン画面オーバーレイ (トグルON) も立ち上げておく。
        // MY_PACKAGE_REPLACED 等のブロードキャストからは背景起動制限で開始できないことがあるため。
        if (!isMainDisplayInstance) MainDisplayOverlayService.sync(this)
    }

    private fun dpToPx(dp: Int): Int {
        val density = displayCtx?.resources?.displayMetrics?.density ?: resources.displayMetrics.density
        return (dp * density).toInt().coerceAtLeast(1)
    }

    private fun prefTaskbarPosition(): TaskbarPosition = DesktopPrefs.taskbarPosition(this, isMainDisplayInstance)
    private fun prefTaskbarSizeDp(pos: TaskbarPosition): Int = DesktopPrefs.taskbarSizeDp(this, pos, isMainDisplayInstance)
    private fun prefTaskbarAutoHide(): Boolean = DesktopPrefs.taskbarAutoHide(this, isMainDisplayInstance)
    // ピン留めアプリ領域の最大長(px)。0 = 自動 (WRAP_CONTENT)。
    // メイン画面では画面幅/高さの 45% を上限にする。上限が無いとピン留めが並んで
    // 内容が画面幅を超え、中央寄せオフセットが負になって ⊞/❐ が左外へ切れる。
    private fun prefToolbarLengthPx(): Int {
        if (isMainDisplayInstance) {
            val pos = prefTaskbarPosition()
            val span = if (pos == TaskbarPosition.LEFT) displayHeight else displayWidth
            return (span * 45 / 100).coerceAtLeast(dpToPx(96))
        }
        val dp = DesktopPrefs.taskbarToolbarLengthDp(this)
        return if (dp > 0) dpToPx(dp) else 0
    }

    private fun rebuildTaskbar() {
        val ctx = displayCtx ?: return
        val wm = displayWm ?: return
        mainHandler.removeCallbacks(autoHideCollapseRunnable)
        removeRecentsPanel()
        removeStartMenu()
        removeFolderBrowser()
        removeAutoHideTrigger()
        removeTaskbar()

        val pos = prefTaskbarPosition()
        val barPx = dpToPx(prefTaskbarSizeDp(pos))
        val autoHide = prefTaskbarAutoHide()
        val titleBarPx = if (DesktopPrefs.titleBarEnabled(this)) {
            dpToPx(DesktopPrefs.titleBarHeightDp(this))
        } else {
            0
        }

        val workArea = WorkAreaCalculator.compute(
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            position = pos,
            taskbarSizePx = barPx,
            autoHide = autoHide,
        )
        val allowOnSettings = DesktopPrefs.allowOverlayOnSettings(this)
        val naturalScroll = DesktopPrefs.touchpadNaturalScroll(this)
        ioExecutor.execute {
            client.postWorkArea(targetDisplayId, workArea, titleBarPx)
            client.setAllowOverlayOnSettings(allowOnSettings)
            client.setHostNaturalScroll(naturalScroll)
        }

        val isHorizontal = pos != TaskbarPosition.LEFT
        val root = LinearLayout(ctx).apply {
            orientation = if (isHorizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.argb(236, 18, 23, 28))
            setPadding(dpToPx(6), dpToPx(4), dpToPx(6), dpToPx(4))
        }

        val startBtn = TextView(ctx).apply {
            text = "⊞"
            textSize = 20f
            setTextColor(Color.parseColor("#3FB8C9"))
            gravity = Gravity.CENTER
            val sz = dpToPx(40)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                if (isHorizontal) rightMargin = dpToPx(6) else bottomMargin = dpToPx(6)
            }
            background = pillDrawable(Color.parseColor("#24303B"), dpToPx(8))
            setOnClickListener { toggleStartMenu() }
            setOnLongClickListener {
                showTaskbarContextMenu(this)
                true
            }
            setOnGenericMotionListener { v, event ->
                if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                    event.actionButton == MotionEvent.BUTTON_SECONDARY
                ) {
                    showTaskbarContextMenu(v)
                    true
                } else {
                    false
                }
            }
        }
        root.addView(startBtn)

        val recentsBtn = TextView(ctx).apply {
            text = "❐"
            textSize = 18f
            setTextColor(Color.parseColor("#CBD5DF"))
            gravity = Gravity.CENTER
            val sz = dpToPx(38)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                if (isHorizontal) rightMargin = dpToPx(6) else bottomMargin = dpToPx(6)
            }
            background = pillDrawable(Color.parseColor("#24303B"), dpToPx(8))
            setOnClickListener { toggleRecentsPanel() }
        }
        root.addView(recentsBtn)

        val toolbarEnabledNow = DesktopPrefs.taskbarToolbarEnabled(this)
        val toolbarLengthPx = prefToolbarLengthPx()
        val toolbarBar = LinearLayout(ctx).apply {
            orientation = if (isHorizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
            visibility = if (toolbarEnabledNow) View.VISIBLE else View.GONE
        }
        toolbarBar.layoutParams = if (isHorizontal) {
            LinearLayout.LayoutParams(
                if (toolbarLengthPx > 0) toolbarLengthPx else ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        } else {
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (toolbarLengthPx > 0) toolbarLengthPx else ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        root.addView(toolbarBar)
        toolbarContainer = toolbarBar

        val separator = TaskbarUiHelper.createSeparatorView(
            ctx = ctx,
            isHorizontal = isHorizontal,
            locked = DesktopPrefs.taskbarLocked(this),
            dpToPx = ::dpToPx,
        )
        separator.visibility = if (toolbarEnabledNow) View.VISIBLE else View.GONE
        separator.setOnGenericMotionListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                showTaskbarContextMenu(v)
                true
            } else {
                false
            }
        }
        attachSeparatorDragListener(separator, toolbarBar, isHorizontal)
        root.addView(separator)
        toolbarSeparatorView = separator

        val linkToolbarsBar = LinearLayout(ctx).apply {
            orientation = if (isHorizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
        }
        root.addView(linkToolbarsBar)
        toolbarBoxesContainer = linkToolbarsBar

        val appsLinear = LinearLayout(ctx).apply {
            orientation = if (isHorizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
        }
        val scroller: View = if (isHorizontal) {
            HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(appsLinear)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
        } else {
            ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                addView(appsLinear)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
        }
        attachTaskbarContextMenuTrigger(root)
        attachTaskbarContextMenuTrigger(recentsBtn, allowLongClick = true)
        attachTaskbarContextMenuTrigger(toolbarBar)
        attachTaskbarContextMenuTrigger(scroller)
        attachTaskbarContextMenuTrigger(appsLinear)
        root.addView(scroller)
        appContainer = appsLinear

        val tray = LinearLayout(ctx).apply {
            orientation = if (isHorizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dpToPx(4), dpToPx(2), dpToPx(4), dpToPx(2))
        }
        attachTaskbarContextMenuTrigger(tray, allowLongClick = true)

        val dot = View(ctx).apply {
            val sz = dpToPx(8)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                if (isHorizontal) rightMargin = dpToPx(6) else bottomMargin = dpToPx(6)
            }
            background = pillDrawable(Color.parseColor("#7AD4A6"), dpToPx(4))
        }
        statusDot = dot
        tray.addView(dot)

        val batt = TextView(ctx).apply {
            text = "${readBatteryPct()}%"
            textSize = 11f
            setTextColor(Color.parseColor("#B8C5D0"))
            gravity = Gravity.CENTER
            setPadding(dpToPx(4), dpToPx(2), dpToPx(4), dpToPx(2))
        }
        batteryView = batt
        tray.addView(batt)

        val clk = TextView(ctx).apply {
            text = timeFmt.format(Date())
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dpToPx(4), dpToPx(2), dpToPx(4), dpToPx(2))
        }
        clockView = clk
        attachTaskbarContextMenuTrigger(batt, allowLongClick = true)
        attachTaskbarContextMenuTrigger(clk, allowLongClick = true)
        tray.addView(clk)

        val settingsBtn = TextView(ctx).apply {
            text = "⚙"
            textSize = 17f
            setTextColor(Color.parseColor("#3FB8C9"))
            gravity = Gravity.CENTER
            val sz = dpToPx(34)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                if (isHorizontal) leftMargin = dpToPx(4) else topMargin = dpToPx(4)
            }
            background = pillDrawable(Color.parseColor("#24303B"), dpToPx(6))
            setOnClickListener { openDesktopSettingsOnLapdock() }
        }
        tray.addView(settingsBtn)

        val showDesktopBtn = TextView(ctx).apply {
            text = "▭"
            textSize = 14f
            setTextColor(Color.parseColor("#8A97A3"))
            gravity = Gravity.CENTER
            val w = if (isHorizontal) dpToPx(22) else dpToPx(34)
            val h = if (isHorizontal) dpToPx(34) else dpToPx(22)
            layoutParams = LinearLayout.LayoutParams(w, h).apply {
                if (isHorizontal) leftMargin = dpToPx(4) else topMargin = dpToPx(4)
            }
            background = pillDrawable(Color.parseColor("#24303B"), dpToPx(4))
            setOnClickListener {
                removeStartMenu()
                ensureHomeAppFullscreen(force = true)
            }
        }
        tray.addView(showDesktopBtn)
        root.addView(tray)

        val params = WindowManager.LayoutParams(
            if (isHorizontal) WindowManager.LayoutParams.MATCH_PARENT else barPx,
            if (isHorizontal) barPx else WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = when (pos) {
                TaskbarPosition.BOTTOM -> Gravity.BOTTOM or Gravity.START
                TaskbarPosition.TOP -> Gravity.TOP or Gravity.START
                TaskbarPosition.LEFT -> Gravity.START or Gravity.TOP
            }
        }
        taskbarLayoutParams = params

        val frameRoot = FrameLayout(ctx).apply {
            addView(
                root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        val edgeHandlePx = dpToPx(6)
        val edgeHandle = View(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        val edgeHandleParams = when (pos) {
            TaskbarPosition.BOTTOM -> FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                edgeHandlePx,
                Gravity.TOP,
            )
            TaskbarPosition.TOP -> FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                edgeHandlePx,
                Gravity.BOTTOM,
            )
            TaskbarPosition.LEFT -> FrameLayout.LayoutParams(
                edgeHandlePx,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END,
            )
        }
        attachEdgeResizeListener(edgeHandle, frameRoot, params, wm, pos)
        frameRoot.addView(edgeHandle, edgeHandleParams)

        if (autoHide) {
            frameRoot.visibility = View.GONE
            frameRoot.setOnHoverListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                        mainHandler.removeCallbacks(autoHideCollapseRunnable)
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        scheduleAutoHideCollapse()
                    }
                }
                false
            }
        }

        runCatching {
            wm.addView(frameRoot, params)
            taskbarRoot = frameRoot
            updateTaskbarState(lastState)
        }

        if (autoHide) {
            addAutoHideTrigger(ctx, wm, pos)
        }
    }

    private fun addAutoHideTrigger(ctx: Context, wm: WindowManager, pos: TaskbarPosition) {
        val isHorizontal = pos != TaskbarPosition.LEFT
        val edgePx = dpToPx(8)
        val trigger = View(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnHoverListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                    event.actionMasked == MotionEvent.ACTION_HOVER_MOVE
                ) {
                    revealAutoHiddenTaskbar()
                }
                false
            }
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    revealAutoHiddenTaskbar()
                }
                false
            }
        }
        val lp = WindowManager.LayoutParams(
            if (isHorizontal) WindowManager.LayoutParams.MATCH_PARENT else edgePx,
            if (isHorizontal) edgePx else WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = when (pos) {
                TaskbarPosition.BOTTOM -> Gravity.BOTTOM or Gravity.START
                TaskbarPosition.TOP -> Gravity.TOP or Gravity.START
                TaskbarPosition.LEFT -> Gravity.START or Gravity.TOP
            }
        }
        runCatching {
            wm.addView(trigger, lp)
            autoHideTriggerView = trigger
        }
    }

    private fun revealAutoHiddenTaskbar() {
        mainHandler.removeCallbacks(autoHideCollapseRunnable)
        taskbarRoot?.visibility = View.VISIBLE
        scheduleAutoHideCollapse()
    }

    private fun scheduleAutoHideCollapse() {
        if (!prefTaskbarAutoHide()) return
        mainHandler.removeCallbacks(autoHideCollapseRunnable)
        mainHandler.postDelayed(autoHideCollapseRunnable, 2500L)
    }

    private fun attachEdgeResizeListener(
        edgeHandle: View,
        frameRoot: FrameLayout,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
        pos: TaskbarPosition,
    ) {
        val density = displayCtx?.resources?.displayMetrics?.density ?: resources.displayMetrics.density
        var startCoord = 0f
        var startSizeDp = prefTaskbarSizeDp(pos)
        var liveSizeDp = startSizeDp
        var resizing = false

        edgeHandle.setOnTouchListener { v, event ->
            if (DesktopPrefs.taskbarLocked(this)) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startCoord = if (pos == TaskbarPosition.LEFT) event.rawX else event.rawY
                    startSizeDp = prefTaskbarSizeDp(pos)
                    liveSizeDp = startSizeDp
                    resizing = true
                    isDraggingTaskbar = true
                    v.setBackgroundColor(Color.argb(120, 63, 184, 201))
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!resizing) return@setOnTouchListener false
                    val current = if (pos == TaskbarPosition.LEFT) event.rawX else event.rawY
                    val deltaPx = (current - startCoord).toInt()
                    val nextDp = TaskbarLayoutModel.computeResizedBarDp(pos, startSizeDp, deltaPx, density)
                    if (nextDp != liveSizeDp) {
                        liveSizeDp = nextDp
                        val nextPx = dpToPx(liveSizeDp)
                        if (pos == TaskbarPosition.LEFT) {
                            params.width = nextPx
                        } else {
                            params.height = nextPx
                        }
                        runCatching { wm.updateViewLayout(frameRoot, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!resizing) return@setOnTouchListener false
                    resizing = false
                    isDraggingTaskbar = false
                    v.setBackgroundColor(Color.TRANSPARENT)
                    if (liveSizeDp != startSizeDp) {
                        DesktopPrefs.setTaskbarSizeDp(this, liveSizeDp, isMainDisplayInstance)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun attachSeparatorDragListener(
        separator: View,
        toolbarBar: LinearLayout,
        isHorizontal: Boolean,
    ) {
        val density = displayCtx?.resources?.displayMetrics?.density ?: resources.displayMetrics.density
        val touchSlop = android.view.ViewConfiguration.get(separator.context).scaledTouchSlop.coerceAtLeast(8)
        val longPressTimeout = android.view.ViewConfiguration.getLongPressTimeout().toLong()
        var startCoord = 0f
        var startLengthPx = 0
        var liveLengthDp = 0
        var dragging = false
        var longPressed = false
        var lastTapMs = 0L

        val longPressRunnable = Runnable {
            if (!dragging) {
                longPressed = true
                showTaskbarContextMenu(separator)
            }
        }

        separator.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                        showTaskbarContextMenu(v)
                        return@setOnTouchListener true
                    }
                    startCoord = if (isHorizontal) event.rawX else event.rawY
                    startLengthPx = if (isHorizontal) toolbarBar.width else toolbarBar.height
                    liveLengthDp = (startLengthPx / density).toInt()
                    dragging = false
                    longPressed = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, longPressTimeout)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (longPressed || DesktopPrefs.taskbarLocked(this)) return@setOnTouchListener true
                    val current = if (isHorizontal) event.rawX else event.rawY
                    val deltaPx = (current - startCoord).toInt()
                    if (!dragging && kotlin.math.abs(deltaPx) > touchSlop) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        dragging = true
                        isDraggingTaskbar = true
                        v.setBackgroundColor(Color.argb(90, 63, 184, 201))
                    }
                    if (dragging) {
                        val rawDp = ((startLengthPx + deltaPx) / density).toInt()
                            .coerceAtLeast(TaskbarLayoutModel.MIN_MANUAL_TOOLBAR_LENGTH_DP)
                        val clampedDp = TaskbarLayoutModel.clampToolbarLengthDp(rawDp)
                        if (clampedDp != liveLengthDp) {
                            liveLengthDp = clampedDp
                            val lp = toolbarBar.layoutParams
                            if (isHorizontal) {
                                lp.width = dpToPx(liveLengthDp)
                            } else {
                                lp.height = dpToPx(liveLengthDp)
                            }
                            toolbarBar.layoutParams = lp
                            toolbarBar.requestLayout()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        dragging = false
                        isDraggingTaskbar = false
                        v.setBackgroundColor(Color.TRANSPARENT)
                        DesktopPrefs.setTaskbarToolbarLengthDp(this, liveLengthDp)
                    } else if (!longPressed && !DesktopPrefs.taskbarLocked(this)) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs <= 350L) {
                            lastTapMs = 0L
                            DesktopPrefs.setTaskbarToolbarLengthDp(this, 0)
                        } else {
                            lastTapMs = now
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        dragging = false
                        isDraggingTaskbar = false
                        v.setBackgroundColor(Color.TRANSPARENT)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun removeAutoHideTrigger() {
        val v = autoHideTriggerView ?: return
        runCatching { displayWm?.removeView(v) }
        autoHideTriggerView = null
    }

    private fun updateTaskbarState(state: DesktopState?) {
        if (isDraggingTaskbar) return
        clockView?.text = timeFmt.format(Date())
        batteryView?.text = "${readBatteryPct()}%"
        statusDot?.background = pillDrawable(
            if (state != null) Color.parseColor("#7AD4A6") else Color.parseColor("#E06C60"),
            dpToPx(4),
        )
        val container = appContainer ?: return
        val ctx = displayCtx ?: return
        container.removeAllViews()
        toolbarContainer?.removeAllViews()

        val activeHomePkg = DesktopPrefs.resolveActiveHomePackage(this)
        val pinned = DesktopPrefs.pinnedPackages(this).filter { it != activeHomePkg }
        val runningByPkg = LinkedHashMap<String, DesktopTask>()
        state?.tasks?.forEach { t ->
            if (t.packageName.isNotEmpty() &&
                t.packageName != activeHomePkg &&
                t.packageName != packageName &&
                !runningByPkg.containsKey(t.packageName)
            ) {
                runningByPkg[t.packageName] = t
            }
        }
        val orderedRunningPkgs = TaskbarLayoutModel.mergeManualOrder(
            runningByPkg.keys.toList(),
            manualTaskOrder,
        )
        manualTaskOrder = orderedRunningPkgs
        lastOrderedRunningPackages = orderedRunningPkgs

        val pos = prefTaskbarPosition()
        val isHorizontal = pos != TaskbarPosition.LEFT
        val barSizeDp = prefTaskbarSizeDp(pos)
        val showToolbarLabels = TaskbarLayoutModel.shouldRenderLabel(
            DesktopPrefs.taskbarShowToolbarLabels(this),
            pos,
            barSizeDp,
        )
        val showTaskLabels = TaskbarLayoutModel.shouldRenderLabel(
            DesktopPrefs.taskbarShowTaskLabels(this),
            pos,
            barSizeDp,
        )
        val toolbarEnabled = DesktopPrefs.taskbarToolbarEnabled(this)
        val toolbarLinks: List<TaskbarLink> = emptyList()

        if (toolbarEnabled) {
            val toolbar = toolbarContainer
            if (toolbar != null) {
                val maxToolbarPx = prefToolbarLengthPx()
                val entries: List<ToolbarEntry> =
                    pinned.map { ToolbarEntry.App(it) } + toolbarLinks.map { ToolbarEntry.Link(it) }
                val itemLengthsPx = entries.map {
                    TaskbarUiHelper.estimateItemLengthPx(showToolbarLabels, isHorizontal, ::dpToPx)
                }
                val partition = TaskbarLayoutModel.partitionToolbarItems(
                    entries,
                    maxToolbarPx,
                    itemLengthsPx,
                    dpToPx(32),
                )
                lastToolbarVisiblePackages = partition.visible
                    .filterIsInstance<ToolbarEntry.App>()
                    .map { it.pkg }
                val visibleApps = partition.visible.count { it is ToolbarEntry.App }
                partition.visible.forEachIndexed { idx, entry ->
                    when (entry) {
                        is ToolbarEntry.App -> {
                            val pkg = entry.pkg
                            val task = runningByPkg[pkg]
                            val item = TaskbarUiHelper.createTaskbarItemView(
                                ctx = ctx,
                                pm = packageManager,
                                pkg = pkg,
                                label = TaskbarUiHelper.resolveAppLabel(packageManager, pkg, appLabelCache),
                                task = task,
                                pos = pos,
                                showLabel = showToolbarLabels,
                                isToolbarItem = true,
                                dpToPx = ::dpToPx,
                                pillDrawable = ::pillDrawable,
                            )
                            TaskbarUiHelper.attachItemInteractionListener(
                                itemView = item,
                                container = toolbar,
                                itemIndex = idx,
                                itemCount = visibleApps,
                                isHorizontal = isHorizontal,
                                isLocked = { DesktopPrefs.taskbarLocked(this) },
                                onClick = {
                                    removeStartMenu()
                                    ioExecutor.execute {
                                        val runningTask = runningByPkg[pkg]
                                        if (runningTask != null) client.focusTask(runningTask.taskId)
                                        else launchAppOnTarget(pkg)
                                    }
                                },
                                onContextMenu = { v ->
                                    showAppItemContextMenu(v, pkg, runningByPkg[pkg], isToolbarItem = true)
                                },
                                onDragStateChanged = { dragging -> isDraggingTaskbar = dragging },
                                onReorderDrop = { fromIdx, toIdx ->
                                    val reordered = TaskbarLayoutModel.reorderItem(pinned, fromIdx, toIdx)
                                    DesktopPrefs.setPinnedPackages(this, reordered)
                                },
                            )
                            toolbar.addView(item)
                        }
                        is ToolbarEntry.Link -> {
                            val link = entry.link
                            val item = TaskbarUiHelper.createTaskbarLinkView(
                                ctx = ctx,
                                link = link,
                                pos = pos,
                                showLabel = showToolbarLabels,
                                dpToPx = ::dpToPx,
                                pillDrawable = ::pillDrawable,
                            )
                            TaskbarUiHelper.attachItemInteractionListener(
                                itemView = item,
                                container = toolbar,
                                itemIndex = idx,
                                itemCount = partition.visible.size,
                                isHorizontal = isHorizontal,
                                isLocked = { DesktopPrefs.taskbarLocked(this) },
                                onClick = { openTaskbarLink(link, item) },
                                onContextMenu = { v -> showTaskbarLinkContextMenu(v, link) },
                                onDragStateChanged = { dragging -> isDraggingTaskbar = dragging },
                                onReorderDrop = { _, _ -> },
                                reorderable = false,
                            )
                            toolbar.addView(item)
                        }
                    }
                }
                if (partition.overflow.isNotEmpty()) {
                    val overflowLabels = partition.overflow.map { entry ->
                        when (entry) {
                            is ToolbarEntry.App -> TaskbarUiHelper.resolveAppLabel(packageManager, entry.pkg, appLabelCache)
                            is ToolbarEntry.Link -> entry.link.label
                        }
                    }
                    val overflowBtn = TaskbarUiHelper.createOverflowButtonView(
                        ctx = ctx,
                        isHorizontal = isHorizontal,
                        overflowCount = partition.overflow.size,
                        dpToPx = ::dpToPx,
                        pillDrawable = ::pillDrawable,
                    ) { v ->
                        TaskbarUiHelper.showOverflowItemMenu(
                            ctx = ctx,
                            anchor = v,
                            labels = overflowLabels,
                        ) { idx ->
                            val overflowEntry = partition.overflow.getOrNull(idx) ?: return@showOverflowItemMenu
                            when (overflowEntry) {
                                is ToolbarEntry.App -> {
                                    val pkg = overflowEntry.pkg
                                    removeStartMenu()
                                    ioExecutor.execute {
                                        val runningTask = runningByPkg[pkg]
                                        if (runningTask != null) client.focusTask(runningTask.taskId)
                                        else launchAppOnTarget(pkg)
                                    }
                                }
                                is ToolbarEntry.Link -> openTaskbarLink(overflowEntry.link, v)
                            }
                        }
                    }
                    toolbar.addView(overflowBtn)
                }
            }
            toolbarSeparatorView?.visibility =
                if (pinned.isNotEmpty() || toolbarLinks.isNotEmpty()) View.VISIBLE else View.GONE
        }

        renderLinkToolbars(ctx, pos, isHorizontal, showToolbarLabels)

        val renderPkgs: List<String> = if (toolbarEnabled) {
            orderedRunningPkgs
        } else {
            LinkedHashSet<String>().apply {
                addAll(pinned)
                addAll(orderedRunningPkgs)
            }.toList()
        }
        val taskCount = renderPkgs.size
        renderPkgs.forEachIndexed { idx, pkg ->
            val task = runningByPkg[pkg]
            val item = TaskbarUiHelper.createTaskbarItemView(
                ctx = ctx,
                pm = packageManager,
                pkg = pkg,
                label = TaskbarUiHelper.resolveAppLabel(packageManager, pkg, appLabelCache),
                task = task,
                pos = pos,
                showLabel = showTaskLabels,
                isToolbarItem = false,
                dpToPx = ::dpToPx,
                pillDrawable = ::pillDrawable,
            )
            TaskbarUiHelper.attachItemInteractionListener(
                itemView = item,
                container = container,
                itemIndex = idx,
                itemCount = taskCount,
                isHorizontal = isHorizontal,
                isLocked = { DesktopPrefs.taskbarLocked(this) },
                onClick = {
                    removeStartMenu()
                    ioExecutor.execute {
                        when {
                            task == null -> launchAppOnTarget(pkg)
                            task.focused -> client.minimizeTask(task.taskId, activeHomePkg, targetDisplayId)
                            else -> client.focusTask(task.taskId)
                        }
                    }
                },
                onContextMenu = { v ->
                    showAppItemContextMenu(v, pkg, task, isToolbarItem = false)
                },
                onDragStateChanged = { dragging -> isDraggingTaskbar = dragging },
                onReorderDrop = { fromIdx, toIdx ->
                    if (toolbarEnabled) {
                        manualTaskOrder = TaskbarLayoutModel.reorderItem(orderedRunningPkgs, fromIdx, toIdx)
                        updateTaskbarState(lastState)
                    } else {
                        manualTaskOrder = TaskbarLayoutModel.reorderItem(renderPkgs, fromIdx, toIdx)
                        updateTaskbarState(lastState)
                    }
                },
            )
            container.addView(item)
        }
        val titleBarPx = if (DesktopPrefs.titleBarEnabled(this)) {
            dpToPx(DesktopPrefs.titleBarHeightDp(this))
        } else {
            0
        }
        titleBarManager?.update(state, DesktopPrefs.titleBarEnabled(this), titleBarPx)
    }

    private fun attachTaskbarContextMenuTrigger(target: View, allowLongClick: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            target.setOnContextClickListener { v ->
                showTaskbarContextMenu(v)
                true
            }
        }
        target.setOnGenericMotionListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                showTaskbarContextMenu(v)
                true
            } else {
                false
            }
        }
        target.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                (event.buttonState and MotionEvent.BUTTON_SECONDARY) != 0
            ) {
                showTaskbarContextMenu(v)
                true
            } else {
                false
            }
        }
        if (allowLongClick) {
            target.setOnLongClickListener { v ->
                showTaskbarContextMenu(v)
                true
            }
        }
    }

    private fun showTaskbarContextMenu(anchor: View) {
        val now = System.currentTimeMillis()
        if (now - lastContextMenuShownMs < 250L) return
        lastContextMenuShownMs = now

        val ctx = displayCtx ?: return
        val pos = prefTaskbarPosition()
        val toolbarEnabled = DesktopPrefs.taskbarToolbarEnabled(this)
        val showToolbarLabels = DesktopPrefs.taskbarShowToolbarLabels(this)
        val showTaskLabels = DesktopPrefs.taskbarShowTaskLabels(this)
        val toolbarLengthPx = prefToolbarLengthPx()
        val locked = DesktopPrefs.taskbarLocked(this)
        val autoHide = prefTaskbarAutoHide()
        val naturalScroll = DesktopPrefs.touchpadNaturalScroll(this)
        PopupMenu(ctx, anchor).apply {
            menu.add(0, 6, 0, if (toolbarEnabled) "✓ ツールバーを表示" else "ツールバーを表示")
            menu.add(0, 7, 1, if (showToolbarLabels) "✓ ツールバーのラベルを表示" else "ツールバーのラベルを表示")
            menu.add(0, 8, 2, if (showTaskLabels) "✓ タスクのラベルを表示" else "タスクのラベルを表示")
            if (!isMainDisplayInstance && toolbarLengthPx > 0) menu.add(0, 9, 3, "ツールバー幅を自動フィットに戻す")
            menu.add(0, 10, 4, if (locked) "✓ タスクバーを固定 (ロック)" else "タスクバーを固定 (ロック)")
            menu.add(0, 11, 5, if (autoHide) "✓ タスクバーを自動的に隠す" else "タスクバーを自動的に隠す")
            menu.add(0, 12, 6, if (naturalScroll) "✓ タッチパッド: スクロール反転" else "タッチパッド: スクロール反転")
            if (pos != TaskbarPosition.BOTTOM) menu.add(0, 1, 7, "配置: 下 (横) に移動")
            if (pos != TaskbarPosition.TOP) menu.add(0, 2, 8, "配置: 上 (横) に移動")
            if (pos != TaskbarPosition.LEFT) menu.add(0, 3, 9, "配置: 左 (縦) に移動")
            menu.add(0, 4, 10, "デスクトップ設定を開く")
            menu.add(0, 5, 11, "本体画面の回転・スナップ設定を開く")
            setOnMenuItemClickListener { item ->
                removeStartMenu()
                when (item.itemId) {
                    1 -> DesktopPrefs.setTaskbarPosition(this@DesktopOverlayService, TaskbarPosition.BOTTOM, isMainDisplayInstance)
                    2 -> DesktopPrefs.setTaskbarPosition(this@DesktopOverlayService, TaskbarPosition.TOP, isMainDisplayInstance)
                    3 -> DesktopPrefs.setTaskbarPosition(this@DesktopOverlayService, TaskbarPosition.LEFT, isMainDisplayInstance)
                    4 -> openDesktopSettingsOnLapdock()
                    5 -> openWindowControlOnLapdock()
                    6 -> DesktopPrefs.setTaskbarToolbarEnabled(this@DesktopOverlayService, !toolbarEnabled)
                    7 -> DesktopPrefs.setTaskbarShowToolbarLabels(this@DesktopOverlayService, !showToolbarLabels)
                    8 -> DesktopPrefs.setTaskbarShowTaskLabels(this@DesktopOverlayService, !showTaskLabels)
                    9 -> if (DesktopPrefs.taskbarToolbarLengthDp(this@DesktopOverlayService) > 0) {
                        DesktopPrefs.setTaskbarToolbarLengthDp(this@DesktopOverlayService, 0)
                    }
                    10 -> DesktopPrefs.setTaskbarLocked(this@DesktopOverlayService, !locked)
                    11 -> DesktopPrefs.setTaskbarAutoHide(this@DesktopOverlayService, !autoHide, isMainDisplayInstance)
                    12 -> DesktopPrefs.setTouchpadNaturalScroll(this@DesktopOverlayService, !naturalScroll)
                }
                true
            }
            show()
        }
    }

    private fun showAppItemContextMenu(anchor: View, pkg: String, task: DesktopTask?, isToolbarItem: Boolean = false) {
        val ctx = displayCtx ?: return
        val isPinned = DesktopPrefs.pinnedPackages(this).contains(pkg)
        PopupMenu(ctx, anchor).apply {
            if (task != null) {
                menu.add(0, 10, 0, "左半分にスナップ")
                menu.add(0, 11, 1, "右半分にスナップ")
                menu.add(0, 12, 2, "最大化")
                menu.add(0, 13, 3, "最小化")
                menu.add(0, 14, 4, "閉じる")
            } else {
                menu.add(0, 15, 0, "起動")
            }
            menu.add(0, 17, 5, "前へ移動 (左/上)")
            menu.add(0, 18, 6, "後ろへ移動 (右/下)")
            menu.add(0, 16, 7, if (isPinned) "ピン留めを外す" else "タスクバーにピン留め")
            setOnMenuItemClickListener { item ->
                val wa = computeCurrentWorkArea()
                val tbPx = currentTitleBarPx()
                val homePkg = DesktopPrefs.resolveActiveHomePackage(this@DesktopOverlayService)
                when (item.itemId) {
                    10 -> task?.let { t ->
                        TitleBarDragPlanner.computeSnapBounds("LEFT", wa, tbPx)?.let { b ->
                            ioExecutor.execute { client.focusTask(t.taskId); client.resizeTask(t.taskId, b) }
                        }
                    }
                    11 -> task?.let { t ->
                        TitleBarDragPlanner.computeSnapBounds("RIGHT", wa, tbPx)?.let { b ->
                            ioExecutor.execute { client.focusTask(t.taskId); client.resizeTask(t.taskId, b) }
                        }
                    }
                    12 -> task?.let { t ->
                        TitleBarDragPlanner.computeSnapBounds("MAXIMIZE", wa, tbPx)?.let { b ->
                            ioExecutor.execute { client.focusTask(t.taskId); client.resizeTask(t.taskId, b) }
                        }
                    }
                    13 -> task?.let { ioExecutor.execute { client.minimizeTask(it.taskId, homePkg, targetDisplayId) } }
                    14 -> task?.let { ioExecutor.execute { client.closeTask(it.taskId) } }
                    15 -> ioExecutor.execute { launchAppOnTarget(pkg) }
                    16 -> DesktopPrefs.togglePin(this@DesktopOverlayService, pkg)
                    17 -> {
                        if (isToolbarItem || task == null) {
                            DesktopPrefs.movePinnedPackage(this@DesktopOverlayService, pkg, -1)
                        } else {
                            manualTaskOrder = TaskbarLayoutModel.moveItemBy(manualTaskOrder, pkg, -1)
                            updateTaskbarState(lastState)
                        }
                    }
                    18 -> {
                        if (isToolbarItem || task == null) {
                            DesktopPrefs.movePinnedPackage(this@DesktopOverlayService, pkg, +1)
                        } else {
                            manualTaskOrder = TaskbarLayoutModel.moveItemBy(manualTaskOrder, pkg, +1)
                            updateTaskbarState(lastState)
                        }
                    }
                }
                true
            }
            show()
        }
    }

    private fun attachAppRowContextTrigger(row: View, app: LauncherApp) {
        row.setOnLongClickListener { v ->
            showAppListRowContextMenu(v, app)
            true
        }
        row.setOnGenericMotionListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                showAppListRowContextMenu(v, app)
                true
            } else {
                false
            }
        }
        row.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                (event.buttonState and MotionEvent.BUTTON_SECONDARY) != 0
            ) {
                showAppListRowContextMenu(v, app)
                true
            } else {
                false
            }
        }
    }

    private fun showAppListRowContextMenu(anchor: View, app: LauncherApp) {
        val now = System.currentTimeMillis()
        if (now - lastContextMenuShownMs < 250L) return
        lastContextMenuShownMs = now

        val ctx = displayCtx ?: return
        val isPinned = DesktopPrefs.pinnedPackages(this).contains(app.packageName)
        PopupMenu(ctx, anchor).apply {
            menu.add(0, 1, 0, "起動")
            menu.add(0, 2, 1, if (isPinned) "ピン留めを外す" else "タスクバーにピン留め")
            menu.add(0, 3, 2, "アプリ情報を開く")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        removeStartMenu()
                        ioExecutor.execute { launchAppOnTarget(app.packageName) }
                    }
                    2 -> DesktopPrefs.togglePin(this@DesktopOverlayService, app.packageName)
                    3 -> {
                        removeStartMenu()
                        openAppInfoOnLapdock(app.packageName)
                    }
                }
                true
            }
            show()
        }
    }

    private fun openAppInfoOnLapdock(pkg: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", pkg, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetDisplayId > 0) {
            ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle()
        } else {
            null
        }
        runCatching { startActivity(intent, opts) }
    }

    private fun openTaskbarLink(link: TaskbarLink, anchor: View? = null) {
        removeStartMenu()
        removeFolderBrowser()
        val uri = runCatching { Uri.parse(link.uri) }.getOrNull() ?: return
        val mime = when (link.kind) {
            TaskbarLink.Kind.FOLDER -> TaskbarLinkResolver.directoryMime()
            TaskbarLink.Kind.FILE -> runCatching { contentResolver.getType(uri) }.getOrNull() ?: "*/*"
        }
        val opts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetDisplayId > 0) {
            ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle()
        } else {
            null
        }
        val baseIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val preferred = DesktopPrefs.linkOpenerPackage(this)
        if (preferred.isNotEmpty()) {
            val preferredIntent = Intent(baseIntent).apply { setPackage(preferred) }
            if (runCatching { startActivity(preferredIntent, opts) }.isSuccess) return
        }
        val defaultResolved = runCatching {
            packageManager.resolveActivity(baseIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()
        val defaultPkg = defaultResolved?.activityInfo?.packageName
        if (!defaultPkg.isNullOrEmpty() && defaultPkg != "android") {
            if (runCatching { startActivity(baseIntent, opts) }.isSuccess) return
        }
        val candidates = runCatching {
            val resolvedList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(baseIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(baseIntent, 0)
            }
            resolvedList
                .filter {
                    it.activityInfo.packageName != "android" &&
                        it.activityInfo.packageName != packageName
                }
                .distinctBy { it.activityInfo.packageName }
        }.getOrDefault(emptyList())
        val toastCtx = displayCtx ?: this
        if (candidates.isEmpty()) {
            Toast.makeText(toastCtx, "このファイルを開けるアプリがありません", Toast.LENGTH_SHORT).show()
            return
        }
        if (candidates.size == 1) {
            val info = candidates[0].activityInfo
            val explicit = Intent(baseIntent).apply { setClassName(info.packageName, info.name) }
            if (runCatching { startActivity(explicit, opts) }.isSuccess) return
            Toast.makeText(toastCtx, "ファイルを開けませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        val menuCtx = displayCtx
        val menuAnchor = anchor ?: toolbarContainer ?: taskbarRoot
        if (menuCtx == null || menuAnchor == null) {
            val info = candidates[0].activityInfo
            val explicit = Intent(baseIntent).apply { setClassName(info.packageName, info.name) }
            runCatching { startActivity(explicit, opts) }
            return
        }
        val labels = candidates.map { it.loadLabel(packageManager).toString() }
        TaskbarUiHelper.showOverflowItemMenu(menuCtx, menuAnchor, labels) { idx ->
            val info = candidates.getOrNull(idx)?.activityInfo ?: return@showOverflowItemMenu
            val explicit = Intent(baseIntent).apply { setClassName(info.packageName, info.name) }
            runCatching { startActivity(explicit, opts) }
        }
    }

    private fun showTaskbarLinkContextMenu(anchor: View, link: TaskbarLink, toolbarIndex: Int = -1) {
        val now = System.currentTimeMillis()
        if (now - lastContextMenuShownMs < 250L) return
        lastContextMenuShownMs = now
        val ctx = displayCtx ?: return
        PopupMenu(ctx, anchor).apply {
            menu.add(0, 1, 0, "開く")
            menu.add(0, 2, 1, "ツールバーから削除")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> openTaskbarLink(link, anchor)
                    2 -> if (toolbarIndex >= 0) {
                        DesktopPrefs.removeLinkFromToolbar(this@DesktopOverlayService, toolbarIndex, link.uri)
                    } else {
                        DesktopPrefs.removeTaskbarLink(this@DesktopOverlayService, link.uri)
                    }
                }
                true
            }
            show()
        }
    }

    private fun showFolderToolbarContextMenu(anchor: View, toolbar: TaskbarToolbar, index: Int) {
        val now = System.currentTimeMillis()
        if (now - lastContextMenuShownMs < 250L) return
        lastContextMenuShownMs = now
        val ctx = displayCtx ?: return
        PopupMenu(ctx, anchor).apply {
            menu.add(0, 1, 0, "開く")
            menu.add(0, 2, 1, "ファイルマネージャで開く")
            menu.add(0, 3, 2, "ツールバーを削除")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> showFolderBrowser(toolbar, anchor)
                    2 -> openTaskbarLink(
                        TaskbarLink(
                            TaskbarLink.Kind.FOLDER,
                            toolbar.title.ifEmpty { "フォルダ" },
                            toolbar.folderUri,
                        ),
                        anchor,
                    )
                    3 -> DesktopPrefs.removeToolbarAt(this@DesktopOverlayService, index)
                }
                true
            }
            show()
        }
    }

    private fun renderLinkToolbars(
        ctx: Context,
        pos: TaskbarPosition,
        isHorizontal: Boolean,
        showLabels: Boolean,
    ) {
        val container = toolbarBoxesContainer ?: return
        container.removeAllViews()
        val toolbars = DesktopPrefs.taskbarToolbars(this)
        if (toolbars.isEmpty()) return
        toolbars.forEachIndexed { index, toolbar ->
            when (toolbar.kind) {
                TaskbarToolbar.Kind.FOLDER -> {
                    val item = TaskbarUiHelper.createTaskbarFolderToolbarView(
                        ctx = ctx,
                        title = toolbar.title.ifEmpty { "フォルダ" },
                        pos = pos,
                        showLabel = showLabels,
                        dpToPx = ::dpToPx,
                        pillDrawable = ::pillDrawable,
                    )
                    TaskbarUiHelper.attachItemInteractionListener(
                        itemView = item,
                        container = container,
                        itemIndex = 0,
                        itemCount = 1,
                        isHorizontal = isHorizontal,
                        isLocked = { DesktopPrefs.taskbarLocked(this) },
                        onClick = { showFolderBrowser(toolbar, item) },
                        onContextMenu = { v -> showFolderToolbarContextMenu(v, toolbar, index) },
                        onDragStateChanged = { },
                        onReorderDrop = { _, _ -> },
                        reorderable = false,
                    )
                    container.addView(item)
                }
                TaskbarToolbar.Kind.LINKS -> {
                    if (showLabels && toolbar.title.isNotEmpty()) {
                        val header = TextView(ctx).apply {
                            text = toolbar.title
                            textSize = 10f
                            setTextColor(Color.parseColor("#8A97A3"))
                            setPadding(dpToPx(6), dpToPx(1), dpToPx(6), 0)
                        }
                        container.addView(header)
                    }
                    toolbar.links.forEach { link ->
                        val item = TaskbarUiHelper.createTaskbarLinkView(
                            ctx = ctx,
                            link = link,
                            pos = pos,
                            showLabel = showLabels,
                            dpToPx = ::dpToPx,
                            pillDrawable = ::pillDrawable,
                        )
                        TaskbarUiHelper.attachItemInteractionListener(
                            itemView = item,
                            container = container,
                            itemIndex = 0,
                            itemCount = 1,
                            isHorizontal = isHorizontal,
                            isLocked = { DesktopPrefs.taskbarLocked(this) },
                            onClick = { openTaskbarLink(link, item) },
                            onContextMenu = { v -> showTaskbarLinkContextMenu(v, link, index) },
                            onDragStateChanged = { },
                            onReorderDrop = { _, _ -> },
                            reorderable = false,
                        )
                        container.addView(item)
                    }
                }
            }
        }
    }

    private data class FolderEntry(
        val name: String,
        val documentId: String,
        val isDirectory: Boolean,
    )

    private fun removeFolderBrowser() {
        val v = folderBrowserView ?: return
        runCatching { displayWm?.removeView(v) }
        folderBrowserView = null
        folderBrowserRequestSeq++
    }

    private fun loadFolderEntries(treeUri: Uri, parentDocumentId: String): List<FolderEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val result = ArrayList<FolderEntry>()
        runCatching {
            contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null,
                null,
                null,
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getString(0) ?: continue
                    val name = cur.getString(1) ?: id
                    val mime = cur.getString(2) ?: ""
                    result.add(
                        FolderEntry(
                            name = name,
                            documentId = id,
                            isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        ),
                    )
                }
            }
        }
        return result.sortedWith(
            compareBy<FolderEntry> { !it.isDirectory }
                .thenBy { it.name.lowercase(Locale.ROOT) },
        )
    }

    private fun showFolderBrowser(toolbar: TaskbarToolbar, anchor: View?) {
        val ctx = displayCtx ?: return
        val wm = displayWm ?: return
        val treeUri = runCatching { Uri.parse(toolbar.folderUri) }.getOrNull() ?: return
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
        removeStartMenu()
        removeFolderBrowser()
        val requestSeq = ++folderBrowserRequestSeq

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = pillDrawable(Color.argb(244, 22, 29, 36), dpToPx(12))
            setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = TextView(ctx).apply {
            text = "←"
            textSize = 16f
            setTextColor(Color.parseColor("#3FB8C9"))
            gravity = Gravity.CENTER
            val sz = dpToPx(30)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { rightMargin = dpToPx(6) }
            background = pillDrawable(Color.parseColor("#24303B"), dpToPx(6))
            contentDescription = "戻る"
        }
        val titleView = TextView(ctx).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val openFmBtn = TextView(ctx).apply {
            text = "FM"
            textSize = 12f
            setTextColor(Color.parseColor("#3FB8C9"))
            gravity = Gravity.CENTER
            val sz = dpToPx(30)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { leftMargin = dpToPx(6) }
            background = pillDrawable(Color.parseColor("#24303B"), dpToPx(6))
            contentDescription = "ファイルマネージャで開く"
        }
        header.addView(backBtn)
        header.addView(titleView)
        header.addView(openFmBtn)
        panel.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dpToPx(6) },
        )

        val listContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(ctx).apply {
            addView(listContainer)
        }
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(340),
            ),
        )

        val stack = ArrayList<Pair<String, String>>()
        stack.add(rootDocId to toolbar.title.ifEmpty { "フォルダ" })

        fun refresh() {
            val seq = folderBrowserRequestSeq
            val parent = stack.lastOrNull() ?: return
            val docId = parent.first
            titleView.text = parent.second
            backBtn.visibility = if (stack.size > 1) View.VISIBLE else View.INVISIBLE
            listContainer.removeAllViews()
            val loading = TextView(ctx).apply {
                text = "読み込み中…"
                textSize = 13f
                setTextColor(Color.parseColor("#8A97A3"))
                setPadding(dpToPx(8), dpToPx(10), dpToPx(8), dpToPx(10))
            }
            listContainer.addView(loading)
            ioExecutor.execute {
                val entries = loadFolderEntries(treeUri, docId)
                mainHandler.post {
                    if (requestSeq != folderBrowserRequestSeq || folderBrowserView !== panel) return@post
                    val top = stack.lastOrNull() ?: return@post
                    if (top.first != docId) return@post
                    listContainer.removeAllViews()
                    if (entries.isEmpty()) {
                        val empty = TextView(ctx).apply {
                            text = "空のフォルダ"
                            textSize = 13f
                            setTextColor(Color.parseColor("#8A97A3"))
                            setPadding(dpToPx(8), dpToPx(10), dpToPx(8), dpToPx(10))
                        }
                        listContainer.addView(empty)
                        return@post
                    }
                    entries.forEach { entry ->
                        val row = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dpToPx(8), dpToPx(7), dpToPx(8), dpToPx(7))
                            setOnClickListener {
                                if (entry.isDirectory) {
                                    stack.add(entry.documentId to entry.name)
                                    refresh()
                                } else {
                                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.documentId)
                                    removeFolderBrowser()
                                    openTaskbarLink(
                                        TaskbarLink(TaskbarLink.Kind.FILE, entry.name, docUri.toString()),
                                        anchor,
                                    )
                                }
                            }
                        }
                        val glyph = TextView(ctx).apply {
                            text = if (entry.isDirectory) "📁" else "📄"
                            textSize = 15f
                            gravity = Gravity.CENTER
                            layoutParams = LinearLayout.LayoutParams(dpToPx(24), dpToPx(24)).apply {
                                rightMargin = dpToPx(8)
                            }
                        }
                        val nameView = TextView(ctx).apply {
                            text = entry.name
                            textSize = 14f
                            setTextColor(Color.WHITE)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        row.addView(glyph)
                        row.addView(nameView)
                        if (entry.isDirectory) {
                            val arrow = TextView(ctx).apply {
                                text = "›"
                                textSize = 16f
                                setTextColor(Color.parseColor("#8A97A3"))
                                setPadding(dpToPx(6), 0, 0, 0)
                            }
                            row.addView(arrow)
                        }
                        listContainer.addView(row)
                    }
                }
            }
        }

        backBtn.setOnClickListener {
            if (stack.size > 1) {
                stack.removeAt(stack.size - 1)
                refresh()
            }
        }
        openFmBtn.setOnClickListener {
            val top = stack.lastOrNull() ?: return@setOnClickListener
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, top.first)
            val folderLink = TaskbarLink(TaskbarLink.Kind.FOLDER, top.second, docUri.toString())
            removeFolderBrowser()
            openTaskbarLink(folderLink, anchor)
        }

        val pos = prefTaskbarPosition()
        val barPx = dpToPx(prefTaskbarSizeDp(pos))
        val params = WindowManager.LayoutParams(
            dpToPx(340),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            when (pos) {
                TaskbarPosition.BOTTOM -> {
                    gravity = Gravity.BOTTOM or Gravity.START
                    x = dpToPx(8)
                    y = barPx + dpToPx(6)
                }
                TaskbarPosition.TOP -> {
                    gravity = Gravity.TOP or Gravity.START
                    x = dpToPx(8)
                    y = barPx + dpToPx(6)
                }
                TaskbarPosition.LEFT -> {
                    gravity = Gravity.TOP or Gravity.START
                    x = barPx + dpToPx(6)
                    y = dpToPx(8)
                }
            }
        }
        panel.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                removeFolderBrowser()
                true
            } else {
                false
            }
        }

        runCatching {
            wm.addView(panel, params)
            folderBrowserView = panel
        }
        refresh()
    }

    private fun toggleStartMenu() {
        removeRecentsPanel()
        removeFolderBrowser()
        if (startMenuView != null) {
            removeStartMenu()
            scheduleAutoHideCollapse()
            return
        }
        if (prefTaskbarAutoHide()) {
            mainHandler.removeCallbacks(autoHideCollapseRunnable)
            taskbarRoot?.visibility = View.VISIBLE
        }
        val ctx = displayCtx ?: return
        val wm = displayWm ?: return
        if (cachedApps.isEmpty()) {
            cachedApps = queryLauncherApps()
        }

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = pillDrawable(Color.argb(244, 22, 29, 36), dpToPx(12))
            setPadding(dpToPx(12), dpToPx(12), dpToPx(12), dpToPx(12))
        }

        val searchBox = EditText(ctx).apply {
            hint = "アプリを検索..."
            setHintTextColor(Color.parseColor("#8A97A3"))
            setTextColor(Color.WHITE)
            setSingleLine(true)
            background = pillDrawable(Color.parseColor("#12171C"), dpToPx(8))
            setPadding(dpToPx(10), dpToPx(8), dpToPx(10), dpToPx(8))
        }
        panel.addView(searchBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dpToPx(8) })

        val listContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(ctx).apply {
            addView(listContainer)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dpToPx(360),
        ))

        var currentFiltered: List<LauncherApp> = cachedApps

        fun renderList(query: String) {
            val q = query.trim().lowercase(Locale.ROOT)
            currentFiltered = if (q.isEmpty()) {
                cachedApps
            } else {
                cachedApps.filter {
                    it.label.lowercase(Locale.ROOT).contains(q) ||
                        it.packageName.lowercase(Locale.ROOT).contains(q)
                }
            }
            listContainer.removeAllViews()
            currentFiltered.take(40).forEach { app ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpToPx(8), dpToPx(6), dpToPx(8), dpToPx(6))
                    setOnClickListener {
                        removeStartMenu()
                        ioExecutor.execute { launchAppOnTarget(app.packageName) }
                    }
                }
                attachAppRowContextTrigger(row, app)
                val icon = ImageView(ctx).apply {
                    val sz = dpToPx(24)
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { rightMargin = dpToPx(10) }
                    runCatching { setImageDrawable(packageManager.getApplicationIcon(app.packageName)) }
                }
                val label = TextView(ctx).apply {
                    text = app.label
                    textSize = 14f
                    setTextColor(Color.WHITE)
                }
                row.addView(icon)
                row.addView(label)
                listContainer.addView(row)
            }
        }

        renderList("")

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        searchBox.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER) {
                currentFiltered.firstOrNull()?.let { first ->
                    removeStartMenu()
                    ioExecutor.execute { launchAppOnTarget(first.packageName) }
                }
                true
            } else if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ESCAPE) {
                removeStartMenu()
                true
            } else {
                false
            }
        }

        val pos = prefTaskbarPosition()
        val barPx = dpToPx(prefTaskbarSizeDp(pos))
        val params = WindowManager.LayoutParams(
            dpToPx(320),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            when (pos) {
                TaskbarPosition.BOTTOM -> {
                    gravity = Gravity.BOTTOM or Gravity.START
                    x = dpToPx(8)
                    y = barPx + dpToPx(6)
                }
                TaskbarPosition.TOP -> {
                    gravity = Gravity.TOP or Gravity.START
                    x = dpToPx(8)
                    y = barPx + dpToPx(6)
                }
                TaskbarPosition.LEFT -> {
                    gravity = Gravity.TOP or Gravity.START
                    x = barPx + dpToPx(6)
                    y = dpToPx(8)
                }
            }
        }

        panel.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                removeStartMenu()
                true
            } else {
                false
            }
        }
        val startMenuSettingsTrigger = View.OnGenericMotionListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                showTaskbarContextMenu(v)
                true
            } else {
                false
            }
        }
        panel.setOnGenericMotionListener(startMenuSettingsTrigger)
        listContainer.setOnGenericMotionListener(startMenuSettingsTrigger)
        scroll.setOnGenericMotionListener(startMenuSettingsTrigger)

        runCatching {
            wm.addView(panel, params)
            startMenuView = panel
        }
    }

    /**
     * 対象ディスプレイでアプリを起動する。
     * window_mgr が応答しない（スマホ単体でラップドック未接続など）場合は通常の startActivity にフォールバック。
     * 既存の呼び出しと同じく ioExecutor のワーカースレッド上から呼ぶ前提。
     */
    private fun launchAppOnTarget(pkg: String, windowingMode: Int = 5) {
        if (client.launchApp(pkg, targetDisplayId, windowingMode)) return
        runCatching {
            val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            (displayCtx ?: this).startActivity(intent)
        }
    }

    private fun ensureHomeAppFullscreen(force: Boolean) {
        if (targetDisplayId <= 0) return
        val homePkg = DesktopPrefs.resolveActiveHomePackage(this) ?: return
        if (!force && homePkg == lastLaunchedHomePkg) return
        lastLaunchedHomePkg = homePkg
        ioExecutor.execute {
            client.launchApp(homePkg, targetDisplayId, windowingMode = 1)
        }
    }

    private fun snapFocusedTask(action: String) {
        val state = lastState ?: return
        val activeHomePkg = DesktopPrefs.resolveActiveHomePackage(this)
        val focusedTask = state.tasks.firstOrNull { it.taskId == state.focusedTaskId }
            ?: state.tasks.firstOrNull()
            ?: return
        if (!activeHomePkg.isNullOrEmpty() && focusedTask.packageName == activeHomePkg) {
            return
        }
        val titleBarPx = currentTitleBarPx()
        titleBarManager?.snapTaskByKeyboard(
            task = focusedTask,
            workArea = computeCurrentWorkArea(),
            titleBarHeightPx = titleBarPx,
            action = action,
            homePackage = activeHomePkg,
        )
    }

    private fun cycleFocusedTask(reverse: Boolean) {
        val state = lastState ?: return
        val activeHomePkg = DesktopPrefs.resolveActiveHomePackage(this)
        val candidates = state.tasks.filter {
            it.visible && it.packageName != packageName && it.packageName != activeHomePkg
        }
        if (candidates.isEmpty()) return
        val curIdx = candidates.indexOfFirst { it.taskId == state.focusedTaskId }.coerceAtLeast(0)
        val nextIdx = if (reverse) {
            (curIdx - 1 + candidates.size) % candidates.size
        } else {
            (curIdx + 1) % candidates.size
        }
        val target = candidates[nextIdx]
        ioExecutor.execute { client.focusTask(target.taskId) }
        showTaskSwitcherHud(candidates, target.taskId)
    }

    private fun showTaskSwitcherHud(tasks: List<DesktopTask>, selectedTaskId: Int) {
        val ctx = displayCtx ?: return
        val wm = displayWm ?: return
        mainHandler.removeCallbacks(hideHudRunnable)
        removeTaskSwitcherHud()

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = pillDrawable(Color.argb(238, 18, 24, 30), dpToPx(14))
            setPadding(dpToPx(14), dpToPx(12), dpToPx(14), dpToPx(12))
        }

        tasks.take(8).forEach { t ->
            val selected = t.taskId == selectedTaskId
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val w = dpToPx(88)
                layoutParams = LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dpToPx(4)
                    rightMargin = dpToPx(4)
                }
                setPadding(dpToPx(8), dpToPx(8), dpToPx(8), dpToPx(8))
                background = GradientDrawable().apply {
                    setColor(if (selected) Color.parseColor("#284352") else Color.parseColor("#1D252E"))
                    cornerRadius = dpToPx(10).toFloat()
                    if (selected) setStroke(3, Color.parseColor("#3FB8C9"))
                }
            }
            val icon = ImageView(ctx).apply {
                val sz = dpToPx(36)
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { bottomMargin = dpToPx(6) }
                runCatching { setImageDrawable(packageManager.getApplicationIcon(t.packageName)) }
            }
            val label = TextView(ctx).apply {
                val appLabel = runCatching {
                    val info = packageManager.getApplicationInfo(t.packageName, 0)
                    packageManager.getApplicationLabel(info).toString()
                }.getOrDefault(t.packageName.substringAfterLast('.'))
                text = appLabel
                textSize = 11f
                maxLines = 1
                setTextColor(if (selected) Color.WHITE else Color.parseColor("#A5B3C0"))
                gravity = Gravity.CENTER
            }
            card.addView(icon)
            card.addView(label)
            row.addView(card)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
        }

        runCatching {
            wm.addView(row, params)
            taskSwitcherHudView = row
            mainHandler.postDelayed(hideHudRunnable, 1400L)
        }
    }

    private fun removeTaskSwitcherHud() {
        val v = taskSwitcherHudView ?: return
        runCatching { displayWm?.removeView(v) }
        taskSwitcherHudView = null
    }

    private fun showNoticeHud(text: String) {
        val ctx = displayCtx ?: return
        val wm = displayWm ?: return
        mainHandler.removeCallbacks(hideNoticeRunnable)
        removeNoticeHud()
        val tv = TextView(ctx).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dpToPx(20), dpToPx(10), dpToPx(20), dpToPx(10))
            background = pillDrawable(Color.argb(240, 18, 24, 30), dpToPx(14))
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dpToPx(96)
        }
        runCatching {
            wm.addView(tv, params)
            noticeHudView = tv
            mainHandler.postDelayed(hideNoticeRunnable, 2600L)
        }
    }

    private fun removeNoticeHud() {
        val v = noticeHudView ?: return
        runCatching { displayWm?.removeView(v) }
        noticeHudView = null
    }

    private fun toggleRecentsPanel() {
        removeStartMenu()
        if (recentsPanelView != null) {
            removeRecentsPanel()
            scheduleAutoHideCollapse()
            return
        }
        if (prefTaskbarAutoHide()) {
            mainHandler.removeCallbacks(autoHideCollapseRunnable)
            taskbarRoot?.visibility = View.VISIBLE
        }
        val ctx = displayCtx ?: return
        val wm = displayWm ?: return
        val state = lastState
        val activeHomePkg = DesktopPrefs.resolveActiveHomePackage(this)
        val allTasks = state?.tasks.orEmpty()
        val homeIdx = allTasks.indexOfFirst { !activeHomePkg.isNullOrEmpty() && it.packageName == activeHomePkg }

        data class RecentEntry(val task: DesktopTask, val minimized: Boolean)
        val recents = allTasks.mapIndexedNotNull { idx, t ->
            if (t.packageName.isEmpty() || t.packageName == packageName || t.packageName == activeHomePkg) {
                null
            } else {
                RecentEntry(t, minimized = homeIdx in 0 until idx)
            }
        }

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = pillDrawable(Color.argb(246, 20, 26, 33), dpToPx(14))
            setPadding(dpToPx(14), dpToPx(12), dpToPx(14), dpToPx(12))
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dpToPx(10) }
        }
        val title = TextView(ctx).apply {
            text = "アプリ履歴 (${recents.size})"
            textSize = 15f
            setTextColor(Color.parseColor("#3FB8C9"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(title)

        if (recents.isNotEmpty()) {
            val clearAllBtn = TextView(ctx).apply {
                text = "すべて閉じる"
                textSize = 12f
                setTextColor(Color.parseColor("#F08080"))
                setPadding(dpToPx(10), dpToPx(4), dpToPx(10), dpToPx(4))
                background = pillDrawable(Color.parseColor("#2A2226"), dpToPx(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { rightMargin = dpToPx(8) }
                setOnClickListener {
                    removeRecentsPanel()
                    val ids = recents.map { it.task.taskId }
                    ioExecutor.execute {
                        ids.forEach { client.closeTask(it) }
                    }
                }
            }
            header.addView(clearAllBtn)
        }

        val closePanelBtn = TextView(ctx).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.parseColor("#CBD5DF"))
            gravity = Gravity.CENTER
            val sz = dpToPx(28)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            background = pillDrawable(Color.parseColor("#24303B"), dpToPx(6))
            setOnClickListener { removeRecentsPanel() }
        }
        header.addView(closePanelBtn)
        panel.addView(header)

        val listContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(ctx).apply {
            addView(listContainer)
        }
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToPx(360)),
        )

        if (recents.isEmpty()) {
            val emptyView = TextView(ctx).apply {
                text = "起動中のアプリはありません"
                textSize = 13f
                setTextColor(Color.parseColor("#8A97A3"))
                gravity = Gravity.CENTER
                setPadding(dpToPx(12), dpToPx(40), dpToPx(12), dpToPx(40))
            }
            listContainer.addView(emptyView)
        } else {
            recents.forEach { entry ->
                val t = entry.task
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpToPx(10), dpToPx(8), dpToPx(8), dpToPx(8))
                    background = pillDrawable(
                        if (t.focused) Color.parseColor("#284352") else Color.parseColor("#1D252E"),
                        dpToPx(8),
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dpToPx(6) }
                    setOnClickListener {
                        removeRecentsPanel()
                        ioExecutor.execute { client.focusTask(t.taskId) }
                    }
                }
                val icon = ImageView(ctx).apply {
                    val sz = dpToPx(28)
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { rightMargin = dpToPx(10) }
                    runCatching { setImageDrawable(packageManager.getApplicationIcon(t.packageName)) }
                }
                val appLabel = runCatching {
                    val info = packageManager.getApplicationInfo(t.packageName, 0)
                    packageManager.getApplicationLabel(info).toString()
                }.getOrDefault(t.packageName.substringAfterLast('.'))
                val statusText = when {
                    t.focused -> "前面"
                    entry.minimized -> "最小化"
                    else -> "表示中"
                }
                val textCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val nameTv = TextView(ctx).apply {
                    text = appLabel
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    maxLines = 1
                }
                val subTv = TextView(ctx).apply {
                    text = "$statusText  •  ${t.packageName}"
                    textSize = 11f
                    setTextColor(if (entry.minimized) Color.parseColor("#D9A84E") else Color.parseColor("#8A97A3"))
                    maxLines = 1
                }
                textCol.addView(nameTv)
                textCol.addView(subTv)

                val closeTaskBtn = TextView(ctx).apply {
                    text = "✕"
                    textSize = 13f
                    setTextColor(Color.parseColor("#F08080"))
                    gravity = Gravity.CENTER
                    val sz = dpToPx(30)
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { leftMargin = dpToPx(6) }
                    background = pillDrawable(Color.parseColor("#2A2226"), dpToPx(6))
                    setOnClickListener {
                        listContainer.removeView(row)
                        ioExecutor.execute { client.closeTask(t.taskId) }
                    }
                }
                row.addView(icon)
                row.addView(textCol)
                row.addView(closeTaskBtn)
                listContainer.addView(row)
            }
        }

        val pos = prefTaskbarPosition()
        val barPx = dpToPx(prefTaskbarSizeDp(pos))
        val params = WindowManager.LayoutParams(
            dpToPx(380),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            when (pos) {
                TaskbarPosition.BOTTOM -> {
                    gravity = Gravity.BOTTOM or Gravity.START
                    x = dpToPx(56)
                    y = barPx + dpToPx(6)
                }
                TaskbarPosition.TOP -> {
                    gravity = Gravity.TOP or Gravity.START
                    x = dpToPx(56)
                    y = barPx + dpToPx(6)
                }
                TaskbarPosition.LEFT -> {
                    gravity = Gravity.TOP or Gravity.START
                    x = barPx + dpToPx(6)
                    y = dpToPx(52)
                }
            }
        }

        panel.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                removeRecentsPanel()
                true
            } else {
                false
            }
        }

        runCatching {
            wm.addView(panel, params)
            recentsPanelView = panel
        }
    }

    private fun removeRecentsPanel() {
        val v = recentsPanelView ?: return
        runCatching { displayWm?.removeView(v) }
        recentsPanelView = null
    }

    private fun removeStartMenu() {
        val v = startMenuView ?: return
        runCatching { displayWm?.removeView(v) }
        startMenuView = null
    }

    private fun removeTaskbar() {
        val v = taskbarRoot ?: return
        runCatching { displayWm?.removeView(v) }
        taskbarRoot = null
        appContainer = null
        toolbarContainer = null
        toolbarSeparatorView = null
        toolbarBoxesContainer = null
        taskbarLayoutParams = null
    }

    private fun openDesktopSettingsOnLapdock() {
        val intent = Intent(this, DesktopSettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("display_id", targetDisplayId)
            putExtra("main_display", isMainDisplayInstance)
        }
        val opts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetDisplayId > 0) {
            ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle()
        } else {
            null
        }
        runCatching { startActivity(intent, opts) }
    }

    private fun openWindowControlOnLapdock() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(RotationOverlayService.EXTRA_INITIAL_TAB, RotationOverlayService.TAB_WINDOW)
        }
        val opts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetDisplayId > 0) {
            ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle()
        } else {
            null
        }
        runCatching { startActivity(intent, opts) }
    }

    private fun openPackageOnLapdock(pkg: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetDisplayId > 0) {
            ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle()
        } else {
            null
        }
        runCatching { startActivity(launch, opts) }
    }

    private fun queryLauncherApps(): List<LauncherApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, 0)
        }
        return resolved
            .map {
                LauncherApp(
                    packageName = it.activityInfo.packageName,
                    label = it.loadLabel(packageManager).toString(),
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
    }

    private fun readBatteryPct(): Int {
        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager ?: return 0
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
    }

    private fun pillDrawable(color: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx.toFloat()
        }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Ethereal Desktop UI",
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("EtherealLapdock Desktop")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .build()
}