package dev.ethereal.lapdock

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val UAccent = Color(0xFF3FB8C9)
private val UCard = Color(0xFF1B232B)
private val UText = Color(0xFFF0F4F8)
private val USub = Color(0xFF94A3B8)

private sealed interface UpdateState {
    data object Checking : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class UpToDate(val version: String) : UpdateState
    data object Failed : UpdateState
    data object Downloading : UpdateState
    data object DownloadFailed : UpdateState
}

@Composable
fun UpdateCard(currentVersion: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Checking) }

    suspend fun runCheck() {
        state = UpdateState.Checking
        val result = withContext(Dispatchers.IO) { UpdateChecker.checkDetailed(currentVersion) }
        state = when (result.status) {
            UpdateStatus.AVAILABLE -> UpdateState.Available(result.info!!)
            UpdateStatus.UP_TO_DATE -> UpdateState.UpToDate(result.info?.version ?: currentVersion)
            UpdateStatus.FAILED -> UpdateState.Failed
        }
    }

    suspend fun runUpdate(info: UpdateInfo) {
        state = UpdateState.Downloading
        val apk = withContext(Dispatchers.IO) { UpdateChecker.download(context, info.url) }
        if (apk == null) {
            state = UpdateState.DownloadFailed
            return
        }
        runCatching { context.startActivity(UpdateChecker.installIntent(context, apk)) }
        state = UpdateState.Available(info)
    }

    LaunchedEffect(Unit) { runCheck() }

    val busy = state is UpdateState.Checking || state is UpdateState.Downloading

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(UCard, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("アップデート", color = UAccent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("v$currentVersion", color = USub, fontSize = 12.sp)
        }
        Text(
            text = when (val s = state) {
                is UpdateState.Checking -> "確認中..."
                is UpdateState.Available -> "新しいバージョン v${s.info.version} があります"
                is UpdateState.UpToDate -> "最新版です (v${s.version})"
                UpdateState.Failed -> "更新確認に失敗しました"
                UpdateState.Downloading -> "ダウンロード中..."
                UpdateState.DownloadFailed -> "ダウンロードに失敗しました"
            },
            color = UText,
            fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            UpdateActionButton(
                text = "更新を確認",
                enabled = !busy,
                onClick = { scope.launch { runCheck() } },
            )
            if (state is UpdateState.Available && !busy) {
                val info = (state as UpdateState.Available).info
                UpdateActionButton(
                    text = "v${info.version} に更新する",
                    enabled = true,
                    onClick = { scope.launch { runUpdate(info) } },
                )
            }
        }
    }
}

@Composable
private fun UpdateActionButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (enabled) UAccent else USub,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(UAccent.copy(alpha = if (enabled) 0.15f else 0.06f))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}