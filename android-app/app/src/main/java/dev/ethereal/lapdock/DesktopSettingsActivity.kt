package dev.ethereal.lapdock

import android.app.ActivityOptions
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import dev.ethereal.lapdock.window.RotationOverlayService
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class DesktopSettingsActivity : ComponentActivity() {

    private val background = Color(0xFF12171C)
    private val card = Color(0xFF1B232B)
    private val accent = Color(0xFF3FB8C9)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchDisplayId = intent.getIntExtra("display_id", display?.displayId ?: 0)
        val mainDisplay = intent.getBooleanExtra("main_display", false)
        setContent {
            MaterialTheme {
                Surface(color = background, modifier = Modifier.fillMaxSize()) {
                    DesktopSettingsScreen(
                        launchDisplayId = launchDisplayId,
                        mainDisplay = mainDisplay,
                        card = card,
                        accent = accent,
                        onOpenWindowControl = { openWindowControlSettings(launchDisplayId) },
                        onOpenOverlayPermission = { openOverlayPermission() },
                        onRestartOverlay = { restartDesktopOverlay(launchDisplayId, mainDisplay) },
                        onClose = { finish() },
                    )
                }
            }
        }
    }

    private fun openWindowControlSettings(displayId: Int) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(RotationOverlayService.EXTRA_INITIAL_TAB, RotationOverlayService.TAB_WINDOW)
        }
        val opts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && displayId > 0) {
            ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        } else {
            null
        }
        runCatching { startActivity(intent, opts) }
    }

    private fun openOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
    }

    private fun restartDesktopOverlay(displayId: Int, mainDisplay: Boolean) {
        if (mainDisplay) {
            MainDisplayOverlayService.sync(this)
            return
        }
        val intent = Intent().apply {
            setClassName(packageName, "dev.ethereal.lapdock.DesktopOverlayService")
            if (displayId > 0) putExtra("display_id", displayId)
        }
        runCatching { ContextCompat.startForegroundService(this, intent) }
    }
}

@Composable
private fun DesktopSettingsScreen(
    launchDisplayId: Int,
    mainDisplay: Boolean,
    card: Color,
    accent: Color,
    onOpenWindowControl: () -> Unit,
    onOpenOverlayPermission: () -> Unit,
    onRestartOverlay: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var position by remember { mutableStateOf(DesktopPrefs.taskbarPosition(context, mainDisplay)) }
    var horizontalSizeDp by remember { mutableIntStateOf(DesktopPrefs.taskbarHorizontalSizeDp(context, mainDisplay)) }
    var verticalSizeDp by remember { mutableIntStateOf(DesktopPrefs.taskbarVerticalSizeDp(context, mainDisplay)) }
    var autoHide by remember { mutableStateOf(DesktopPrefs.taskbarAutoHide(context, mainDisplay)) }
    var toolbarEnabled by remember { mutableStateOf(DesktopPrefs.taskbarToolbarEnabled(context)) }
    var showToolbarLabels by remember { mutableStateOf(DesktopPrefs.taskbarShowToolbarLabels(context)) }
    var showTaskLabels by remember { mutableStateOf(DesktopPrefs.taskbarShowTaskLabels(context)) }
    var toolbarLengthDp by remember { mutableIntStateOf(DesktopPrefs.taskbarToolbarLengthDp(context)) }
    var taskbarLocked by remember { mutableStateOf(DesktopPrefs.taskbarLocked(context)) }
    var allowOverlayOnSettings by remember { mutableStateOf(DesktopPrefs.allowOverlayOnSettings(context)) }
    var touchpadNaturalScroll by remember { mutableStateOf(DesktopPrefs.touchpadNaturalScroll(context)) }
    var titleBarEnabled by remember { mutableStateOf(DesktopPrefs.titleBarEnabled(context)) }
    var titleBarHeightDp by remember { mutableIntStateOf(DesktopPrefs.titleBarHeightDp(context)) }
    var titleBarButtons by remember { mutableStateOf(DesktopPrefs.titleBarButtons(context)) }
    var homeMode by remember { mutableStateOf(DesktopPrefs.homeAppMode(context)) }
    var customHomePkg by remember { mutableStateOf(DesktopPrefs.customHomePackage(context)) }
    var mainOverlay by remember { mutableStateOf(DesktopPrefs.mainDisplayOverlay(context)) }
    val installedHomes = remember { DesktopPrefs.listInstalledHomeApps(context) }
    val phoneDefaultHome = remember { DesktopPrefs.resolvePhoneDefaultHomePackage(context) }
    val overlayAllowed = Settings.canDrawOverlays(context)
    var toolbars by remember { mutableStateOf(DesktopPrefs.taskbarToolbars(context)) }
    var linkOpenerPkg by remember { mutableStateOf(DesktopPrefs.linkOpenerPackage(context)) }
    val linkOpeners = remember { DesktopPrefs.listInstalledLinkOpeners(context) }
    var pendingLinkToolbarIndex by remember { mutableIntStateOf(-1) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && pendingLinkToolbarIndex >= 0) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val label = TaskbarLinkResolver.resolveLabel(context, uri, TaskbarLink.Kind.FOLDER)
            DesktopPrefs.addLinkToToolbar(
                context,
                pendingLinkToolbarIndex,
                TaskbarLink(TaskbarLink.Kind.FOLDER, label, uri.toString()),
            )
            toolbars = DesktopPrefs.taskbarToolbars(context)
        }
        pendingLinkToolbarIndex = -1
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && pendingLinkToolbarIndex >= 0) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val label = TaskbarLinkResolver.resolveLabel(context, uri, TaskbarLink.Kind.FILE)
            DesktopPrefs.addLinkToToolbar(
                context,
                pendingLinkToolbarIndex,
                TaskbarLink(TaskbarLink.Kind.FILE, label, uri.toString()),
            )
            toolbars = DesktopPrefs.taskbarToolbars(context)
        }
        pendingLinkToolbarIndex = -1
    }
    val newFolderToolbarPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val label = TaskbarLinkResolver.resolveLabel(context, uri, TaskbarLink.Kind.FOLDER)
            DesktopPrefs.addToolbar(
                context,
                TaskbarToolbar(TaskbarToolbar.Kind.FOLDER, label, folderUri = uri.toString()),
            )
            toolbars = DesktopPrefs.taskbarToolbars(context)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Ethereal Desktop 設定",
                color = accent,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
            )
            OutlinedButton(onClick = onClose) {
                Text("閉じる", color = accent)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("メイン画面", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("メイン画面にもタスクバーを表示", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = mainOverlay,
                    onCheckedChange = {
                        mainOverlay = it
                        DesktopPrefs.setMainDisplayOverlay(context, it)
                        MainDisplayOverlayService.sync(context)
                    },
                )
            }
            Text(
                text = "ONにすると、ラップドック接続中もスマホ本体の画面にデスクトップUIを表示する。",
                color = Color(0xFF8A97A3),
                fontSize = 13.sp,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("タスクバー (Windows 風)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)

            Text("配置位置（変更すると即反映）", color = Color(0xFF8A97A3), fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SelectChip("下 (横)", position == TaskbarPosition.BOTTOM, accent) {
                    position = TaskbarPosition.BOTTOM
                    DesktopPrefs.setTaskbarPosition(context, TaskbarPosition.BOTTOM, mainDisplay)
                }
                SelectChip("上 (横)", position == TaskbarPosition.TOP, accent) {
                    position = TaskbarPosition.TOP
                    DesktopPrefs.setTaskbarPosition(context, TaskbarPosition.TOP, mainDisplay)
                }
                SelectChip("左 (縦)", position == TaskbarPosition.LEFT, accent) {
                    position = TaskbarPosition.LEFT
                    DesktopPrefs.setTaskbarPosition(context, TaskbarPosition.LEFT, mainDisplay)
                }
            }

            Text(
                text = "横バー高さ (現在: ${horizontalSizeDp}dp / 端ドラッグで 40〜96dp 調整可)",
                color = Color(0xFF8A97A3),
                fontSize = 14.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(44, 52, 60, 72).forEach { dp ->
                    SelectChip("${dp}dp", horizontalSizeDp == dp, accent) {
                        horizontalSizeDp = dp
                        DesktopPrefs.setTaskbarHorizontalSizeDp(context, dp, mainDisplay)
                    }
                }
            }

            Text(
                text = "縦バー幅 (現在: ${verticalSizeDp}dp / 端ドラッグで 44〜280dp 調整可)",
                color = Color(0xFF8A97A3),
                fontSize = 14.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(56, 64, 140, 200).forEach { dp ->
                    SelectChip("${dp}dp", verticalSizeDp == dp, accent) {
                        verticalSizeDp = dp
                        DesktopPrefs.setTaskbarVerticalSizeDp(context, dp, mainDisplay)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("ピン留めアプリを分離表示", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = toolbarEnabled,
                    onCheckedChange = {
                        toolbarEnabled = it
                        DesktopPrefs.setTaskbarToolbarEnabled(context, it)
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("ラベルを表示 (ピン留めアプリ・ツールバー)", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = showToolbarLabels,
                    onCheckedChange = {
                        showToolbarLabels = it
                        DesktopPrefs.setTaskbarShowToolbarLabels(context, it)
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("実行中タスクのラベルを表示", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = showTaskLabels,
                    onCheckedChange = {
                        showTaskLabels = it
                        DesktopPrefs.setTaskbarShowTaskLabels(context, it)
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("タスクバーを固定 (ドラッグ移動・リサイズ無効)", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = taskbarLocked,
                    onCheckedChange = {
                        taskbarLocked = it
                        DesktopPrefs.setTaskbarLocked(context, it)
                    },
                )
            }

            if (toolbarLengthDp > 0) {
                OutlinedButton(
                    onClick = {
                        toolbarLengthDp = 0
                        DesktopPrefs.setTaskbarToolbarLengthDp(context, 0)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("ピン留めアプリ領域の幅 (${toolbarLengthDp}dp) を自動フィットに戻す", color = accent)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("自動隠蔽 (作業領域100%)", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = autoHide,
                    onCheckedChange = {
                        autoHide = it
                        DesktopPrefs.setTaskbarAutoHide(context, it, mainDisplay)
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("設定アプリでも表示 (推奨)", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = allowOverlayOnSettings,
                    onCheckedChange = {
                        allowOverlayOnSettings = it
                        DesktopPrefs.setAllowOverlayOnSettings(context, it)
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("タッチパッド: スクロール方向反転 (ナチュラル)", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = touchpadNaturalScroll,
                    onCheckedChange = {
                        touchpadNaturalScroll = it
                        DesktopPrefs.setTouchpadNaturalScroll(context, it)
                    },
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("ツールバー (タスクバーに追加・複数可)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (toolbars.isEmpty()) {
                Text(
                    text = "未登録。フォルダツールバーは中身を展開してファイルまで辿れる。",
                    color = Color(0xFF8A97A3),
                    fontSize = 13.sp,
                )
            }
            toolbars.forEachIndexed { index, tb ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF12171C), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = (if (tb.kind == TaskbarToolbar.Kind.FOLDER) "📁 " else "🔗 ") +
                                tb.title.ifEmpty { if (tb.kind == TaskbarToolbar.Kind.FOLDER) "フォルダ" else "リンク" },
                            color = Color.White,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = {
                            DesktopPrefs.moveToolbar(context, index, -1)
                            toolbars = DesktopPrefs.taskbarToolbars(context)
                        }) {
                            Text("↑", color = accent)
                        }
                        OutlinedButton(onClick = {
                            DesktopPrefs.moveToolbar(context, index, 1)
                            toolbars = DesktopPrefs.taskbarToolbars(context)
                        }) {
                            Text("↓", color = accent)
                        }
                        OutlinedButton(onClick = {
                            DesktopPrefs.removeToolbarAt(context, index)
                            toolbars = DesktopPrefs.taskbarToolbars(context)
                        }) {
                            Text("削除", color = accent)
                        }
                    }
                    if (tb.kind == TaskbarToolbar.Kind.LINKS) {
                        tb.links.forEach { link ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = (if (link.kind == TaskbarLink.Kind.FOLDER) "📁 " else "📄 ") + link.label,
                                    color = Color(0xFFCBD5DF),
                                    fontSize = 13.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(onClick = {
                                    DesktopPrefs.removeLinkFromToolbar(context, index, link.uri)
                                    toolbars = DesktopPrefs.taskbarToolbars(context)
                                }) {
                                    Text("削除", color = accent)
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                pendingLinkToolbarIndex = index
                                folderPicker.launch(null)
                            }) {
                                Text("フォルダを追加", color = accent)
                            }
                            OutlinedButton(onClick = {
                                pendingLinkToolbarIndex = index
                                filePicker.launch(arrayOf("*/*"))
                            }) {
                                Text("ファイルを追加", color = accent)
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { newFolderToolbarPicker.launch(null) }) {
                    Text("＋フォルダツールバー", color = accent)
                }
                OutlinedButton(onClick = {
                    val nextNum = toolbars.count { it.kind == TaskbarToolbar.Kind.LINKS } + 1
                    DesktopPrefs.addToolbar(
                        context,
                        TaskbarToolbar(TaskbarToolbar.Kind.LINKS, "リンク${nextNum}"),
                    )
                    toolbars = DesktopPrefs.taskbarToolbars(context)
                }) {
                    Text("＋リンクツールバー", color = accent)
                }
            }
            Text("フォルダ・ファイルを開くアプリ", color = Color(0xFF8A97A3), fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SelectChip("システム既定", linkOpenerPkg.isEmpty(), accent) {
                    linkOpenerPkg = ""
                    DesktopPrefs.setLinkOpenerPackage(context, "")
                }
                linkOpeners.forEach { opt ->
                    SelectChip(opt.label, linkOpenerPkg == opt.packageName, accent) {
                        linkOpenerPkg = opt.packageName
                        DesktopPrefs.setLinkOpenerPackage(context, opt.packageName)
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("ホームアプリ (デスクトップ背景)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SelectChip("スマホ本体と同じ", homeMode == HomeAppMode.FOLLOW_PHONE, accent) {
                    homeMode = HomeAppMode.FOLLOW_PHONE
                    DesktopPrefs.setHomeAppMode(context, HomeAppMode.FOLLOW_PHONE)
                }
                SelectChip("独自に指定", homeMode == HomeAppMode.CUSTOM, accent) {
                    homeMode = HomeAppMode.CUSTOM
                    if (customHomePkg.isEmpty()) {
                        val fallback = installedHomes.firstOrNull()?.packageName.orEmpty()
                        customHomePkg = fallback
                        if (fallback.isNotEmpty()) {
                            DesktopPrefs.setCustomHomePackage(context, fallback)
                        }
                    }
                    DesktopPrefs.setHomeAppMode(context, HomeAppMode.CUSTOM)
                }
            }
            if (homeMode == HomeAppMode.FOLLOW_PHONE) {
                Text(
                    text = "現在の本体ホーム: ${phoneDefaultHome ?: "未検出"}",
                    color = Color(0xFF8A97A3),
                    fontSize = 13.sp,
                )
            } else {
                Text("使用するホームアプリを選択（全面表示）", color = Color(0xFF8A97A3), fontSize = 13.sp)
                installedHomes.forEach { opt ->
                    val selected = customHomePkg == opt.packageName
                    Button(
                        onClick = {
                            customHomePkg = opt.packageName
                            DesktopPrefs.setCustomHomePackage(context, opt.packageName)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selected) accent else Color(0xFF2A343E),
                            contentColor = if (selected) Color.White else Color(0xFFCBD5DF),
                        ),
                    ) {
                        Text("${opt.label} (${opt.packageName})")
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("ミニマルタイトルバー", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("タイトルバー表示", color = Color.White, fontSize = 15.sp)
                Switch(
                    checked = titleBarEnabled,
                    onCheckedChange = {
                        titleBarEnabled = it
                        DesktopPrefs.setTitleBarEnabled(context, it)
                    },
                )
            }
            Text("高さ (dp)", color = Color(0xFF8A97A3), fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(28, 32, 38).forEach { dp ->
                    SelectChip("${dp}dp", titleBarHeightDp == dp, accent) {
                        titleBarHeightDp = dp
                        DesktopPrefs.setTitleBarHeightDp(context, dp)
                    }
                }
            }
            TitleBarButtonSettingsSection(
                buttons = titleBarButtons,
                accent = accent,
                onButtonsChange = { updated ->
                    titleBarButtons = updated
                    DesktopPrefs.setTitleBarButtons(context, updated)
                },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(card, RoundedCornerShape(12.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("オーバーレイ・デスクトップ管理", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "オーバーレイ権限: ${if (overlayAllowed) "許可済み" else "未許可"} / 表示ディスプレイ: $launchDisplayId",
                color = Color(0xFF8A97A3),
                fontSize = 13.sp,
            )
            if (!overlayAllowed) {
                Button(
                    onClick = onOpenOverlayPermission,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD98A3C)),
                ) {
                    Text("オーバーレイ権限を許可する")
                }
            }
            OutlinedButton(
                onClick = onOpenWindowControl,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("本体画面の回転ガード・スナップ設定を開く", color = accent)
            }
            OutlinedButton(
                onClick = onRestartOverlay,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("デスクトップUIを再起動 / 反映", color = accent)
            }
        }
    }
}

@Composable
private fun SelectChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) accent else Color(0xFF2A343E),
            contentColor = if (selected) Color.White else Color(0xFF8A97A3),
        ),
    ) {
        Text(label)
    }
}