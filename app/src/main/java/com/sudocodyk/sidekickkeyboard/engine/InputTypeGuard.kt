package com.sudocodyk.sidekickkeyboard.engine

/**
 * Decides whether autocorrect, auto-capitalization, double-space period, and suggestions
 * are allowed for a given Android EditorInfo.inputType value.
 * Uses raw Android InputType bit constants so unit tests run cleanly on the JVM.
 *
 * v1.2.0:
 * - Real password, email, URI, and non-text fields are ALWAYS blocked.
 * - Normal text, chat, and web fields (including those setting TYPE_TEXT_FLAG_NO_SUGGESTIONS,
 *   TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, or TYPE_TEXT_FLAG_AUTO_COMPLETE) still get autocorrect,
 *   because many Android/Flutter/Compose/WebView chat inputs set NO_SUGGESTIONS just to hide
 *   stock OS red underlines.
 * - TYPE_TEXT_VARIATION_FILTER (search/filter boxes) keeps suggestions visible on the bar
 *   without aggressively auto-replacing partial filter queries.
 */
object InputTypeGuard {
    const val TYPE_NULL = 0x00000000
    const val TYPE_MASK_CLASS = 0x0000000f
    const val TYPE_MASK_VARIATION = 0x00000ff0
    const val TYPE_MASK_FLAGS = 0x00fff000

    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_CLASS_PHONE = 0x00000003
    const val TYPE_CLASS_DATETIME = 0x00000004

    const val TYPE_TEXT_VARIATION_URI = 0x00000010
    const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_EDIT_TEXT = 0x000000a0
    const val TYPE_TEXT_VARIATION_FILTER = 0x000000b0
    const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0
    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010

    const val TYPE_TEXT_FLAG_CAP_CHARACTERS = 0x00001000
    const val TYPE_TEXT_FLAG_CAP_WORDS = 0x00002000
    const val TYPE_TEXT_FLAG_CAP_SENTENCES = 0x00004000
    const val TYPE_TEXT_FLAG_AUTO_CORRECT = 0x00008000
    const val TYPE_TEXT_FLAG_AUTO_COMPLETE = 0x00010000
    const val TYPE_TEXT_FLAG_NO_SUGGESTIONS = 0x00080000

    enum class AutoCapMode {
        NONE,
        SENTENCES,
        WORDS,
        CHARACTERS,
    }

    data class Policy(
        val allowAutocorrect: Boolean,
        val allowAutoCap: Boolean,
        val allowDoubleSpacePeriod: Boolean,
        val allowSuggestions: Boolean,
        val autoCapMode: AutoCapMode = if (allowAutoCap) AutoCapMode.SENTENCES else AutoCapMode.NONE,
    )

    fun evaluate(inputType: Int): Policy {
        if (inputType == TYPE_NULL) {
            return Policy(
                allowAutocorrect = false,
                allowAutoCap = false,
                allowDoubleSpacePeriod = false,
                allowSuggestions = false,
                autoCapMode = AutoCapMode.NONE,
            )
        }
        val clazz = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        val flags = inputType and TYPE_MASK_FLAGS

        if (clazz != TYPE_CLASS_TEXT) {
            return Policy(
                allowAutocorrect = false,
                allowAutoCap = false,
                allowDoubleSpacePeriod = false,
                allowSuggestions = false,
                autoCapMode = AutoCapMode.NONE,
            )
        }

        val isPassword = variation == TYPE_TEXT_VARIATION_PASSWORD ||
            variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == TYPE_TEXT_VARIATION_WEB_PASSWORD
        val isUriOrEmail = variation == TYPE_TEXT_VARIATION_URI ||
            variation == TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS

        if (isPassword || isUriOrEmail) {
            return Policy(
                allowAutocorrect = false,
                allowAutoCap = false,
                allowDoubleSpacePeriod = false,
                allowSuggestions = false,
                autoCapMode = AutoCapMode.NONE,
            )
        }

        if (variation == TYPE_TEXT_VARIATION_FILTER) {
            return Policy(
                allowAutocorrect = false,
                allowAutoCap = false,
                allowDoubleSpacePeriod = false,
                allowSuggestions = true,
                autoCapMode = AutoCapMode.NONE,
            )
        }

        val capMode = when {
            (flags and TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0 -> AutoCapMode.CHARACTERS
            (flags and TYPE_TEXT_FLAG_CAP_WORDS) != 0 -> AutoCapMode.WORDS
            (flags and TYPE_TEXT_FLAG_CAP_SENTENCES) != 0 -> AutoCapMode.SENTENCES
            else -> AutoCapMode.SENTENCES
        }

        return Policy(
            allowAutocorrect = true,
            allowAutoCap = true,
            allowDoubleSpacePeriod = true,
            allowSuggestions = true,
            autoCapMode = capMode,
        )
    }
}
