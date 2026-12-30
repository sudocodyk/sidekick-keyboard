package com.sudocodyk.sidekickkeyboard.prefs

import android.content.Context
import android.content.SharedPreferences
import com.sudocodyk.sidekickkeyboard.engine.EmojiCatalog
import com.sudocodyk.sidekickkeyboard.engine.LearnedTypoFilter
import com.sudocodyk.sidekickkeyboard.engine.SpellEngine
import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.KeyboardTheme
import com.sudocodyk.sidekickkeyboard.engine.PersonalDictionary
import com.sudocodyk.sidekickkeyboard.engine.TextShortcut
import com.sudocodyk.sidekickkeyboard.engine.TextShortcutStore

class PreferencesStore(context: Context) {
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadSettings(): KeyboardSettings {
        migrateThemeToNeutralOnce()
        return loadSettingsAfterThemeMigration()
    }

    /** One-time switch of existing installs onto the plain Neutral theme. Later choices are kept. */
    private fun migrateThemeToNeutralOnce() {
        if (prefs.getBoolean(KEY_NEUTRAL_THEME_MIGRATION, false)) return
        prefs.edit()
            .putString(KEY_THEME, KeyboardTheme.NEUTRAL.id)
            .putBoolean(KEY_NEUTRAL_THEME_MIGRATION, true)
            .apply()
    }

    private fun loadSettingsAfterThemeMigration(): KeyboardSettings = KeyboardSettings(
        doubleSpacePeriod = prefs.getBoolean(KEY_DOUBLE_SPACE, true),
        autocorrectOnSpace = prefs.getBoolean(KEY_AUTOCORRECT, true),
        autoCapitalize = prefs.getBoolean(KEY_AUTO_CAP, true),
        smartContractions = prefs.getBoolean(KEY_SMART_CONTRACTIONS, true),
        theme = KeyboardTheme.fromId(prefs.getString(KEY_THEME, KeyboardTheme.NEUTRAL.id)),
    )

    fun saveSettings(settings: KeyboardSettings) {
        prefs.edit()
            .putBoolean(KEY_DOUBLE_SPACE, settings.doubleSpacePeriod)
            .putBoolean(KEY_AUTOCORRECT, settings.autocorrectOnSpace)
            .putBoolean(KEY_AUTO_CAP, settings.autoCapitalize)
            .putBoolean(KEY_SMART_CONTRACTIONS, settings.smartContractions)
            .putString(KEY_THEME, settings.theme.id)
            .apply()
    }

    fun loadPersonalWords(): Set<String> {
        migrateLearnedTyposIfNeeded()
        return prefs.getStringSet(KEY_PERSONAL_WORDS, emptySet())?.toSet() ?: emptySet()
    }

    /**
     * One-time v1.2.0 migration. Drops saved personal words that are obvious typos
     * (for example "rhat" learned by v1.1.0), and drops pending auto-learn counts for
     * the same kind of word. Capitalized names and words the engine does not correct stay.
     */
    /** Reads saved words without loading the dictionary; used while the IME loads in background. */
    fun loadPersonalWordsDeferred(): Set<String> =
        prefs.getStringSet(KEY_PERSONAL_WORDS, emptySet())?.toSet() ?: emptySet()

    fun migrateLearnedTypos(engine: SpellEngine) = synchronized(MIGRATION_LOCK) {
        migrateLearnedTyposIfNeeded(engine)
    }

    private fun migrateLearnedTyposIfNeeded(preloaded: SpellEngine? = null): Unit = synchronized(MIGRATION_LOCK) {
        if (prefs.getBoolean(KEY_LEARNED_TYPO_MIGRATION, false)) return
        val existingWords = prefs.getStringSet(KEY_PERSONAL_WORDS, emptySet()) ?: emptySet()
        val existingCounts = PersonalDictionary.decodeState(prefs.getString(KEY_AUTO_LEARN_STATE, null)).first
        if (existingWords.isEmpty() && existingCounts.isEmpty()) {
            prefs.edit().putBoolean(KEY_LEARNED_TYPO_MIGRATION, true).apply()
            return
        }
        val engine = try {
            preloaded ?: appContext.assets.open("en_words.tsv").use { SpellEngine.loadFromStream(it) }
        } catch (_: Exception) {
            return
        }
        val saved = prefs.getStringSet(KEY_PERSONAL_WORDS, emptySet())?.toSet() ?: emptySet()
        val (kept, _) = LearnedTypoFilter.migrate(saved, engine)
        val (counts, casing) = PersonalDictionary.decodeState(prefs.getString(KEY_AUTO_LEARN_STATE, null))
        val keptCounts = counts.filterKeys { !LearnedTypoFilter.isObviousTypo(engine, it) }
        val keptCasing = casing.filterKeys { it in keptCounts }
        prefs.edit()
            .putStringSet(KEY_PERSONAL_WORDS, kept)
            .putString(KEY_AUTO_LEARN_STATE, PersonalDictionary.encodeState(keptCounts, keptCasing))
            .putBoolean(KEY_LEARNED_TYPO_MIGRATION, true)
            .apply()
    }

    fun addPersonalWord(word: String): Set<String> {
        val clean = word.trim()
        if (clean.isEmpty()) return loadPersonalWords()
        val updated = loadPersonalWords()
            .filterNot { it.equals(clean, ignoreCase = true) }
            .toMutableSet()
            .apply { add(clean) }
        prefs.edit().putStringSet(KEY_PERSONAL_WORDS, updated).apply()
        return updated
    }

    fun removePersonalWord(word: String): Set<String> {
        val clean = word.trim()
        val updated = loadPersonalWords()
            .filterNot { it.equals(clean, ignoreCase = true) }
            .toSet()
        prefs.edit().putStringSet(KEY_PERSONAL_WORDS, updated).apply()
        return updated
    }

    fun loadAutoLearnState(): Pair<Map<String, Int>, Map<String, String>> =
        PersonalDictionary.decodeState(prefs.getString(KEY_AUTO_LEARN_STATE, null))

    fun saveAutoLearnState(counts: Map<String, Int>, casing: Map<String, String>) {
        prefs.edit()
            .putString(KEY_AUTO_LEARN_STATE, PersonalDictionary.encodeState(counts, casing))
            .apply()
    }

    fun loadTextShortcuts(): List<TextShortcut> {
        if (!prefs.getBoolean(KEY_SHORTCUTS_SEEDED, false)) {
            val defaults = TextShortcutStore.defaultShortcuts()
            saveTextShortcuts(defaults)
            return defaults
        }
        return TextShortcutStore.decodeList(prefs.getString(KEY_TEXT_SHORTCUTS, null))
    }

    fun saveTextShortcuts(shortcuts: List<TextShortcut>) {
        prefs.edit()
            .putBoolean(KEY_SHORTCUTS_SEEDED, true)
            .putString(KEY_TEXT_SHORTCUTS, TextShortcutStore.encodeList(shortcuts))
            .apply()
    }

    fun addTextShortcut(trigger: String, expansion: String): List<TextShortcut> {
        val store = TextShortcutStore(loadTextShortcuts())
        val updated = store.addOrUpdate(trigger, expansion)
        saveTextShortcuts(updated)
        return updated
    }

    fun removeTextShortcut(trigger: String): List<TextShortcut> {
        val store = TextShortcutStore(loadTextShortcuts())
        val updated = store.remove(trigger)
        saveTextShortcuts(updated)
        return updated
    }

    fun loadRecentEmojis(): List<String> =
        EmojiCatalog.decodeRecent(prefs.getString(KEY_RECENT_EMOJIS, null))

    fun addRecentEmoji(emoji: String): List<String> {
        val updated = EmojiCatalog.addRecent(loadRecentEmojis(), emoji)
        prefs.edit().putString(KEY_RECENT_EMOJIS, EmojiCatalog.encodeRecent(updated)).apply()
        return updated
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private val MIGRATION_LOCK = Any()
        private const val PREFS_NAME = "sidekick_qwerty_prefs"
        private const val KEY_DOUBLE_SPACE = "double_space_period"
        private const val KEY_AUTOCORRECT = "autocorrect_on_space"
        private const val KEY_AUTO_CAP = "auto_capitalize"
        private const val KEY_SMART_CONTRACTIONS = "smart_contractions"
        private const val KEY_THEME = "keyboard_theme"
        private const val KEY_NEUTRAL_THEME_MIGRATION = "neutral_theme_migration_v120"
        private const val KEY_PERSONAL_WORDS = "personal_words"
        private const val KEY_AUTO_LEARN_STATE = "auto_learn_state"
        private const val KEY_LEARNED_TYPO_MIGRATION = "learned_typo_migration_v120"
        private const val KEY_TEXT_SHORTCUTS = "text_shortcuts"
        private const val KEY_SHORTCUTS_SEEDED = "text_shortcuts_seeded"
        private const val KEY_RECENT_EMOJIS = "recent_emojis"
    }
}
