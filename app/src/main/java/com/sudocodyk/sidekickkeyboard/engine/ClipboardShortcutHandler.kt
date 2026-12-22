package com.sudocodyk.sidekickkeyboard.engine

/**
 * Physical-keyboard clipboard shortcuts (Ctrl+C / X / A / V / Z) for the Titan 2 Elite QWERTY.
 * Pure Kotlin so the routing + paste fallback can be unit tested without Android.
 */
enum class ClipboardShortcut { COPY, CUT, PASTE, SELECT_ALL, UNDO }

/** Everything the shortcut handler needs from the IME (implemented on top of InputConnection). */
interface ClipboardEditTarget {
    /** Commit the in-progress composing word as typed and clear double-space / autocorrect-undo state. */
    fun finishComposingAndResetState()

    /** Maps to InputConnection.performContextMenuAction(...). */
    fun performEditAction(shortcut: ClipboardShortcut): Boolean

    /** Latest non-empty text on the system clipboard, or null. */
    fun readClipboardText(): CharSequence?

    fun commitText(text: CharSequence)
}

object ClipboardShortcutHandler {
    // android.view.KeyEvent key codes (kept as literals so this file stays Android-free).
    const val KEYCODE_A = 29
    const val KEYCODE_C = 31
    const val KEYCODE_V = 50
    const val KEYCODE_X = 52
    const val KEYCODE_Z = 54

    /** Returns the shortcut for this key event, or null when it should be passed through untouched. */
    fun match(keyCode: Int, ctrlPressed: Boolean, altPressed: Boolean, metaPressed: Boolean = false): ClipboardShortcut? {
        if (!ctrlPressed || altPressed || metaPressed) return null
        return when (keyCode) {
            KEYCODE_C -> ClipboardShortcut.COPY
            KEYCODE_X -> ClipboardShortcut.CUT
            KEYCODE_A -> ClipboardShortcut.SELECT_ALL
            KEYCODE_V -> ClipboardShortcut.PASTE
            KEYCODE_Z -> ClipboardShortcut.UNDO
            else -> null
        }
    }

    /**
     * Runs the shortcut. Always finishes composing first. For paste, falls back to committing the
     * clipboard text directly when the editor reports that performContextMenuAction(paste) failed.
     * Returns true when the key was handled by the keyboard.
     */
    fun handle(shortcut: ClipboardShortcut, target: ClipboardEditTarget): Boolean {
        target.finishComposingAndResetState()
        val handledByEditor = target.performEditAction(shortcut)
        if (shortcut == ClipboardShortcut.PASTE && !handledByEditor) {
            val clip = target.readClipboardText()
            if (!clip.isNullOrEmpty()) {
                target.commitText(clip)
            }
        }
        // Reset again: copy/cut/paste/select-all move the cursor or selection.
        target.finishComposingAndResetState()
        return true
    }

    /** Paste used by the on-bar Paste pill / clipboard drawer (same fallback as Ctrl+V). */
    fun paste(target: ClipboardEditTarget, explicitText: CharSequence? = null): Boolean {
        target.finishComposingAndResetState()
        if (explicitText != null) {
            if (explicitText.isNotEmpty()) target.commitText(explicitText)
        } else {
            val handledByEditor = target.performEditAction(ClipboardShortcut.PASTE)
            if (!handledByEditor) {
                val clip = target.readClipboardText()
                if (!clip.isNullOrEmpty()) target.commitText(clip)
            }
        }
        target.finishComposingAndResetState()
        return true
    }
}
