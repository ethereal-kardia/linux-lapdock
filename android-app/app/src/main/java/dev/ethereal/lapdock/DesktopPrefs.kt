package dev.ethereal.lapdock

import android.content.Context
import android.content.Intent

object DesktopPrefs {
    private const val PREF_NAME = "ethereal_desktop_prefs"
    private const val KEY_TASKBAR_POS = "taskbar_position"
    private const val KEY_TASKBAR_SIZE_DP = "taskbar_size_dp"
    private const val KEY_TASKBAR_AUTO_HIDE = "taskbar_auto_hide"
    private const val KEY_TITLE_BAR_ENABLED = "title_bar_enabled"
    private const val KEY_TITLE_BAR_HEIGHT_DP = "title_bar_height_dp"
    private const val KEY_PINNED_PACKAGES = "pinned_packages"

    const val ACTION_PREFS_CHANGED = "dev.ethereal.lapdock.ACTION_DESKTOP_PREFS_CHANGED"

    private val defaultPinned = listOf(
        "com.microsoft.emmx",
        "com.android.settings",
        "jp.kirin.ethereal",
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun taskbarPosition(context: Context): TaskbarPosition {
        val raw = prefs(context).getString(KEY_TASKBAR_POS, TaskbarPosition.BOTTOM.name)
        return runCatching { TaskbarPosition.valueOf(raw ?: TaskbarPosition.BOTTOM.name) }
            .getOrDefault(TaskbarPosition.BOTTOM)
    }

    fun setTaskbarPosition(context: Context, pos: TaskbarPosition) {
        prefs(context).edit().putString(KEY_TASKBAR_POS, pos.name).apply()
        notifyChanged(context)
    }

    fun taskbarSizeDp(context: Context): Int =
        prefs(context).getInt(KEY_TASKBAR_SIZE_DP, 52).coerceIn(40, 72)

    fun setTaskbarSizeDp(context: Context, dp: Int) {
        prefs(context).edit().putInt(KEY_TASKBAR_SIZE_DP, dp.coerceIn(40, 72)).apply()
        notifyChanged(context)
    }

    fun taskbarAutoHide(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TASKBAR_AUTO_HIDE, false)

    fun setTaskbarAutoHide(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TASKBAR_AUTO_HIDE, enabled).apply()
        notifyChanged(context)
    }

    fun titleBarEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TITLE_BAR_ENABLED, true)

    fun setTitleBarEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TITLE_BAR_ENABLED, enabled).apply()
        notifyChanged(context)
    }

    fun titleBarHeightDp(context: Context): Int =
        prefs(context).getInt(KEY_TITLE_BAR_HEIGHT_DP, 32).coerceIn(24, 48)

    fun setTitleBarHeightDp(context: Context, dp: Int) {
        prefs(context).edit().putInt(KEY_TITLE_BAR_HEIGHT_DP, dp.coerceIn(24, 48)).apply()
        notifyChanged(context)
    }

    fun pinnedPackages(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_PINNED_PACKAGES, null) ?: return defaultPinned
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun togglePin(context: Context, packageName: String) {
        val cur = pinnedPackages(context).toMutableList()
        if (cur.contains(packageName)) {
            cur.remove(packageName)
        } else {
            cur.add(packageName)
        }
        prefs(context).edit().putString(KEY_PINNED_PACKAGES, cur.joinToString(",")).apply()
        notifyChanged(context)
    }

    fun notifyChanged(context: Context) {
        context.sendBroadcast(Intent(ACTION_PREFS_CHANGED).setPackage(context.packageName))
    }
}