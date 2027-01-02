package dev.ethereal.lapdock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

enum class HomeAppMode {
    FOLLOW_PHONE,
    CUSTOM,
}

data class HomeAppOption(
    val packageName: String,
    val label: String,
)

object DesktopPrefs {
    private const val PREF_NAME = "ethereal_desktop_prefs"
    private const val KEY_TASKBAR_POS = "taskbar_position"
    private const val KEY_TASKBAR_SIZE_DP = "taskbar_size_dp"
    private const val KEY_TASKBAR_HORIZONTAL_SIZE_DP = "taskbar_horizontal_size_dp"
    private const val KEY_TASKBAR_VERTICAL_SIZE_DP = "taskbar_vertical_size_dp"
    private const val KEY_TASKBAR_AUTO_HIDE = "taskbar_auto_hide"
    private const val KEY_TASKBAR_TOOLBAR_ENABLED = "taskbar_toolbar_enabled"
    private const val KEY_TASKBAR_SHOW_TOOLBAR_LABELS = "taskbar_show_toolbar_labels"
    private const val KEY_TASKBAR_SHOW_TASK_LABELS = "taskbar_show_task_labels"
    private const val KEY_TASKBAR_TOOLBAR_LENGTH_DP = "taskbar_toolbar_length_dp"
    private const val KEY_TASKBAR_LOCKED = "taskbar_locked"
    private const val KEY_ALLOW_OVERLAY_ON_SETTINGS = "allow_overlay_on_settings"
    private const val KEY_TOUCHPAD_NATURAL_SCROLL = "touchpad_natural_scroll"
    private const val KEY_TITLE_BAR_ENABLED = "title_bar_enabled"
    private const val KEY_TITLE_BAR_HEIGHT_DP = "title_bar_height_dp"
    private const val KEY_TITLE_BAR_BUTTONS = "title_bar_buttons"
    private const val KEY_PINNED_PACKAGES = "pinned_packages"
    private const val KEY_HOME_APP_MODE = "home_app_mode"
    private const val KEY_CUSTOM_HOME_PACKAGE = "custom_home_package"
    private const val KEY_TASKBAR_LINKS = "taskbar_links"
    private const val KEY_LINK_OPENER_PACKAGE = "taskbar_link_opener_package"
    private const val KEY_TASKBAR_TOOLBARS = "taskbar_toolbars"
    private const val KEY_MAIN_DISPLAY_OVERLAY = "main_display_overlay"
    private const val KEY_MAIN_TASKBAR_POS = "main_taskbar_position"
    private const val KEY_MAIN_TASKBAR_HORIZONTAL_SIZE_DP = "main_taskbar_horizontal_size_dp"
    private const val KEY_MAIN_TASKBAR_VERTICAL_SIZE_DP = "main_taskbar_vertical_size_dp"
    private const val KEY_MAIN_TASKBAR_AUTO_HIDE = "main_taskbar_auto_hide"

    const val ACTION_PREFS_CHANGED = "dev.ethereal.lapdock.ACTION_DESKTOP_PREFS_CHANGED"

    private val defaultPinned = listOf(
        "com.microsoft.emmx",
        "com.android.settings",
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun taskbarPosition(context: Context, mainDisplay: Boolean = false): TaskbarPosition {
        val key = if (mainDisplay) KEY_MAIN_TASKBAR_POS else KEY_TASKBAR_POS
        val raw = prefs(context).getString(key, TaskbarPosition.BOTTOM.name)
        return runCatching { TaskbarPosition.valueOf(raw ?: TaskbarPosition.BOTTOM.name) }
            .getOrDefault(TaskbarPosition.BOTTOM)
    }

    fun setTaskbarPosition(context: Context, pos: TaskbarPosition, mainDisplay: Boolean = false) {
        val key = if (mainDisplay) KEY_MAIN_TASKBAR_POS else KEY_TASKBAR_POS
        prefs(context).edit().putString(key, pos.name).apply()
        notifyChanged(context)
    }

    fun taskbarHorizontalSizeDp(context: Context, mainDisplay: Boolean = false): Int {
        if (mainDisplay) {
            return TaskbarLayoutModel.clampHorizontalSizeDp(
                prefs(context).getInt(KEY_MAIN_TASKBAR_HORIZONTAL_SIZE_DP, 52)
            )
        }
        val sp = prefs(context)
        val fallback = if (sp.contains(KEY_TASKBAR_SIZE_DP)) sp.getInt(KEY_TASKBAR_SIZE_DP, 52) else 52
        return TaskbarLayoutModel.clampHorizontalSizeDp(sp.getInt(KEY_TASKBAR_HORIZONTAL_SIZE_DP, fallback))
    }

    fun setTaskbarHorizontalSizeDp(context: Context, dp: Int, mainDisplay: Boolean = false) {
        val key = if (mainDisplay) KEY_MAIN_TASKBAR_HORIZONTAL_SIZE_DP else KEY_TASKBAR_HORIZONTAL_SIZE_DP
        prefs(context).edit()
            .putInt(key, TaskbarLayoutModel.clampHorizontalSizeDp(dp))
            .apply()
        notifyChanged(context)
    }

    fun taskbarVerticalSizeDp(context: Context, mainDisplay: Boolean = false): Int {
        val key = if (mainDisplay) KEY_MAIN_TASKBAR_VERTICAL_SIZE_DP else KEY_TASKBAR_VERTICAL_SIZE_DP
        return TaskbarLayoutModel.clampVerticalSizeDp(prefs(context).getInt(key, 64))
    }

    fun setTaskbarVerticalSizeDp(context: Context, dp: Int, mainDisplay: Boolean = false) {
        val key = if (mainDisplay) KEY_MAIN_TASKBAR_VERTICAL_SIZE_DP else KEY_TASKBAR_VERTICAL_SIZE_DP
        prefs(context).edit()
            .putInt(key, TaskbarLayoutModel.clampVerticalSizeDp(dp))
            .apply()
        notifyChanged(context)
    }

    fun taskbarToolbarEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TASKBAR_TOOLBAR_ENABLED, true)

    fun setTaskbarToolbarEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TASKBAR_TOOLBAR_ENABLED, enabled).apply()
        notifyChanged(context)
    }

    fun taskbarShowToolbarLabels(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TASKBAR_SHOW_TOOLBAR_LABELS, true)

    fun setTaskbarShowToolbarLabels(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TASKBAR_SHOW_TOOLBAR_LABELS, enabled).apply()
        notifyChanged(context)
    }

    fun taskbarShowTaskLabels(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TASKBAR_SHOW_TASK_LABELS, true)

    fun setTaskbarShowTaskLabels(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TASKBAR_SHOW_TASK_LABELS, enabled).apply()
        notifyChanged(context)
    }

    fun taskbarToolbarLengthDp(context: Context): Int =
        TaskbarLayoutModel.clampToolbarLengthDp(prefs(context).getInt(KEY_TASKBAR_TOOLBAR_LENGTH_DP, 0))

    fun setTaskbarToolbarLengthDp(context: Context, dp: Int) {
        prefs(context).edit()
            .putInt(KEY_TASKBAR_TOOLBAR_LENGTH_DP, TaskbarLayoutModel.clampToolbarLengthDp(dp))
            .apply()
        notifyChanged(context)
    }

    fun taskbarLocked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TASKBAR_LOCKED, false)

    fun setTaskbarLocked(context: Context, locked: Boolean) {
        prefs(context).edit().putBoolean(KEY_TASKBAR_LOCKED, locked).apply()
        notifyChanged(context)
    }

    fun taskbarSizeDp(
        context: Context,
        pos: TaskbarPosition = taskbarPosition(context),
        mainDisplay: Boolean = false,
    ): Int =
        if (pos == TaskbarPosition.LEFT) taskbarVerticalSizeDp(context, mainDisplay)
        else taskbarHorizontalSizeDp(context, mainDisplay)

    fun setTaskbarSizeDp(context: Context, dp: Int, mainDisplay: Boolean = false) {
        if (taskbarPosition(context, mainDisplay) == TaskbarPosition.LEFT) {
            setTaskbarVerticalSizeDp(context, dp, mainDisplay)
        } else {
            setTaskbarHorizontalSizeDp(context, dp, mainDisplay)
        }
    }

    fun taskbarAutoHide(context: Context, mainDisplay: Boolean = false): Boolean {
        val key = if (mainDisplay) KEY_MAIN_TASKBAR_AUTO_HIDE else KEY_TASKBAR_AUTO_HIDE
        return prefs(context).getBoolean(key, false)
    }

    fun setTaskbarAutoHide(context: Context, enabled: Boolean, mainDisplay: Boolean = false) {
        val key = if (mainDisplay) KEY_MAIN_TASKBAR_AUTO_HIDE else KEY_TASKBAR_AUTO_HIDE
        prefs(context).edit().putBoolean(key, enabled).apply()
        notifyChanged(context)
    }

    fun mainDisplayOverlay(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MAIN_DISPLAY_OVERLAY, false)

    fun setMainDisplayOverlay(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MAIN_DISPLAY_OVERLAY, enabled).apply()
        notifyChanged(context)
    }

    fun allowOverlayOnSettings(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ALLOW_OVERLAY_ON_SETTINGS, true)

    fun setAllowOverlayOnSettings(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ALLOW_OVERLAY_ON_SETTINGS, enabled).apply()
        notifyChanged(context)
    }

    fun touchpadNaturalScroll(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TOUCHPAD_NATURAL_SCROLL, false)

    fun setTouchpadNaturalScroll(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TOUCHPAD_NATURAL_SCROLL, enabled).apply()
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

    fun titleBarButtons(context: Context): List<TitleBarButton> =
        TitleBarButtonConfig.parse(prefs(context).getString(KEY_TITLE_BAR_BUTTONS, null))

    fun setTitleBarButtons(context: Context, buttons: List<TitleBarButton>) {
        prefs(context).edit().putString(KEY_TITLE_BAR_BUTTONS, TitleBarButtonConfig.serialize(buttons)).apply()
        notifyChanged(context)
    }

    fun homeAppMode(context: Context): HomeAppMode {
        val raw = prefs(context).getString(KEY_HOME_APP_MODE, HomeAppMode.FOLLOW_PHONE.name)
        return runCatching { HomeAppMode.valueOf(raw ?: HomeAppMode.FOLLOW_PHONE.name) }
            .getOrDefault(HomeAppMode.FOLLOW_PHONE)
    }

    fun setHomeAppMode(context: Context, mode: HomeAppMode) {
        prefs(context).edit().putString(KEY_HOME_APP_MODE, mode.name).apply()
        notifyChanged(context)
    }

    fun customHomePackage(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_HOME_PACKAGE, "")?.trim().orEmpty()

    fun setCustomHomePackage(context: Context, packageName: String) {
        prefs(context).edit().putString(KEY_CUSTOM_HOME_PACKAGE, packageName.trim()).apply()
        notifyChanged(context)
    }

    fun resolvePhoneDefaultHomePackage(context: Context): String? {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.resolveActivity(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        val pkg = resolved?.activityInfo?.packageName
        return if (pkg.isNullOrEmpty() || pkg == "android") null else pkg
    }

    fun resolveActiveHomePackage(context: Context): String? {
        if (homeAppMode(context) == HomeAppMode.CUSTOM) {
            val custom = customHomePackage(context)
            if (custom.isNotEmpty()) return custom
        }
        return resolvePhoneDefaultHomePackage(context)
            ?: listInstalledHomeApps(context).firstOrNull()?.packageName
    }

    fun listInstalledHomeApps(context: Context): List<HomeAppOption> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pm = context.packageManager
        val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(homeIntent, 0)
        }
        return list
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == "android" || pkg == context.packageName) return@mapNotNull null
                HomeAppOption(pkg, info.loadLabel(pm).toString())
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    fun pinnedPackages(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_PINNED_PACKAGES, null) ?: return defaultPinned
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun setPinnedPackages(context: Context, packages: List<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs(context).edit().putString(KEY_PINNED_PACKAGES, cleaned.joinToString(",")).apply()
        notifyChanged(context)
    }

    fun movePinnedPackage(context: Context, packageName: String, delta: Int) {
        val updated = TaskbarLayoutModel.moveItemBy(pinnedPackages(context), packageName, delta)
        setPinnedPackages(context, updated)
    }

    fun togglePin(context: Context, packageName: String) {
        val cur = pinnedPackages(context).toMutableList()
        if (cur.contains(packageName)) {
            cur.remove(packageName)
        } else {
            cur.add(packageName)
        }
        setPinnedPackages(context, cur)
    }

    fun taskbarLinks(context: Context): List<TaskbarLink> =
        TaskbarLinkCodec.parse(prefs(context).getString(KEY_TASKBAR_LINKS, null))

    fun setTaskbarLinks(context: Context, links: List<TaskbarLink>) {
        prefs(context).edit().putString(KEY_TASKBAR_LINKS, TaskbarLinkCodec.serialize(links)).apply()
        notifyChanged(context)
    }

    fun addTaskbarLink(context: Context, link: TaskbarLink) {
        setTaskbarLinks(context, TaskbarLinkCodec.addLink(taskbarLinks(context), link))
    }

    fun removeTaskbarLink(context: Context, uri: String) {
        setTaskbarLinks(context, TaskbarLinkCodec.removeLink(taskbarLinks(context), uri))
    }

    fun linkOpenerPackage(context: Context): String =
        prefs(context).getString(KEY_LINK_OPENER_PACKAGE, "")?.trim().orEmpty()

    fun setLinkOpenerPackage(context: Context, packageName: String) {
        prefs(context).edit().putString(KEY_LINK_OPENER_PACKAGE, packageName.trim()).apply()
        notifyChanged(context)
    }

    fun listInstalledLinkOpeners(context: Context): List<HomeAppOption> {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3A"),
                TaskbarLinkResolver.directoryMime(),
            )
        }
        val pm = context.packageManager
        val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return list.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            HomeAppOption(pkg, info.loadLabel(pm).toString())
        }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }

    fun taskbarToolbars(context: Context): List<TaskbarToolbar> {
        val sp = prefs(context)
        if (!sp.contains(KEY_TASKBAR_TOOLBARS)) {
            val legacy = taskbarLinks(context)
            return if (legacy.isEmpty()) {
                emptyList()
            } else {
                listOf(TaskbarToolbar(TaskbarToolbar.Kind.LINKS, "リンク", links = legacy))
            }
        }
        return TaskbarToolbarCodec.parse(sp.getString(KEY_TASKBAR_TOOLBARS, null))
    }

    fun setTaskbarToolbars(context: Context, toolbars: List<TaskbarToolbar>) {
        prefs(context).edit()
            .putString(KEY_TASKBAR_TOOLBARS, TaskbarToolbarCodec.serialize(toolbars))
            .apply()
        notifyChanged(context)
    }

    fun addToolbar(context: Context, toolbar: TaskbarToolbar) {
        setTaskbarToolbars(context, taskbarToolbars(context) + toolbar)
    }

    fun removeToolbarAt(context: Context, index: Int) {
        val list = taskbarToolbars(context)
        if (index !in list.indices) return
        setTaskbarToolbars(context, list.filterIndexed { i, _ -> i != index })
    }

    fun moveToolbar(context: Context, index: Int, delta: Int) {
        val list = taskbarToolbars(context).toMutableList()
        if (index !in list.indices) return
        val to = (index + delta).coerceIn(0, list.lastIndex)
        if (to == index) return
        val moved = list.removeAt(index)
        list.add(to, moved)
        setTaskbarToolbars(context, list)
    }

    fun addLinkToToolbar(context: Context, index: Int, link: TaskbarLink) {
        val list = taskbarToolbars(context)
        val tb = list.getOrNull(index) ?: return
        if (tb.kind != TaskbarToolbar.Kind.LINKS) return
        val updated = list.toMutableList()
        updated[index] = tb.copy(links = TaskbarLinkCodec.addLink(tb.links, link))
        setTaskbarToolbars(context, updated)
    }

    fun removeLinkFromToolbar(context: Context, index: Int, uri: String) {
        val list = taskbarToolbars(context)
        val tb = list.getOrNull(index) ?: return
        val updated = list.toMutableList()
        updated[index] = tb.copy(links = TaskbarLinkCodec.removeLink(tb.links, uri))
        setTaskbarToolbars(context, updated)
    }

    fun notifyChanged(context: Context) {
        context.sendBroadcast(Intent(ACTION_PREFS_CHANGED).setPackage(context.packageName))
    }
}