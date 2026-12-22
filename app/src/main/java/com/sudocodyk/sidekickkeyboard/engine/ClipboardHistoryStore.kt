package com.sudocodyk.sidekickkeyboard.engine

/**
 * In-memory clipboard history (never persisted to disk), newest first, deduped, capped at [maxItems].
 * Sensitive clips (passwords / one-time codes flagged with EXTRA_IS_SENSITIVE) are never stored.
 */
class ClipboardHistoryStore(private val maxItems: Int = MAX_ITEMS) {

    private val items = ArrayDeque<String>()

    /** The clip offered by the quick "Paste" pill, or null when dismissed / pasted / unavailable. */
    private var freshClip: String? = null

    val size: Int get() = items.size

    fun items(): List<String> = items.toList()

    /**
     * Records a clip. Returns true when it was stored.
     * Blank or sensitive clips are ignored (a sensitive clip also hides the quick Paste pill).
     */
    fun record(text: CharSequence?, sensitive: Boolean): Boolean {
        if (sensitive) {
            freshClip = null
            return false
        }
        val value = text?.toString() ?: return false
        if (value.isBlank()) return false
        items.remove(value)
        items.addFirst(value)
        while (items.size > maxItems) items.removeLast()
        freshClip = value
        return true
    }

    fun latest(): String? = items.firstOrNull()

    fun freshPasteCandidate(): String? = freshClip

    /** Hides the quick Paste pill (after pasting or tapping ×) without deleting history. */
    fun dismissFresh() {
        freshClip = null
    }

    fun clear() {
        items.clear()
        freshClip = null
    }

    companion object {
        const val MAX_ITEMS = 10

        /** Label for the quick Paste pill, e.g. Paste: "hello worl…". */
        fun pastePreviewLabel(text: String, maxChars: Int = 14): String {
            val flat = text.trim().replace(Regex("\\s+"), " ")
            val shown = if (flat.length > maxChars) flat.take(maxChars).trimEnd() + "…" else flat
            return "Paste: \"$shown\""
        }
    }
}
