package com.sudocodyk.sidekickkeyboard

import com.sudocodyk.sidekickkeyboard.engine.EmojiCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiCatalogTest {

    private val requestedDisney = listOf(
        "🏰", "🎆", "🎇", "✨", "🐭", "🎀", "🦆", "🐶", "🎢", "🎡", "🎠", "🚂", "🚝", "🚢", "⛵", "🛥️",
        "🌴", "☀️", "🌅", "🌙", "⭐", "🍿", "🍦", "🍨", "🧁", "🍩", "🥨", "🍭", "🍕", "🍔", "🍹", "👑",
        "🧚", "🪄", "🏴‍☠️", "🧜‍♀️", "🦁", "🐘", "🦒", "🎭", "🎬", "📸", "🎞️", "🎶", "🎵", "💛", "💙", "❤️",
        "🤍", "🎉",
    )

    @Test
    fun disneyTabIsFirstAfterRecentAndContainsRequestedEmoji() {
        val ids = EmojiCatalog.categories.map { it.id }
        assertEquals(listOf("recent", "disney"), ids.take(2))
        val disney = EmojiCatalog.categories.first { it.id == EmojiCatalog.DISNEY_ID }
        assertEquals("🏰", disney.icon)
        for (e in requestedDisney) assertTrue("Disney tab missing $e", disney.emojis.contains(e))
        assertEquals(requestedDisney.size, disney.emojis.size)
    }

    @Test
    fun categoriesFollowIphoneStyleOrder() {
        assertEquals(
            listOf("Recent", "Disney", "Smileys", "Gestures & Hearts", "Food & Drink", "Travel & Places", "Objects & Symbols"),
            EmojiCatalog.categories.map { it.label },
        )
        assertEquals(
            listOf("🕒", "🏰", "😀", "👍", "🍔", "✈️", "✨"),
            EmojiCatalog.categories.map { it.icon },
        )
        for (cat in EmojiCatalog.categories.drop(2)) assertTrue(cat.label + " empty", cat.emojis.size >= 32)
    }

    @Test
    fun defaultTabIsDisneyUntilEmojiUsedThenRecent() {
        assertEquals(EmojiCatalog.DISNEY_ID, EmojiCatalog.defaultCategoryId(emptyList()))
        assertEquals(EmojiCatalog.RECENT_ID, EmojiCatalog.defaultCategoryId(listOf("🏰")))
    }

    @Test
    fun recentEmojiOrderIsNewestFirstAndDeduped() {
        var recent = emptyList<String>()
        recent = EmojiCatalog.addRecent(recent, "🏰")
        recent = EmojiCatalog.addRecent(recent, "🎆")
        recent = EmojiCatalog.addRecent(recent, "🐭")
        assertEquals(listOf("🐭", "🎆", "🏰"), recent)
        recent = EmojiCatalog.addRecent(recent, "🏰")
        assertEquals(listOf("🏰", "🐭", "🎆"), recent)
    }

    @Test
    fun recentEmojiListIsCappedAt24() {
        var recent = emptyList<String>()
        val pool = EmojiCatalog.categories.first { it.id == "smileys" }.emojis
        for (e in pool.take(30)) recent = EmojiCatalog.addRecent(recent, e)
        assertEquals(24, recent.size)
        assertEquals(pool[29], recent.first())
    }

    @Test
    fun recentEmojiPersistenceRoundTripsThroughString() {
        val recent = listOf("🏴‍☠️", "🧜‍♀️", "❤️", "🏰", "☀️")
        val encoded = EmojiCatalog.encodeRecent(recent)
        assertEquals(recent, EmojiCatalog.decodeRecent(encoded))
        assertEquals(emptyList<String>(), EmojiCatalog.decodeRecent(null))
        assertEquals(emptyList<String>(), EmojiCatalog.decodeRecent(""))
    }
}
