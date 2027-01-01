package dev.ethereal.lapdock

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun TitleBarButtonSettingsSection(
    buttons: List<TitleBarButton>,
    accent: Color,
    onButtonsChange: (List<TitleBarButton>) -> Unit,
) {
    val activePreset = TitleBarButtonConfig.detectPreset(buttons)
    val hiddenButtons = TitleBarButton.entries.filter { it !in buttons }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("ボタン配置プリセット", color = Color(0xFF8A97A3), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TitleBarButtonPreset.entries.forEach { preset ->
                val selected = activePreset == preset
                Button(
                    onClick = { onButtonsChange(preset.buttons) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selected) accent else Color(0xFF2A343E),
                        contentColor = if (selected) Color.White else Color(0xFF8A97A3),
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(preset.label, fontSize = 13.sp)
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF131A21), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("プレビュー: アプリ名", color = Color(0xFF9BA8B5), fontSize = 13.sp)
            if (buttons.isEmpty()) {
                Text("（ボタンなし）", color = Color(0xFF8A97A3), fontSize = 13.sp)
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    buttons.forEach { btn ->
                        TitleBarButtonGlyph(btn, Color.White)
                    }
                }
            }
        }

        Text("表示中のボタン（左 → 右の順）", color = Color(0xFF8A97A3), fontSize = 14.sp)
        if (buttons.isEmpty()) {
            Text("下のボタンから追加するか、プリセットを選択してね。", color = Color(0xFF8A97A3), fontSize = 13.sp)
        } else {
            buttons.forEachIndexed { idx, btn ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF222C36), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TitleBarButtonGlyph(btn, Color.White)
                        Text(text = btn.label, color = Color.White, fontSize = 14.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { onButtonsChange(TitleBarButtonConfig.moveLeft(buttons, btn)) },
                            enabled = idx > 0,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("◀", color = if (idx > 0) accent else Color(0xFF55626E))
                        }
                        OutlinedButton(
                            onClick = { onButtonsChange(TitleBarButtonConfig.moveRight(buttons, btn)) },
                            enabled = idx < buttons.lastIndex,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("▶", color = if (idx < buttons.lastIndex) accent else Color(0xFF55626E))
                        }
                        OutlinedButton(
                            onClick = { onButtonsChange(TitleBarButtonConfig.toggle(buttons, btn)) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("非表示", color = Color(0xFFF08080), fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (hiddenButtons.isNotEmpty()) {
            Text("非表示のボタン（タップで追加）", color = Color(0xFF8A97A3), fontSize = 14.sp)
            hiddenButtons.chunked(3).forEach { rowItems ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowItems.forEach { btn ->
                        OutlinedButton(
                            onClick = { onButtonsChange(TitleBarButtonConfig.toggle(buttons, btn)) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("+", color = Color(0xFFCBD5DF), fontSize = 12.sp)
                                TitleBarButtonGlyph(btn, Color(0xFFCBD5DF))
                                Text(btn.label, color = Color(0xFFCBD5DF), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TitleBarButtonGlyph(
    button: TitleBarButton,
    color: Color,
) {
    if (!button.isSnapIcon()) {
        Text(button.symbol, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        return
    }
    Canvas(modifier = Modifier.size(14.dp)) {
        val stroke = 1.4.dp.toPx()
        val inset = stroke * 0.75f
        val radius = 1.5.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = stroke),
        )
        val innerW = (size.width - inset * 2f).coerceAtLeast(1f)
        val innerH = (size.height - inset * 2f).coerceAtLeast(1f)
        val halfW = innerW / 2f
        val halfH = innerH / 2f
        val (topLeft, fillSize) = when (button) {
            TitleBarButton.SNAP_LEFT -> Offset(inset, inset) to Size(halfW, innerH)
            TitleBarButton.SNAP_RIGHT -> Offset(inset + halfW, inset) to Size(halfW, innerH)
            TitleBarButton.SNAP_TOP_LEFT -> Offset(inset, inset) to Size(halfW, halfH)
            TitleBarButton.SNAP_BOTTOM_LEFT -> Offset(inset, inset + halfH) to Size(halfW, halfH)
            TitleBarButton.SNAP_TOP_RIGHT -> Offset(inset + halfW, inset) to Size(halfW, halfH)
            TitleBarButton.SNAP_BOTTOM_RIGHT -> Offset(inset + halfW, inset + halfH) to Size(halfW, halfH)
            else -> return@Canvas
        }
        drawRect(color = color, topLeft = topLeft, size = fillSize)
    }
}