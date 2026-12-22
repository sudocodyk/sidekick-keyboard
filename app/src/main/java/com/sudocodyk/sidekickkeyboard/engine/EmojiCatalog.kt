package com.sudocodyk.sidekickkeyboard.engine

/** Emoji drawer categories laid out like the iPhone emoji keyboard, with a dedicated Disney tab. */
data class EmojiCategory(val id: String, val icon: String, val label: String, val emojis: List<String>)

object EmojiCatalog {
    const val RECENT_ID = "recent"
    const val DISNEY_ID = "disney"
    const val MAX_RECENT = 24

    val DISNEY: List<String> = listOf(
        "🏰", "🎆", "🎇", "✨", "🐭", "🎀", "🦆", "🐶", "🎢", "🎡", "🎠", "🚂", "🚝", "🚢", "⛵", "🛥️",
        "🌴", "☀️", "🌅", "🌙", "⭐", "🍿", "🍦", "🍨", "🧁", "🍩", "🥨", "🍭", "🍕", "🍔", "🍹", "👑",
        "🧚", "🪄", "🏴‍☠️", "🧜‍♀️", "🦁", "🐘", "🦒", "🎭", "🎬", "📸", "🎞️", "🎶", "🎵", "💛", "💙", "❤️",
        "🤍", "🎉",
    )

    private val SMILEYS = listOf(
        "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂", "🙂", "🙃", "😉", "😊", "😇", "🥰", "😍", "🤩",
        "😘", "😗", "😚", "😙", "🥲", "😋", "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤭", "🤫", "🤔", "🤐",
        "🤨", "😐", "😑", "😶", "😏", "😒", "🙄", "😬", "😮‍💨", "🤥", "😌", "😔", "😪", "🤤", "😴", "😷",
        "🤒", "🤕", "🤢", "🤮", "🥵", "🥶", "🥴", "😵", "🤯", "🤠", "🥳", "🥸", "😎", "🤓", "🧐", "😕",
        "😟", "🙁", "😮", "😯", "😲", "😳", "🥺", "😦", "😧", "😨", "😰", "😥", "😢", "😭", "😱", "😖",
        "😣", "😞", "😓", "😩", "😫", "🥱", "😤", "😡", "😠", "🤬", "😈", "👿", "💀", "💩", "🤡", "👻",
        "👽", "🤖",
    )

    private val GESTURES_HEARTS = listOf(
        "👍", "👎", "👌", "🤌", "🤏", "✌️", "🤞", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "✋",
        "🤚", "🖐️", "🖖", "👋", "🤝", "🙏", "✍️", "💪", "👏", "🙌", "🫶", "👐", "🤲", "🫰", "🫵", "💅",
        "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "🤎", "💔", "❣️", "💕", "💞", "💓", "💗", "💖",
        "💘", "💝", "💯", "💢", "💥", "💫", "💦", "💨", "🔥", "⭐", "🌟", "✨", "🎉", "🎊",
    )

    private val FOOD_DRINK = listOf(
        "🍏", "🍎", "🍐", "🍊", "🍋", "🍌", "🍉", "🍇", "🍓", "🫐", "🍒", "🍑", "🥭", "🍍", "🥥", "🥝",
        "🍅", "🥑", "🌽", "🥕", "🥨", "🥯", "🍞", "🥐", "🧀", "🍳", "🥞", "🧇", "🥓", "🍗", "🍖", "🌭",
        "🍔", "🍟", "🍕", "🥪", "🌮", "🌯", "🥗", "🍝", "🍜", "🍣", "🍤", "🍿", "🍦", "🍨", "🍧", "🍩",
        "🍪", "🎂", "🍰", "🧁", "🍫", "🍬", "🍭", "☕", "🍵", "🥤", "🧃", "🍹", "🍺", "🍻", "🥂", "🍷",
    )

    private val TRAVEL_PLACES = listOf(
        "🚗", "🚕", "🚙", "🚌", "🏎️", "🚓", "🚑", "🚒", "🚚", "🚲", "🛵", "🏍️", "🚂", "🚆", "🚝", "🚄",
        "✈️", "🛫", "🛬", "🚁", "🚀", "🛸", "⛵", "🛥️", "🚢", "⚓", "🗺️", "🗽", "🗼", "🏰", "🏯", "🎡",
        "🎢", "🎠", "⛲", "🏖️", "🏝️", "🏜️", "🌋", "⛰️", "🏕️", "🏠", "🏨", "🏟️", "🌅", "🌄", "🌠", "🎆",
        "🎇", "🌃", "🌉", "🌌", "🌍", "🌎", "🌏", "🧭",
    )

    private val OBJECTS_SYMBOLS = listOf(
        "⌚", "📱", "💻", "⌨️", "📷", "📸", "🎥", "🎬", "📺", "📻", "🎙️", "🎧", "🎵", "🎶", "🎤", "🔋",
        "💡", "🔦", "📚", "📖", "✏️", "📝", "📌", "📎", "🔑", "🔒", "🎁", "🎈", "🎀", "🪄", "👑", "💎",
        "⚽", "🏀", "🏈", "⚾", "🎾", "🏆", "🎮", "🎲", "✅", "❌", "❓", "❗", "‼️", "⁉️", "💲", "♻️",
        "🔔", "🔕", "💤", "🔴", "🟠", "🟡", "🟢", "🔵", "🟣", "⚫", "⚪", "🔺", "🔻", "♠️", "♥️", "♦️", "♣️",
    )

    val categories: List<EmojiCategory> = listOf(
        EmojiCategory(RECENT_ID, "🕒", "Recent", emptyList()),
        EmojiCategory(DISNEY_ID, "🏰", "Disney", DISNEY),
        EmojiCategory("smileys", "😀", "Smileys", SMILEYS),
        EmojiCategory("gestures", "👍", "Gestures & Hearts", GESTURES_HEARTS),
        EmojiCategory("food", "🍔", "Food & Drink", FOOD_DRINK),
        EmojiCategory("travel", "✈️", "Travel & Places", TRAVEL_PLACES),
        EmojiCategory("objects", "✨", "Objects & Symbols", OBJECTS_SYMBOLS),
    )

    /** Default tab: Recent once the user has used any emoji, otherwise Disney. */
    fun defaultCategoryId(recent: List<String>): String =
        if (recent.isNotEmpty()) RECENT_ID else DISNEY_ID

    /** Adds [emoji] to the front of recents (moving it if already present), capped at [MAX_RECENT]. */
    fun addRecent(recent: List<String>, emoji: String): List<String> {
        if (emoji.isBlank()) return recent
        val updated = ArrayList<String>(recent.size + 1)
        updated.add(emoji)
        for (e in recent) if (e != emoji && updated.size < MAX_RECENT) updated.add(e)
        return updated.take(MAX_RECENT)
    }

    private const val SEPARATOR = "\u001F"

    fun encodeRecent(recent: List<String>): String = recent.joinToString(SEPARATOR)

    fun decodeRecent(raw: String?): List<String> =
        raw?.split(SEPARATOR)?.filter { it.isNotBlank() }?.distinct()?.take(MAX_RECENT) ?: emptyList()
}
