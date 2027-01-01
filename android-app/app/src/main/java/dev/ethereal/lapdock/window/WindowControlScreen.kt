package dev.ethereal.lapdock.window

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val WAccent = Color(0xFF3FB8C9)
private val WSheet = Color(0xFF12171C)
private val WCard = Color(0xFF1B232B)
private val WText = Color(0xFFF0F4F8)
private val WMuted = Color(0xFF94A3B8)
private val WGood = Color(0xFF34D399)
private val WWarn = Color(0xFFFBBF24)

@Composable
fun WindowControlTabContent(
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
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val activeMode = ServiceStatusBus.activeMode.value
            WindowStatusChip(
                text = activeMode.label,
                color = if (activeMode == RotationMode.OFF) WMuted else WAccent,
            )
            WindowStatusChip(
                text = if (accessibilityEnabled) "ユーザー補助 ON" else "ユーザー補助 OFF",
                color = if (accessibilityEnabled) WGood else WWarn,
            )
        }

        WindowSectionCard("画面回転ガード (本体 Display 0)") {
            Text(
                "OSの画面向きに従いつつ、横持ち中にアプリが勝手に縦表示へ戻す動きを止めます。",
                color = WMuted,
                fontSize = 12.sp,
            )
            WindowOptionChip(
                text = RotationMode.FOLLOW_USER.label,
                selected = rotationMode == RotationMode.FOLLOW_USER,
                modifier = Modifier.fillMaxWidth(),
            ) { onRotationModeSelected(RotationMode.FOLLOW_USER) }

            val otherModes = RotationMode.entries.filter { it != RotationMode.FOLLOW_USER }
            otherModes.chunked(2).forEach { rowModes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowModes.forEach { mode ->
                        WindowOptionChip(
                            text = mode.label,
                            selected = mode == rotationMode,
                            modifier = Modifier.weight(1f),
                        ) { onRotationModeSelected(mode) }
                    }
                }
            }
        }

        WindowSectionCard("権限セットアップ") {
            WindowPermissionRow("オーバーレイ権限 (回転ガードに必須)", canDrawOverlays) {
                WindowActionButton("設定を開く") { onOpenOverlaySettings() }
            }
            WindowPermissionRow("ユーザー補助サービス (キーボードスナップ用)", accessibilityEnabled) {
                WindowActionButton("設定を開く") { onOpenAccessibilitySettings() }
            }
            WindowPermissionRow("通知権限", notificationGranted) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationGranted) {
                    WindowActionButton("要求する") { onRequestNotificationPermission() }
                }
            }
            Text(
                "Android 13以降でストア以外から導入すると「制限付き設定」が有効になり権限付与を拒否することがあります。付与できない場合はアプリ情報を開き「制限付き設定を解除」してください。",
                color = WMuted,
                fontSize = 12.sp,
            )
            WindowActionButton("アプリ情報を開く") { onOpenAppDetails() }
        }

        WindowSectionCard("キーボードスナップ設定 (Display 0)") {
            Text("修飾キー", color = WMuted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModifierKey.entries.forEach { key ->
                    WindowOptionChip(
                        text = key.label,
                        selected = key == modifierKey,
                        modifier = Modifier.weight(1f),
                    ) { onModifierKeySelected(key) }
                }
            }
            Text("下キー動作", color = WMuted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DownAction.entries.forEach { action ->
                    WindowOptionChip(
                        text = action.label,
                        selected = action == downAction,
                        modifier = Modifier.weight(1f),
                    ) { onDownActionSelected(action) }
                }
            }
            WindowSwitchRow(
                title = "左右スナップ＆最大化にジェスチャー補助を使う",
                checked = gestureSnapEnabled,
                onCheckedChange = onGestureSnapEnabledChanged,
            )
            WindowSwitchRow(
                title = "端末再起動時に自動で回転ロックを復帰",
                checked = autoStartOnBoot,
                onCheckedChange = onAutoStartOnBootChanged,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "ショートカット早見表",
                    color = WAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                WindowShortcutLine(modifierKey, "←", "左スナップ")
                WindowShortcutLine(modifierKey, "→", "右スナップ")
                WindowShortcutLine(modifierKey, "↑", "最大化")
                WindowShortcutLine(modifierKey, "↓", downAction.label)
                WindowShortcutLine(modifierKey, "R", "回転ガード ON/OFF")
            }
            Text(
                "最後の動作: ${ServiceStatusBus.lastEventText.value}",
                color = WMuted,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun WindowStatusChip(text: String, color: Color) {
    Row(
        modifier = Modifier
            .background(WCard, RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, color = color, fontSize = 12.sp)
    }
}

@Composable
private fun WindowSectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(WCard, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, color = WAccent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun WindowPermissionRow(title: String, granted: Boolean, action: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = WText, fontSize = 14.sp)
            Text(
                if (granted) "許可済み" else "未許可",
                color = if (granted) WGood else WWarn,
                fontSize = 12.sp,
            )
        }
        action()
    }
}

@Composable
private fun WindowActionButton(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = WAccent,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(WAccent.copy(alpha = 0.15f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun WindowOptionChip(
    text: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .background(
                if (selected) WAccent.copy(alpha = 0.18f) else WSheet,
                RoundedCornerShape(12.dp),
            )
            .border(1.dp, if (selected) WAccent else Color.Transparent, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text,
            color = if (selected) WAccent else WMuted,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun WindowSwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = WText, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun WindowShortcutLine(modifierKey: ModifierKey, keys: String, desc: String) {
    Text(
        "${modifierKey.label} + $keys  $desc",
        color = WText,
        fontSize = 13.sp,
        fontFamily = FontFamily.Monospace,
    )
}

fun isWindowAccessibilityServiceEnabled(context: Context): Boolean {
    val expected = ComponentName(context, WindowSnapAccessibilityService::class.java)
        .flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    return enabled.split(':', ' ').any { it.equals(expected, ignoreCase = true) }
}