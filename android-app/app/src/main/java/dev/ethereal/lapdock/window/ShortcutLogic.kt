package dev.ethereal.lapdock.window

data class KeyInput(
    val keyCode: Int,
    val actionDown: Boolean,
    val repeatCount: Int,
    val metaPressed: Boolean,
    val altPressed: Boolean,
    val ctrlPressed: Boolean,
)

enum class ShortcutAction {
    SNAP_LEFT,
    SNAP_RIGHT,
    MAXIMIZE,
    DOWN_ACTION,
    TOGGLE_LANDSCAPE,
}

object ShortcutLogic {

    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_R = 46

    fun resolveShortcut(input: KeyInput, modifierKey: ModifierKey): ShortcutAction? {
        if (!input.actionDown || input.repeatCount > 0) return null

        val modifierMatches = when (modifierKey) {
            ModifierKey.META -> input.metaPressed && !input.altPressed && !input.ctrlPressed
            ModifierKey.ALT -> input.altPressed && !input.metaPressed && !input.ctrlPressed
            ModifierKey.CTRL_ALT -> input.ctrlPressed && input.altPressed && !input.metaPressed
        }
        if (!modifierMatches) return null

        return when (input.keyCode) {
            KEYCODE_DPAD_LEFT -> ShortcutAction.SNAP_LEFT
            KEYCODE_DPAD_RIGHT -> ShortcutAction.SNAP_RIGHT
            KEYCODE_DPAD_UP -> ShortcutAction.MAXIMIZE
            KEYCODE_DPAD_DOWN -> ShortcutAction.DOWN_ACTION
            KEYCODE_R -> ShortcutAction.TOGGLE_LANDSCAPE
            else -> null
        }
    }
}