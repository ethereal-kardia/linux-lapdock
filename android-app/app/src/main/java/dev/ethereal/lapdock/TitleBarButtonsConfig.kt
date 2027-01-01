package dev.ethereal.lapdock

enum class TitleBarButton(
    val id: String,
    val symbol: String,
    val label: String,
    val defaultWidthDp: Int,
) {
    SNAP_LEFT("SNAP_LEFT", "◧", "左 1/2", 24),
    SNAP_RIGHT("SNAP_RIGHT", "◨", "右 1/2", 24),
    SNAP_TOP_LEFT("SNAP_TOP_LEFT", "◰", "左上 1/4", 24),
    SNAP_BOTTOM_LEFT("SNAP_BOTTOM_LEFT", "◱", "左下 1/4", 24),
    SNAP_TOP_RIGHT("SNAP_TOP_RIGHT", "◳", "右上 1/4", 24),
    SNAP_BOTTOM_RIGHT("SNAP_BOTTOM_RIGHT", "◲", "右下 1/4", 24),
    MINIMIZE("MINIMIZE", "—", "最小化", 28),
    MAXIMIZE("MAXIMIZE", "□", "最大化 / 復元", 28),
    CLOSE("CLOSE", "✕", "閉じる", 28),
}

enum class TitleBarButtonPreset(
    val label: String,
    val buttons: List<TitleBarButton>,
) {
    STANDARD(
        label = "標準 (全ボタン)",
        buttons = listOf(
            TitleBarButton.SNAP_LEFT,
            TitleBarButton.SNAP_RIGHT,
            TitleBarButton.SNAP_TOP_LEFT,
            TitleBarButton.SNAP_BOTTOM_LEFT,
            TitleBarButton.SNAP_TOP_RIGHT,
            TitleBarButton.SNAP_BOTTOM_RIGHT,
            TitleBarButton.MINIMIZE,
            TitleBarButton.MAXIMIZE,
            TitleBarButton.CLOSE,
        ),
    ),
    SIMPLE(
        label = "シンプル (2分割)",
        buttons = listOf(
            TitleBarButton.SNAP_LEFT,
            TitleBarButton.SNAP_RIGHT,
            TitleBarButton.MINIMIZE,
            TitleBarButton.MAXIMIZE,
            TitleBarButton.CLOSE,
        ),
    ),
    MINIMAL(
        label = "最小",
        buttons = listOf(
            TitleBarButton.MINIMIZE,
            TitleBarButton.MAXIMIZE,
            TitleBarButton.CLOSE,
        ),
    ),
}

object TitleBarButtonConfig {
    private val byId: Map<String, TitleBarButton> =
        TitleBarButton.entries.associateBy { it.id }

    fun parse(raw: String?): List<TitleBarButton> {
        if (raw == null) return TitleBarButtonPreset.STANDARD.buttons
        if (raw.isBlank()) return emptyList()
        val seen = LinkedHashSet<TitleBarButton>()
        for (token in raw.split(",")) {
            val btn = byId[token.trim().uppercase()] ?: continue
            seen.add(btn)
        }
        return seen.toList()
    }

    fun serialize(buttons: List<TitleBarButton>): String =
        buttons.distinct().joinToString(",") { it.id }

    fun toggle(current: List<TitleBarButton>, button: TitleBarButton): List<TitleBarButton> {
        val list = current.distinct().toMutableList()
        if (list.contains(button)) {
            list.remove(button)
        } else {
            list.add(button)
        }
        return list
    }

    fun moveLeft(current: List<TitleBarButton>, button: TitleBarButton): List<TitleBarButton> {
        val list = current.distinct().toMutableList()
        val idx = list.indexOf(button)
        if (idx <= 0) return list
        list[idx] = list[idx - 1]
        list[idx - 1] = button
        return list
    }

    fun moveRight(current: List<TitleBarButton>, button: TitleBarButton): List<TitleBarButton> {
        val list = current.distinct().toMutableList()
        val idx = list.indexOf(button)
        if (idx < 0 || idx >= list.lastIndex) return list
        list[idx] = list[idx + 1]
        list[idx + 1] = button
        return list
    }

    fun detectPreset(current: List<TitleBarButton>): TitleBarButtonPreset? =
        TitleBarButtonPreset.entries.firstOrNull { it.buttons == current }
}