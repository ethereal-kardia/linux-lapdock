package dev.ethereal.lapdock.window

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateOf

object ServiceStatusBus {

    val lastEventText = mutableStateOf("待機中")
    val activeMode = mutableStateOf(RotationMode.OFF)
    val accessibilityConnected = mutableStateOf(false)

    private val mainHandler = Handler(Looper.getMainLooper())

    fun postEvent(text: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            lastEventText.value = text
        } else {
            mainHandler.post { lastEventText.value = text }
        }
    }
}