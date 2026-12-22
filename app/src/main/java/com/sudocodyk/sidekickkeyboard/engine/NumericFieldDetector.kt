package com.sudocodyk.sidekickkeyboard.engine

/**
 * Pure Kotlin (JVM-testable) detection of numeric / phone editor fields so the
 * 123 Number Keypad drawer can open automatically. Mirrors android.text.InputType bitmasks.
 */
object NumericFieldDetector {
    const val TYPE_MASK_CLASS = 0x0000000f

    const val TYPE_NULL = 0x00000000
    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_CLASS_PHONE = 0x00000003
    const val TYPE_CLASS_DATETIME = 0x00000004

    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010
    const val TYPE_NUMBER_FLAG_SIGNED = 0x00001000
    const val TYPE_NUMBER_FLAG_DECIMAL = 0x00002000

    const val TYPE_DATETIME_VARIATION_DATE = 0x00000010
    const val TYPE_DATETIME_VARIATION_TIME = 0x00000020

    /** Number, PIN/password-number, decimal number, phone and date/time fields open the keypad. */
    fun shouldAutoOpenNumpad(inputType: Int): Boolean {
        if (inputType == TYPE_NULL) return false
        return when (inputType and TYPE_MASK_CLASS) {
            TYPE_CLASS_NUMBER, TYPE_CLASS_PHONE, TYPE_CLASS_DATETIME -> true
            else -> false
        }
    }

    fun isPhoneField(inputType: Int): Boolean =
        inputType != TYPE_NULL && (inputType and TYPE_MASK_CLASS) == TYPE_CLASS_PHONE

    /**
     * Whether a physical hardware-key press should collapse an open number keypad.
     * On a normal text field a typed letter collapses it (like the emoji/clipboard drawers);
     * on numeric/phone fields the keypad stays open while the user types digits.
     */
    fun shouldCollapseNumpadOnPhysicalChar(inputType: Int, ch: Char): Boolean =
        !shouldAutoOpenNumpad(inputType) && ch.isLetter()
}

/** What a number-keypad key does when tapped. */
enum class NumpadAction { TEXT, BACKSPACE, ENTER }

data class NumpadKey(
    val label: String,
    val action: NumpadAction = NumpadAction.TEXT,
    /** Text committed on tap (for TEXT keys). */
    val output: String = label,
    /** Optional long-press alternate output (e.g. "-" long-press inserts "/"). */
    val longPressOutput: String? = null,
    /** Action/function keys are drawn in the accent colour. */
    val isAccent: Boolean = false,
)

/**
 * 4 rows x 4 columns keypad layout: three big digit columns + right action column.
 * Numeric mode:            Phone mode:
 *   1 2 3 ⌫                  1 2 3 ⌫
 *   4 5 6 -                  4 5 6 -
 *   7 8 9 +                  7 8 9 +
 *   . 0 , ↵                  * 0 # ↵
 */
object NumpadLayout {
    const val ROWS = 4
    const val COLUMNS = 4

    fun rows(phoneMode: Boolean): List<List<NumpadKey>> = listOf(
        listOf(digit("1"), digit("2"), digit("3"), NumpadKey("⌫", NumpadAction.BACKSPACE, output = "", isAccent = true)),
        listOf(digit("4"), digit("5"), digit("6"), NumpadKey("-", longPressOutput = "/", isAccent = true)),
        listOf(digit("7"), digit("8"), digit("9"), NumpadKey("+", isAccent = true)),
        if (phoneMode) {
            listOf(NumpadKey("*"), digit("0"), NumpadKey("#"), enter())
        } else {
            listOf(NumpadKey("."), digit("0"), NumpadKey(","), enter())
        },
    )

    fun keys(phoneMode: Boolean): List<NumpadKey> = rows(phoneMode).flatten()

    private fun digit(d: String) = NumpadKey(d)
    private fun enter() = NumpadKey("↵", NumpadAction.ENTER, output = "", isAccent = true)
}
