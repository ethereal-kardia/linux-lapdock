package dev.ethereal.lapdock.window

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.core.content.edit

enum class RotationMode(val key: String, val label: String, val screenOrientation: Int?) {
    // OSの画面向き・自動回転設定に従いつつ、下位アプリの勝手な縦戻しだけを無効化する
    FOLLOW_USER("follow_user", "画面向き維持 (推奨)", ActivityInfo.SCREEN_ORIENTATION_USER),
    SENSOR_LANDSCAPE("sensor_landscape", "横固定 (両向き)", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
    LANDSCAPE("landscape", "横固定 (左向き)", ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
    PORTRAIT("portrait", "縦固定", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    OFF("off", "OFF (システム任せ)", null),
    ;

    companion object {
        fun fromKey(key: String?): RotationMode = entries.firstOrNull { it.key == key } ?: OFF

        // トグル時の次モードを純粋関数として決定する（OFF ⇔ 直近ONモード、既定は FOLLOW_USER）
        fun nextToggleMode(current: RotationMode, lastActiveMode: RotationMode): RotationMode {
            if (current != OFF) return OFF
            return if (lastActiveMode == OFF) FOLLOW_USER else lastActiveMode
        }
    }
}

enum class ModifierKey(val key: String, val label: String) {
    META("meta", "Win / Meta"),
    ALT("alt", "Alt"),
    CTRL_ALT("ctrl_alt", "Ctrl + Alt"),
    ;

    companion object {
        fun fromKey(key: String?): ModifierKey = entries.firstOrNull { it.key == key } ?: META
    }
}

enum class DownAction(val key: String, val label: String) {
    HOME("home", "ホームへ戻る"),
    RECENTS("recents", "アプリ履歴"),
    ;

    companion object {
        fun fromKey(key: String?): DownAction = entries.firstOrNull { it.key == key } ?: HOME
    }
}

object WindowPrefs {
    private const val PREF_NAME = "ethereal_window_prefs"

    private const val KEY_ROTATION_MODE = "rotation_mode"
    private const val KEY_LAST_ACTIVE_MODE = "last_active_mode"
    private const val KEY_MODIFIER_KEY = "modifier_key"
    private const val KEY_DOWN_ACTION = "down_action"
    private const val KEY_GESTURE_SNAP_ENABLED = "gesture_snap_enabled"
    private const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun rotationMode(ctx: Context): RotationMode =
        RotationMode.fromKey(prefs(ctx).getString(KEY_ROTATION_MODE, null))

    fun lastActiveMode(ctx: Context): RotationMode {
        val saved = RotationMode.fromKey(prefs(ctx).getString(KEY_LAST_ACTIVE_MODE, null))
        return if (saved == RotationMode.OFF) RotationMode.FOLLOW_USER else saved
    }

    fun setRotationMode(ctx: Context, mode: RotationMode) {
        prefs(ctx).edit {
            putString(KEY_ROTATION_MODE, mode.key)
            if (mode != RotationMode.OFF) {
                putString(KEY_LAST_ACTIVE_MODE, mode.key)
            }
        }
    }

    fun modifierKey(ctx: Context): ModifierKey =
        ModifierKey.fromKey(prefs(ctx).getString(KEY_MODIFIER_KEY, null))

    fun setModifierKey(ctx: Context, key: ModifierKey) {
        prefs(ctx).edit { putString(KEY_MODIFIER_KEY, key.key) }
    }

    fun downAction(ctx: Context): DownAction =
        DownAction.fromKey(prefs(ctx).getString(KEY_DOWN_ACTION, null))

    fun setDownAction(ctx: Context, action: DownAction) {
        prefs(ctx).edit { putString(KEY_DOWN_ACTION, action.key) }
    }

    fun gestureSnapEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_GESTURE_SNAP_ENABLED, true)

    fun setGestureSnapEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit { putBoolean(KEY_GESTURE_SNAP_ENABLED, enabled) }
    }

    fun autoStartOnBoot(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_AUTO_START_ON_BOOT, true)

    fun setAutoStartOnBoot(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit { putBoolean(KEY_AUTO_START_ON_BOOT, enabled) }
    }

    fun toggleLandscape(ctx: Context): RotationMode {
        val next = RotationMode.nextToggleMode(rotationMode(ctx), lastActiveMode(ctx))
        setRotationMode(ctx, next)
        return next
    }
}