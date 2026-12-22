package com.sudocodyk.sidekickkeyboard.engine

/**
 * Pure Kotlin representation of Android EditorInfo.inputType bitmasks so input-type gating
 * can be unit-tested without Android framework dependencies.
 */
object InputTypeGuard {
    // Mirrors android.text.InputType constants exactly
    const val TYPE_MASK_CLASS = 0x0000000f
    const val TYPE_MASK_VARIATION = 0x00000ff0
    const val TYPE_MASK_FLAGS = 0x00fff000

    const val TYPE_NULL = 0x00000000
    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_CLASS_PHONE = 0x00000003
    const val TYPE_CLASS_DATETIME = 0x00000004

    const val TYPE_TEXT_VARIATION_URI = 0x00000010
    const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0
    const val TYPE_TEXT_VARIATION_FILTER = 0x000000b0

    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010

    const val TYPE_TEXT_FLAG_CAP_CHARACTERS = 0x00001000
    const val TYPE_TEXT_FLAG_CAP_WORDS = 0x00002000
    const val TYPE_TEXT_FLAG_CAP_SENTENCES = 0x00004000
    const val TYPE_TEXT_FLAG_NO_SUGGESTIONS = 0x00080000

    data class Policy(
        val allowAutocorrect: Boolean,
        val allowAutoCap: Boolean,
        val allowDoubleSpacePeriod: Boolean,
        val allowSuggestions: Boolean,
    )

    fun evaluate(inputType: Int): Policy {
        if (inputType == TYPE_NULL) {
            return Policy(
                allowAutocorrect = false,
                allowAutoCap = false,
                allowDoubleSpacePeriod = false,
                allowSuggestions = false,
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
            )
        }

        val isPassword = variation == TYPE_TEXT_VARIATION_PASSWORD ||
            variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == TYPE_TEXT_VARIATION_WEB_PASSWORD
        val isUriOrEmail = variation == TYPE_TEXT_VARIATION_URI ||
            variation == TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        val isFilter = variation == TYPE_TEXT_VARIATION_FILTER
        val noSuggestions = (flags and TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0

        if (isPassword || isUriOrEmail || isFilter || noSuggestions) {
            return Policy(
                allowAutocorrect = false,
                allowAutoCap = false,
                allowDoubleSpacePeriod = false,
                allowSuggestions = false,
            )
        }

        return Policy(
            allowAutocorrect = true,
            allowAutoCap = true,
            allowDoubleSpacePeriod = true,
            allowSuggestions = true,
        )
    }
}
