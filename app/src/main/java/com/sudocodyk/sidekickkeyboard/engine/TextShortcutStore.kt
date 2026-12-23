package com.sudocodyk.sidekickkeyboard.engine

data class TextShortcut(
    val trigger: String,
    val expansion: String,
)

/**
 * Custom text shortcut store (e.g. "omw" -> "On my way!").
 * Pure Kotlin for easy unit testing; serialized to/from SharedPreferences via [encodeList]/[decodeList].
 */
class TextShortcutStore(
    initialShortcuts: List<TextShortcut> = defaultShortcuts(),
) {
    private val map: LinkedHashMap<String, String> = LinkedHashMap()

    init {
        for (s in initialShortcuts) {
            val trig = normalizeTrigger(s.trigger)
            val exp = s.expansion.trim()
            if (trig.isNotEmpty() && exp.isNotEmpty()) {
                map[trig] = exp
            }
        }
    }

    @Synchronized
    fun lookup(typedWord: String): String? {
        val key = normalizeTrigger(typedWord)
        if (key.isEmpty()) return null
        return map[key]
    }

    @Synchronized
    fun addOrUpdate(trigger: String, expansion: String): List<TextShortcut> {
        val trig = normalizeTrigger(trigger)
        val exp = expansion.trim()
        if (trig.isNotEmpty() && exp.isNotEmpty()) {
            map[trig] = exp
        }
        return listAll()
    }

    @Synchronized
    fun remove(trigger: String): List<TextShortcut> {
        map.remove(normalizeTrigger(trigger))
        return listAll()
    }

    @Synchronized
    fun replaceAll(shortcuts: List<TextShortcut>) {
        map.clear()
        for (s in shortcuts) {
            val trig = normalizeTrigger(s.trigger)
            val exp = s.expansion.trim()
            if (trig.isNotEmpty() && exp.isNotEmpty()) {
                map[trig] = exp
            }
        }
    }

    @Synchronized
    fun listAll(): List<TextShortcut> =
        map.entries.map { TextShortcut(it.key, it.value) }.sortedBy { it.trigger }

    @Synchronized
    fun encode(): String = encodeList(listAll())

    companion object {
        fun defaultShortcuts(): List<TextShortcut> = listOf(
            TextShortcut(trigger = "omw", expansion = "On my way!"),
        )

        fun normalizeTrigger(trigger: String): String =
            trigger.trim().lowercase().replace(Regex("\\s+"), "")

        fun encodeList(shortcuts: List<TextShortcut>): String =
            shortcuts.joinToString("\n") { s ->
                val cleanExp = s.expansion.replace("\t", " ").replace("\n", " ")
                val trig = normalizeTrigger(s.trigger)
                "$trig\t$cleanExp"
            }

        fun decodeList(encoded: String?): List<TextShortcut> {
            if (encoded.isNullOrBlank()) return emptyList()
            val out = ArrayList<TextShortcut>()
            for (line in encoded.split('\n')) {
                val tab = line.indexOf('\t')
                if (tab > 0 && tab < line.length - 1) {
                    val trig = normalizeTrigger(line.substring(0, tab))
                    val exp = line.substring(tab + 1).trim()
                    if (trig.isNotEmpty() && exp.isNotEmpty()) {
                        out.add(TextShortcut(trig, exp))
                    }
                }
            }
            return out
        }
    }
}
