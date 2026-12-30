package com.sudocodyk.sidekickkeyboard.engine

enum class KeyboardTheme(val id: String, val displayName: String) {
    NEUTRAL("neutral", "Neutral"),
    SIDEKICK_DISNEY("sidekick_disney", "Sidekick Disney"),
    DARK_SLATE("dark_slate", "Dark Slate");

    companion object {
        fun fromId(id: String?): KeyboardTheme =
            entries.firstOrNull { it.id == id } ?: NEUTRAL
    }
}

data class KeyboardSettings(
    val doubleSpacePeriod: Boolean = true,
    val autocorrectOnSpace: Boolean = true,
    val autoCapitalize: Boolean = true,
    val smartContractions: Boolean = true,
    val theme: KeyboardTheme = KeyboardTheme.NEUTRAL,
)
