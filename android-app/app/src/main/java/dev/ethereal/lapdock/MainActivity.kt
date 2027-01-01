package dev.ethereal.lapdock

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.ethereal.lapdock.window.DownAction
import dev.ethereal.lapdock.window.ModifierKey
import dev.ethereal.lapdock.window.RotationMode
import dev.ethereal.lapdock.window.RotationOverlayService
import dev.ethereal.lapdock.window.ServiceStatusBus
import dev.ethereal.lapdock.window.WindowControlTabContent
import dev.ethereal.lapdock.window.WindowPrefs
import dev.ethereal.lapdock.window.isWindowAccessibilityServiceEnabled
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    companion object {
        private const val ACTION_USB_PERMISSION = "dev.ethereal.lapdock.action.USB_PERMISSION"
    }

    private val background = Color(0xFF12171C)
    private val card = Color(0xFF1B232B)
    private val accent = Color(0xFF3FB8C9)

    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var usbManager: UsbManager

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, recvIntent: Intent?) {
            if (recvIntent?.action != ACTION_USB_PERMISSION) return
            val granted = recvIntent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            refreshNetworkState()
            if (granted) {
                if (StreamStateHolder.state.value.isStreaming) {
                    refreshAoaOnService()
                } else {
                    launchProjectionPrompt()
                }
            }
        }
    }

    // 0 = ホスト解像度自動合わせ
    private var maxLongSide by mutableStateOf(0)
    private var fps by mutableStateOf(60)
    private var bitrateMbps by mutableStateOf(12)
    private var port by mutableStateOf(8080)

    private var selectedTab by mutableStateOf(RotationOverlayService.TAB_LAPDOCK)
    private var canDrawOverlays by mutableStateOf(false)
    private var accessibilityEnabled by mutableStateOf(false)
    private var notificationGranted by mutableStateOf(true)
    private var rotationMode by mutableStateOf(RotationMode.OFF)
    private var modifierKey by mutableStateOf(ModifierKey.META)
    private var downAction by mutableStateOf(DownAction.HOME)
    private var gestureSnapEnabled by mutableStateOf(true)
    private var autoStartOnBoot by mutableStateOf(true)

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val data: Intent? = result.data
            if (data != null) {
                startCaptureService(result.resultCode, data)
            }
        }
    }

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationGranted = granted }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        val permFilter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbPermissionReceiver, permFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbPermissionReceiver, permFilter)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            notificationGranted = granted
            if (!granted) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        applyInitialTab(intent)
        refreshNetworkState()
        refreshWindowStates()
        handleAccessoryIntent(intent)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = accent,
                    onPrimary = background,
                    background = background,
                    onBackground = Color(0xFFF0F4F8),
                    surface = card,
                    onSurface = Color(0xFFF0F4F8),
                ),
            ) {
                Surface(color = background, modifier = Modifier.fillMaxSize()) {
                    MainScreen(
                        selectedTab = selectedTab,
                        onSelectTab = { selectedTab = it },
                        onStart = { beginCapture() },
                        onStop = { stopCaptureService() },
                        onRefreshAddresses = { refreshNetworkState() },
                        maxLongSide = maxLongSide,
                        fps = fps,
                        bitrateMbps = bitrateMbps,
                        onSelectMaxLongSide = { maxLongSide = it },
                        onSelectFps = { fps = it },
                        onSelectBitrate = { bitrateMbps = it },
                        canDrawOverlays = canDrawOverlays,
                        accessibilityEnabled = accessibilityEnabled,
                        notificationGranted = notificationGranted,
                        rotationMode = rotationMode,
                        modifierKey = modifierKey,
                        downAction = downAction,
                        gestureSnapEnabled = gestureSnapEnabled,
                        autoStartOnBoot = autoStartOnBoot,
                        onRequestNotificationPermission = ::requestNotificationPermission,
                        onOpenOverlaySettings = ::openOverlaySettings,
                        onOpenAccessibilitySettings = ::openAccessibilitySettings,
                        onOpenAppDetails = ::openAppDetails,
                        onRotationModeSelected = ::selectRotationMode,
                        onModifierKeySelected = ::selectModifierKey,
                        onDownActionSelected = ::selectDownAction,
                        onGestureSnapEnabledChanged = ::updateGestureSnapEnabled,
                        onAutoStartOnBootChanged = ::updateAutoStartOnBoot,
                        background = background,
                        card = card,
                        accent = accent,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyInitialTab(intent)
        refreshNetworkState()
        refreshWindowStates()
        handleAccessoryIntent(intent)
    }

    private fun applyInitialTab(incoming: Intent?) {
        val tab = incoming?.getStringExtra(RotationOverlayService.EXTRA_INITIAL_TAB) ?: return
        if (tab == RotationOverlayService.TAB_WINDOW || tab == RotationOverlayService.TAB_LAPDOCK) {
            selectedTab = tab
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(usbPermissionReceiver)
        } catch (_: Exception) {
            // Ignore.
        }
        super.onDestroy()
    }

    private fun handleAccessoryIntent(incoming: Intent?) {
        if (incoming?.action != UsbManager.ACTION_USB_ACCESSORY_ATTACHED) return
        if (StreamStateHolder.state.value.isStreaming) {
            refreshAoaOnService()
        } else {
            beginCapture()
        }
    }

    private fun beginCapture() {
        val accessory = findLapdockAccessory(usbManager)
        if (accessory != null && !usbManager.hasPermission(accessory)) {
            val permIntent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pending = PendingIntent.getBroadcast(this, 0, permIntent, flags)
            usbManager.requestPermission(accessory, pending)
            return
        }
        launchProjectionPrompt()
    }

    private fun launchProjectionPrompt() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            projectionManager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay(),
            )
        } else {
            projectionManager.createScreenCaptureIntent()
        }
        captureLauncher.launch(intent)
    }

    private fun refreshAoaOnService() {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_REFRESH_AOA
        }
        startService(intent)
    }

    private fun startCaptureService(resultCode: Int, data: Intent) {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_START
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            putExtra(ScreenCaptureService.EXTRA_MAX_LONG_SIDE, maxLongSide)
            putExtra(ScreenCaptureService.EXTRA_FPS, fps)
            putExtra(ScreenCaptureService.EXTRA_BITRATE_MBPS, bitrateMbps)
            putExtra(ScreenCaptureService.EXTRA_PORT, port)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    override fun onResume() {
        super.onResume()
        refreshNetworkState()
        refreshWindowStates()
    }

    private fun refreshWindowStates() {
        canDrawOverlays = Settings.canDrawOverlays(this)
        accessibilityEnabled =
            isWindowAccessibilityServiceEnabled(this) || ServiceStatusBus.accessibilityConnected.value
        notificationGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        rotationMode = WindowPrefs.rotationMode(this)
        ServiceStatusBus.activeMode.value = rotationMode
        modifierKey = WindowPrefs.modifierKey(this)
        downAction = WindowPrefs.downAction(this)
        gestureSnapEnabled = WindowPrefs.gestureSnapEnabled(this)
        autoStartOnBoot = WindowPrefs.autoStartOnBoot(this)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openOverlaySettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
            )
        }
    }

    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    private fun openAppDetails() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            )
        }
    }

    private fun selectRotationMode(mode: RotationMode) {
        if (mode != RotationMode.OFF && !canDrawOverlays) {
            Toast.makeText(this, "先にオーバーレイ権限を許可してね", Toast.LENGTH_SHORT).show()
            return
        }
        RotationOverlayService.applyMode(this, mode)
        rotationMode = mode
    }

    private fun selectModifierKey(key: ModifierKey) {
        modifierKey = key
        WindowPrefs.setModifierKey(this, key)
    }

    private fun selectDownAction(action: DownAction) {
        downAction = action
        WindowPrefs.setDownAction(this, action)
    }

    private fun updateGestureSnapEnabled(enabled: Boolean) {
        gestureSnapEnabled = enabled
        WindowPrefs.setGestureSnapEnabled(this, enabled)
    }

    private fun updateAutoStartOnBoot(enabled: Boolean) {
        autoStartOnBoot = enabled
        WindowPrefs.setAutoStartOnBoot(this, enabled)
    }

    private fun refreshNetworkState() {
        val accessory = findLapdockAccessory(usbManager)
        StreamStateHolder.update {
            it.copy(
                aoaDetected = accessory != null,
                localAddresses = listLocalIpv4Addresses(),
            )
        }
    }

    private fun stopCaptureService() {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP
        }
        startService(intent)
    }
}

@Composable
private fun MainScreen(
    selectedTab: String,
    onSelectTab: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefreshAddresses: () -> Unit,
    maxLongSide: Int,
    fps: Int,
    bitrateMbps: Int,
    onSelectMaxLongSide: (Int) -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectBitrate: (Int) -> Unit,
    canDrawOverlays: Boolean,
    accessibilityEnabled: Boolean,
    notificationGranted: Boolean,
    rotationMode: RotationMode,
    modifierKey: ModifierKey,
    downAction: DownAction,
    gestureSnapEnabled: Boolean,
    autoStartOnBoot: Boolean,
    onRequestNotificationPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onRotationModeSelected: (RotationMode) -> Unit,
    onModifierKeySelected: (ModifierKey) -> Unit,
    onDownActionSelected: (DownAction) -> Unit,
    onGestureSnapEnabledChanged: (Boolean) -> Unit,
    onAutoStartOnBootChanged: (Boolean) -> Unit,
    background: Color,
    card: Color,
    accent: Color,
) {
    val state by StreamStateHolder.state.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        while (true) {
            onRefreshAddresses()
            delay(2000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "EtherealLapdock",
                color = accent,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                color = Color(0xFF8A97A3),
                fontSize = 12.sp,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(12.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MainTabChip(
                label = "Lapdock 配信",
                selected = selectedTab == RotationOverlayService.TAB_LAPDOCK,
                accent = accent,
                sheet = background,
                modifier = Modifier.weight(1f),
            ) { onSelectTab(RotationOverlayService.TAB_LAPDOCK) }
            MainTabChip(
                label = "画面回転・スナップ",
                selected = selectedTab == RotationOverlayService.TAB_WINDOW,
                accent = accent,
                sheet = background,
                modifier = Modifier.weight(1f),
            ) { onSelectTab(RotationOverlayService.TAB_WINDOW) }
        }

        if (selectedTab == RotationOverlayService.TAB_LAPDOCK) {
            StatusCard(state, card, accent)

            UsbAoaCard(
                detected = state.aoaDetected,
                connected = state.aoaConnected,
                label = state.aoaLabel,
                card = card,
                accent = accent,
            )

            Button(
                onClick = { if (state.isStreaming) onStop() else onStart() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.isStreaming) Color(0xFFB8433F) else accent,
                    contentColor = Color.White,
                ),
            ) {
                Text(
                    text = if (state.isStreaming) "配信を停止" else "配信を開始",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            SettingsCard(
                card = card,
                accent = accent,
                locked = state.isStreaming,
                maxLongSide = maxLongSide,
                fps = fps,
                bitrateMbps = bitrateMbps,
                onSelectMaxLongSide = onSelectMaxLongSide,
                onSelectFps = onSelectFps,
                onSelectBitrate = onSelectBitrate,
            )

            OutlinedButton(
                onClick = {
                    context.startActivity(Intent(context, DesktopSettingsActivity::class.java))
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("デスクトップUI設定 (タスクバー / タイトルバー)", color = accent)
            }

            AddressCard(state, card, accent, onRefreshAddresses, context)
        } else {
            WindowControlTabContent(
                canDrawOverlays = canDrawOverlays,
                accessibilityEnabled = accessibilityEnabled,
                notificationGranted = notificationGranted,
                rotationMode = rotationMode,
                modifierKey = modifierKey,
                downAction = downAction,
                gestureSnapEnabled = gestureSnapEnabled,
                autoStartOnBoot = autoStartOnBoot,
                onRequestNotificationPermission = onRequestNotificationPermission,
                onOpenOverlaySettings = onOpenOverlaySettings,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onOpenAppDetails = onOpenAppDetails,
                onRotationModeSelected = onRotationModeSelected,
                onModifierKeySelected = onModifierKeySelected,
                onDownActionSelected = onDownActionSelected,
                onGestureSnapEnabledChanged = onGestureSnapEnabledChanged,
                onAutoStartOnBootChanged = onAutoStartOnBootChanged,
            )
        }

        UpdateCard(currentVersion = BuildConfig.VERSION_NAME)
    }
}

@Composable
private fun MainTabChip(
    label: String,
    selected: Boolean,
    accent: Color,
    sheet: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) accent.copy(alpha = 0.2f) else sheet)
            .border(1.dp, if (selected) accent else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) accent else Color(0xFF94A3B8),
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun StatusCard(state: StreamUiState, card: Color, accent: Color) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(card, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = if (state.isStreaming) "配信中" else "待機中",
            color = if (state.isStreaming) accent else Color(0xFF8A97A3),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
        )
        if (state.isStreaming && state.width > 0) {
            val hostInfo = if (state.hostWidth > 0 && state.hostHeight > 0) {
                " (ホスト: ${state.hostWidth}x${state.hostHeight})"
            } else {
                ""
            }
            Text(
                text = "${state.width}x${state.height}$hostInfo",
                color = Color(0xFF8A97A3),
                fontSize = 14.sp,
            )
        }
        Text(
            text = if (state.clientConnected && state.clientAddress != null) {
                "接続クライアント: ${state.clientAddress}"
            } else {
                "接続クライアント: なし"
            },
            color = Color(0xFF8A97A3),
            fontSize = 14.sp,
        )
        state.lastError?.let { err ->
            Text(text = err, color = Color(0xFFE06C60), fontSize = 14.sp)
        }
    }
}

@Composable
private fun SettingsCard(
    card: Color,
    accent: Color,
    locked: Boolean,
    maxLongSide: Int,
    fps: Int,
    bitrateMbps: Int,
    onSelectMaxLongSide: (Int) -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectBitrate: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(card, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("設定", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)

        Text("解像度", color = Color(0xFF8A97A3), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OptionButton("自動", maxLongSide == 0, locked, accent) { onSelectMaxLongSide(0) }
            OptionButton("4K", maxLongSide == 3840, locked, accent) { onSelectMaxLongSide(3840) }
            OptionButton("2.5K", maxLongSide == 2560, locked, accent) { onSelectMaxLongSide(2560) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OptionButton("1080p", maxLongSide == 1920, locked, accent) { onSelectMaxLongSide(1920) }
            OptionButton("720p", maxLongSide == 1280, locked, accent) { onSelectMaxLongSide(1280) }
        }

        Text("FPS", color = Color(0xFF8A97A3), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OptionButton("60", fps == 60, locked, accent) { onSelectFps(60) }
            OptionButton("30", fps == 30, locked, accent) { onSelectFps(30) }
        }

        Text("ビットレート", color = Color(0xFF8A97A3), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OptionButton("16M", bitrateMbps == 16, locked, accent) { onSelectBitrate(16) }
            OptionButton("12M", bitrateMbps == 12, locked, accent) { onSelectBitrate(12) }
            OptionButton("8M", bitrateMbps == 8, locked, accent) { onSelectBitrate(8) }
            OptionButton("4M", bitrateMbps == 4, locked, accent) { onSelectBitrate(4) }
        }

        if (locked) {
            Text("配信停止中のみ変更できます", color = Color(0xFF8A97A3), fontSize = 12.sp)
        }
    }
}

@Composable
private fun AddressCard(
    state: StreamUiState,
    card: Color,
    accent: Color,
    onRefresh: () -> Unit,
    context: Context,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(card, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("接続先", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = onRefresh) {
                Text("更新", color = accent)
            }
        }
        if (state.localAddresses.isEmpty()) {
            Text("IP アドレスが見つかりません", color = Color(0xFF8A97A3), fontSize = 14.sp)
        } else {
            state.localAddresses.forEach { ip ->
                Text(
                    text = "tcp://$ip:${state.port}",
                    color = accent,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
private fun OptionButton(
    label: String,
    selected: Boolean,
    locked: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = !locked,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) accent else Color(0xFF2A343E),
            contentColor = if (selected) Color.White else Color(0xFF8A97A3),
        ),
    ) {
        Text(label)
    }
}

@Composable
private fun UsbAoaCard(
    detected: Boolean,
    connected: Boolean,
    label: String?,
    card: Color,
    accent: Color,
) {
    val statusText = when {
        connected -> "USB AOA 直結: 配信中"
        detected -> "USB AOA 直結: 検出済み (配信開始で接続)"
        else -> "USB AOA 直結: 未接続"
    }
    val statusColor = when {
        connected -> accent
        detected -> Color(0xFF7AD4A6)
        else -> Color(0xFF8A97A3)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(card, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = statusText,
            color = statusColor,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
        if (label != null) {
            Text(
                text = label,
                color = Color(0xFF8A97A3),
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
            )
        } else if (detected) {
            Text(
                text = "USBケーブル 1 本で映像と入力を直接転送できます",
                color = Color(0xFF8A97A3),
                fontSize = 13.sp,
            )
        }
    }
}