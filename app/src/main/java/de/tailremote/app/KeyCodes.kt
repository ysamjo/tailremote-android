package de.tailremote.app

import android.view.KeyEvent

/** Android KeyCode -> Web KeyboardEvent.code (Wire-Format des Hosts). */
object KeyCodes {

    private val letters = mutableMapOf<Int, String>()
    private val digits = mutableMapOf<Int, String>()
    private val fn = mutableMapOf<Int, String>()

    init {
        for (i in 0..25) {
            letters[KeyEvent.KEYCODE_A + i] = "Key${'A' + i}"
        }
        for (i in 0..9) {
            digits[KeyEvent.KEYCODE_0 + i] = "Digit$i"
            digits[KeyEvent.KEYCODE_NUMPAD_0 + i] = "Numpad$i"
        }
        for (i in 0..11) {
            fn[KeyEvent.KEYCODE_F1 + i] = "F${i + 1}"
        }
    }

    private val specials = mapOf(
        KeyEvent.KEYCODE_SPACE to "Space",
        KeyEvent.KEYCODE_ENTER to "Enter",
        KeyEvent.KEYCODE_NUMPAD_ENTER to "NumpadEnter",
        KeyEvent.KEYCODE_DEL to "Backspace",
        KeyEvent.KEYCODE_FORWARD_DEL to "Delete",
        KeyEvent.KEYCODE_TAB to "Tab",
        KeyEvent.KEYCODE_ESCAPE to "Escape",
        KeyEvent.KEYCODE_MOVE_HOME to "Home",
        KeyEvent.KEYCODE_MOVE_END to "End",
        KeyEvent.KEYCODE_PAGE_UP to "PageUp",
        KeyEvent.KEYCODE_PAGE_DOWN to "PageDown",
        KeyEvent.KEYCODE_DPAD_UP to "ArrowUp",
        KeyEvent.KEYCODE_DPAD_DOWN to "ArrowDown",
        KeyEvent.KEYCODE_DPAD_LEFT to "ArrowLeft",
        KeyEvent.KEYCODE_DPAD_RIGHT to "ArrowRight",
        KeyEvent.KEYCODE_SHIFT_LEFT to "ShiftLeft",
        KeyEvent.KEYCODE_SHIFT_RIGHT to "ShiftRight",
        KeyEvent.KEYCODE_CTRL_LEFT to "ControlLeft",
        KeyEvent.KEYCODE_CTRL_RIGHT to "ControlRight",
        KeyEvent.KEYCODE_ALT_LEFT to "AltLeft",
        KeyEvent.KEYCODE_ALT_RIGHT to "AltRight",
        KeyEvent.KEYCODE_META_LEFT to "MetaLeft",
        KeyEvent.KEYCODE_META_RIGHT to "MetaRight",
        KeyEvent.KEYCODE_CAPS_LOCK to "CapsLock",
        KeyEvent.KEYCODE_PERIOD to "Period",
        KeyEvent.KEYCODE_NUMPAD_DOT to "NumpadDecimal",
        KeyEvent.KEYCODE_COMMA to "Comma",
        KeyEvent.KEYCODE_SLASH to "Slash",
        KeyEvent.KEYCODE_BACKSLASH to "Backslash",
        KeyEvent.KEYCODE_SEMICOLON to "Semicolon",
        KeyEvent.KEYCODE_APOSTROPHE to "Quote",
        KeyEvent.KEYCODE_MINUS to "Minus",
        KeyEvent.KEYCODE_PLUS to "Equal",
        KeyEvent.KEYCODE_EQUALS to "Equal",
        KeyEvent.KEYCODE_GRAVE to "Backquote",
        KeyEvent.KEYCODE_LEFT_BRACKET to "BracketLeft",
        KeyEvent.KEYCODE_RIGHT_BRACKET to "BracketRight",
        KeyEvent.KEYCODE_SYSRQ to "PrintScreen",
        KeyEvent.KEYCODE_SCROLL_LOCK to "ScrollLock",
        KeyEvent.KEYCODE_INSERT to "Insert",
    )

    /** Liefert den Web-Code oder null, wenn unbekannt (dann TEXT-Fallback nutzen). */
    fun webCode(keyCode: Int): String? =
        letters[keyCode] ?: digits[keyCode] ?: fn[keyCode] ?: specials[keyCode]

    /** Modifier-Bits eines KeyEvents (Shift=1, Ctrl=2, Alt=4, Meta/Cmd=8, Caps=16). */
    fun modifiers(event: KeyEvent): Int {
        var flags = 0
        if (event.isShiftPressed) flags = flags or InputProtocol.MOD_SHIFT
        if (event.isCtrlPressed) flags = flags or InputProtocol.MOD_CTRL
        if (event.isAltPressed) flags = flags or InputProtocol.MOD_ALT
        if (event.isMetaPressed) flags = flags or InputProtocol.MOD_META
        if (event.isCapsLockOn) flags = flags or InputProtocol.MOD_CAPS
        return flags
    }
}
