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
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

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
    ) { /* Permission result is advisory only. */ }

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
            if (!granted) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        refreshNetworkState()
        handleAccessoryIntent(intent)

        setContent {
            MaterialTheme {
                Surface(color = background, modifier = Modifier.fillMaxSize()) {
                    MainScreen(
                        onStart = { beginCapture() },
                        onStop = { stopCaptureService() },
                        onRefreshAddresses = { refreshNetworkState() },
                        maxLongSide = maxLongSide,
                        fps = fps,
                        bitrateMbps = bitrateMbps,
                        onSelectMaxLongSide = { maxLongSide = it },
                        onSelectFps = { fps = it },
                        onSelectBitrate = { bitrateMbps = it },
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
        refreshNetworkState()
        handleAccessoryIntent(intent)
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
    }

    private fun refreshNetworkState() {
        val accessory = findLapdockAccessory(usbManager)
        StreamStateHolder.update {
            it.copy(
                aoaDetected = accessory != null,
                localAddresses = listLocalIpv4Addresses(),
                usbTethering = detectUsbTethering(),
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
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefreshAddresses: () -> Unit,
    maxLongSide: Int,
    fps: Int,
    bitrateMbps: Int,
    onSelectMaxLongSide: (Int) -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectBitrate: (Int) -> Unit,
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
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "EtherealLapdock",
            color = accent,
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
        )

        StatusCard(state, card, accent)

        UsbAoaCard(
            detected = state.aoaDetected,
            connected = state.aoaConnected,
            label = state.aoaLabel,
            card = card,
            accent = accent,
        )

        if (!state.aoaDetected && !state.aoaConnected) {
            UsbTetheringCard(
                status = state.usbTethering,
                card = card,
                accent = accent,
                onOpenSettings = { openTetheringSettings(context) },
            )
        }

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

        UpdateCard(currentVersion = BuildConfig.VERSION_NAME)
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
        connected -> "USB AOA 直結: 配信中 (テザリング不要)"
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

@Composable
private fun UsbTetheringCard(
    status: UsbTetheringStatus,
    card: Color,
    accent: Color,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(card, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (status.active) "USBテザリング: ON" else "USBテザリング: OFF",
            color = if (status.active) accent else Color(0xFFE0A860),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
        )
        if (status.active) {
            Text(
                text = "${status.interfaceName} (${status.ipAddress})",
                color = Color(0xFF8A97A3),
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
            )
            OutlinedButton(onClick = onOpenSettings) {
                Text("テザリング設定を開く", color = accent)
            }
        } else {
            Text(
                text = "tpg1 に映すには USBテザリングを ON にしてください",
                color = Color(0xFF8A97A3),
                fontSize = 13.sp,
            )
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFD98A3C),
                    contentColor = Color.White,
                ),
            ) {
                Text("USBテザリング設定を開く", fontWeight = FontWeight.Bold)
            }
        }
    }
}