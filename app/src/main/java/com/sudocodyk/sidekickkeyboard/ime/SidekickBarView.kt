package com.sudocodyk.sidekickkeyboard.ime

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.sudocodyk.sidekickkeyboard.engine.KeyboardTheme
import com.sudocodyk.sidekickkeyboard.engine.SuggestionPill
import com.sudocodyk.sidekickkeyboard.engine.SuggestionResult

/**
 * Slim, zero-dead-gap physical-QWERTY bottom bar (~46 dp) with:
 * - 3 suggestion pills while composing a word
 * - Clean quick-punctuation strip + Shift/Caps indicator badge when idle
 * - Collapsible Emoji and Symbol drawers that auto-collapse on physical typing
 */
class SidekickBarView(
    context: Context,
    private val onPickSuggestion: (SuggestionPill) -> Unit,
    private val onInsertText: (String) -> Unit,
) : LinearLayout(context) {

    enum class DrawerMode { NONE, EMOJI, SYMBOLS }

    private data class Palette(
        val barBg: Int,
        val topHairline: Int,
        val pillBg: Int,
        val pillHighlightBg: Int,
        val pillHighlightStroke: Int,
        val textPrimary: Int,
        val textHighlight: Int,
        val textSecondary: Int,
        val badgeBg: Int,
        val badgeText: Int,
        val drawerBg: Int,
        val keyBg: Int,
    )

    private var theme: KeyboardTheme = KeyboardTheme.SIDEKICK_DISNEY
    private var drawerMode: DrawerMode = DrawerMode.NONE
    private var activeEmojiCategory: Int = 0
    private var currentSuggestions: SuggestionResult? = null
    private var shiftActive: Boolean = false
    private var capsActive: Boolean = false

    private val topHairlineView: View
    private val mainRow: LinearLayout
    private val leftContentContainer: LinearLayout
    private val shiftBadge: TextView
    private val emojiToggleBtn: TextView
    private val symbolToggleBtn: TextView
    private val drawerContainer: LinearLayout

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        topHairlineView = View(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1))
        }
        addView(topHairlineView)

        mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(46))
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }

        leftContentContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        }
        mainRow.addView(leftContentContainer)

        shiftBadge = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(7), dp(3), dp(7), dp(3))
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)).apply {
                marginEnd = dp(4)
            }
        }
        mainRow.addView(shiftBadge)

        emojiToggleBtn = buildActionButton("😊") {
            setDrawerMode(if (drawerMode == DrawerMode.EMOJI) DrawerMode.NONE else DrawerMode.EMOJI)
        }
        mainRow.addView(emojiToggleBtn)

        symbolToggleBtn = buildActionButton("?!#") {
            setDrawerMode(if (drawerMode == DrawerMode.SYMBOLS) DrawerMode.NONE else DrawerMode.SYMBOLS)
        }
        mainRow.addView(symbolToggleBtn)

        addView(mainRow)

        drawerContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            visibility = View.GONE
        }
        addView(drawerContainer)

        // Apply ONLY bottom navigation bar inset when present; never add empty top gap!
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(0, 0, 0, navBottom)
            insets
        }

        applyTheme(theme)
        renderMainRow()
    }

    fun applyTheme(newTheme: KeyboardTheme) {
        theme = newTheme
        val p = palette()
        setBackgroundColor(p.barBg)
        topHairlineView.setBackgroundColor(p.topHairline)
        drawerContainer.setBackgroundColor(p.drawerBg)

        styleToggleButton(emojiToggleBtn, drawerMode == DrawerMode.EMOJI)
        styleToggleButton(symbolToggleBtn, drawerMode == DrawerMode.SYMBOLS)
        shiftBadge.background = roundedRect(p.badgeBg, dp(8).toFloat())
        shiftBadge.setTextColor(p.badgeText)

        renderMainRow()
        if (drawerMode != DrawerMode.NONE) {
            renderDrawer()
        }
    }

    fun setSuggestions(result: SuggestionResult?) {
        currentSuggestions = result
        renderMainRow()
    }

    fun updateModifierState(shift: Boolean, caps: Boolean) {
        if (shiftActive == shift && capsActive == caps) return
        shiftActive = shift
        capsActive = caps
        when {
            caps -> {
                shiftBadge.text = "⇪"
                shiftBadge.visibility = View.VISIBLE
            }
            shift -> {
                shiftBadge.text = "⇧"
                shiftBadge.visibility = View.VISIBLE
            }
            else -> {
                shiftBadge.visibility = View.GONE
            }
        }
    }

    fun collapseDrawer() {
        if (drawerMode != DrawerMode.NONE) {
            setDrawerMode(DrawerMode.NONE)
        }
    }

    private fun setDrawerMode(mode: DrawerMode) {
        drawerMode = mode
        styleToggleButton(emojiToggleBtn, mode == DrawerMode.EMOJI)
        styleToggleButton(symbolToggleBtn, mode == DrawerMode.SYMBOLS)
        if (mode == DrawerMode.NONE) {
            drawerContainer.visibility = View.GONE
            drawerContainer.removeAllViews()
        } else {
            drawerContainer.visibility = View.VISIBLE
            renderDrawer()
        }
    }

    private fun renderMainRow() {
        leftContentContainer.removeAllViews()
        val p = palette()
        val suggestions = currentSuggestions

        if (suggestions != null && suggestions.pills.isNotEmpty()) {
            // 3-pill suggestion strip
            val pills = suggestions.pills.take(3)
            for (pill in pills) {
                val tv = TextView(context).apply {
                    text = pill.label
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = if (pill.isHighlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (pill.isHighlighted) p.textHighlight else p.textPrimary)
                    background = if (pill.isHighlighted) {
                        roundedRect(p.pillHighlightBg, dp(10).toFloat(), p.pillHighlightStroke, dp(1))
                    } else {
                        roundedRect(p.pillBg, dp(10).toFloat())
                    }
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    layoutParams = LayoutParams(0, dp(34), 1f).apply {
                        marginEnd = dp(5)
                    }
                    setOnClickListener { onPickSuggestion(pill) }
                }
                leftContentContainer.addView(tv)
            }
        } else {
            // Idle single-row quick punctuation strip: , ' ! ? .
            for (punct in QUICK_PUNCTUATION) {
                val tv = TextView(context).apply {
                    text = punct
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(p.textPrimary)
                    background = roundedRect(p.pillBg, dp(9).toFloat())
                    layoutParams = LayoutParams(0, dp(34), 1f).apply {
                        marginEnd = dp(5)
                    }
                    setOnClickListener { onInsertText(punct) }
                }
                leftContentContainer.addView(tv)
            }
        }
    }

    private fun renderDrawer() {
        drawerContainer.removeAllViews()
        val p = palette()

        if (drawerMode == DrawerMode.EMOJI) {
            // Category tabs
            val tabRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(34))
                setPadding(dp(6), dp(3), dp(6), dp(3))
            }
            EMOJI_CATEGORIES.forEachIndexed { idx, (label, _) ->
                val selected = idx == activeEmojiCategory
                val tab = TextView(context).apply {
                    text = label
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (selected) p.textHighlight else p.textSecondary)
                    background = if (selected) {
                        roundedRect(p.pillHighlightBg, dp(8).toFloat(), p.pillHighlightStroke, dp(1))
                    } else {
                        null
                    }
                    layoutParams = LayoutParams(0, dp(28), 1f).apply {
                        marginEnd = dp(4)
                    }
                    setOnClickListener {
                        activeEmojiCategory = idx
                        renderDrawer()
                    }
                }
                tabRow.addView(tab)
            }
            drawerContainer.addView(tabRow)

            val emojis = EMOJI_CATEGORIES[activeEmojiCategory].second
            drawerContainer.addView(buildCompactGrid(emojis, columns = 8, textSizeSp = 20f))
        } else if (drawerMode == DrawerMode.SYMBOLS) {
            drawerContainer.addView(buildCompactGrid(SYMBOLS, columns = 8, textSizeSp = 16f))
        }
    }

    private fun buildCompactGrid(items: List<String>, columns: Int, textSizeSp: Float): View {
        val p = palette()
        val grid = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding(dp(6), dp(2), dp(6), dp(6))
        }

        val rows = items.chunked(columns)
        for (rowItems in rows) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36)).apply {
                    bottomMargin = dp(4)
                }
            }
            for (item in rowItems) {
                val cell = TextView(context).apply {
                    text = item
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                    setTextColor(p.textPrimary)
                    background = roundedRect(p.keyBg, dp(8).toFloat())
                    layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        marginEnd = dp(4)
                    }
                    setOnClickListener { onInsertText(item) }
                }
                row.addView(cell)
            }
            // Pad incomplete final row for even grid geometry
            repeat(columns - rowItems.size) {
                row.addView(View(context).apply {
                    layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        marginEnd = dp(4)
                    }
                })
            }
            grid.addView(row)
        }
        return grid
    }

    private fun buildActionButton(label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(dp(40), dp(34)).apply {
                marginStart = dp(4)
            }
            setOnClickListener { onClick() }
        }

    private fun styleToggleButton(btn: TextView, active: Boolean) {
        val p = palette()
        btn.setTextColor(if (active) p.textHighlight else p.textPrimary)
        btn.background = if (active) {
            roundedRect(p.pillHighlightBg, dp(9).toFloat(), p.pillHighlightStroke, dp(1))
        } else {
            roundedRect(p.pillBg, dp(9).toFloat())
        }
    }

    private fun palette(): Palette = when (theme) {
        KeyboardTheme.SIDEKICK_DISNEY -> Palette(
            barBg = Color.parseColor("#1B2654"),
            topHairline = Color.parseColor("#E8C15A"),
            pillBg = Color.parseColor("#253470"),
            pillHighlightBg = Color.parseColor("#30438E"),
            pillHighlightStroke = Color.parseColor("#E8C15A"),
            textPrimary = Color.parseColor("#F6F0DF"),
            textHighlight = Color.parseColor("#E8C15A"),
            textSecondary = Color.parseColor("#B9C4E4"),
            badgeBg = Color.parseColor("#E8C15A"),
            badgeText = Color.parseColor("#141D42"),
            drawerBg = Color.parseColor("#141D42"),
            keyBg = Color.parseColor("#223069"),
        )
        KeyboardTheme.DARK_SLATE -> Palette(
            barBg = Color.parseColor("#1C1F26"),
            topHairline = Color.parseColor("#333A47"),
            pillBg = Color.parseColor("#272C36"),
            pillHighlightBg = Color.parseColor("#293B5C"),
            pillHighlightStroke = Color.parseColor("#5B9BFF"),
            textPrimary = Color.parseColor("#F4F6FA"),
            textHighlight = Color.parseColor("#80B4FF"),
            textSecondary = Color.parseColor("#9AA3B5"),
            badgeBg = Color.parseColor("#5B9BFF"),
            badgeText = Color.parseColor("#10141C"),
            drawerBg = Color.parseColor("#15181E"),
            keyBg = Color.parseColor("#252A34"),
        )
    }

    private fun roundedRect(fill: Int, radiusPx: Float, strokeColor: Int = 0, strokeWidthPx: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private val QUICK_PUNCTUATION = listOf(",", "'", "!", "?", ".")

        private val SYMBOLS = listOf(
            "@", "#", "$", "%", "&", "-", "+", "(",
            ")", "/", ":", ";", "\"", "~", "_", "=",
            "*", "[", "]", "{", "}", "<", ">", "\\",
            "|", "^", "°", "•", "€", "£", "¥", "—"
        )

        private val EMOJI_CATEGORIES = listOf(
            "😊" to listOf("😀", "😂", "🤣", "😊", "😍", "🥰", "😘", "😎", "🤔", "😅", "😭", "😮", "😴", "🥳", "🤩", "🙏"),
            "❤️" to listOf("❤️", "🧡", "💛", "💚", "💙", "💜", "🤍", "✨", "🔥", "🎉", "🎊", "👍", "👎", "👏", "🙌", "🫶"),
            "🏰" to listOf("🏰", "🎆", "🎇", "🎢", "🎡", "🎠", "🐭", "🎀", "👑", "🪄", "🌟", "⛵", "🌴", "☀️", "🌈", "🍿"),
            "🍔" to listOf("☕", "🍕", "🍔", "🍟", "🌮", "🍦", "🍩", "🍪", "🥨", "🥤", "🍺", "🥂", "✈️", "🚗", "📱", "📸"),
        )
    }
}
