package com.sudocodyk.sidekickkeyboard.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.sudocodyk.sidekickkeyboard.engine.ClipboardHistoryStore
import com.sudocodyk.sidekickkeyboard.engine.ClipboardShortcut
import com.sudocodyk.sidekickkeyboard.engine.EmojiCatalog
import com.sudocodyk.sidekickkeyboard.engine.KeyboardTheme
import com.sudocodyk.sidekickkeyboard.engine.NumpadAction
import com.sudocodyk.sidekickkeyboard.engine.NumpadKey
import com.sudocodyk.sidekickkeyboard.engine.NumpadLayout
import com.sudocodyk.sidekickkeyboard.engine.SuggestionPill
import com.sudocodyk.sidekickkeyboard.engine.SuggestionResult

/**
 * Slim, zero-dead-gap physical-QWERTY bottom bar (~46 dp) with:
 * - 3 suggestion pills while composing a word
 * - Clean quick-punctuation strip + Shift/Caps indicator badge when idle
 * - Quick "Paste" pill on the idle strip when a fresh clipboard clip is available
 * - Collapsible Emoji, Symbol and Clipboard & Edit drawers that auto-collapse on physical typing
 */
class SidekickBarView(
    context: Context,
    private val onPickSuggestion: (SuggestionPill) -> Unit,
    private val onInsertText: (String) -> Unit,
    private val onInsertEmoji: (String) -> Unit = onInsertText,
    private val onEditAction: (ClipboardShortcut) -> Boolean = { false },
    private val onPasteClip: (String?) -> Unit = {},
    private val clipboardItems: () -> List<String> = { emptyList() },
    private val freshPasteClip: () -> String? = { null },
    private val onDismissPasteClip: () -> Unit = {},
    private val onClearClipboard: () -> Unit = {},
    private val recentEmojis: () -> List<String> = { emptyList() },
    private val onNumpadBackspace: () -> Unit = {},
    private val onNumpadEnter: () -> Unit = {},
) : LinearLayout(context) {

    enum class DrawerMode { NONE, EMOJI, SYMBOLS, CLIPBOARD, NUMPAD }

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
        val keyPressedBg: Int,
        val actionKeyBg: Int,
        val flat: Boolean = false,
    )

    private var theme: KeyboardTheme = KeyboardTheme.NEUTRAL
    private var drawerMode: DrawerMode = DrawerMode.NONE
    private var activeEmojiCategoryId: String? = null
    private var currentSuggestions: SuggestionResult? = null
    private var shiftActive: Boolean = false
    private var capsActive: Boolean = false
    private var numpadPhoneMode: Boolean = false
    private val repeatHandler = Handler(Looper.getMainLooper())

    private val topHairlineView: View
    private val mainRow: LinearLayout
    private val leftContentContainer: LinearLayout
    private val shiftBadge: TextView
    private val clipboardToggleBtn: TextView
    private val emojiToggleBtn: TextView
    private val symbolToggleBtn: TextView
    private val numpadToggleBtn: TextView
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
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(42))
            setPadding(dp(6), dp(3), dp(6), dp(3))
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

        clipboardToggleBtn = buildActionButton("📋") {
            setDrawerMode(if (drawerMode == DrawerMode.CLIPBOARD) DrawerMode.NONE else DrawerMode.CLIPBOARD)
        }.apply { contentDescription = "Clipboard and edit" }
        mainRow.addView(clipboardToggleBtn)

        emojiToggleBtn = buildActionButton("😊") {
            if (drawerMode == DrawerMode.EMOJI) {
                setDrawerMode(DrawerMode.NONE)
            } else {
                activeEmojiCategoryId = null // re-pick default (Recent if used, else Disney)
                setDrawerMode(DrawerMode.EMOJI)
            }
        }.apply { contentDescription = "Emoji" }
        mainRow.addView(emojiToggleBtn)

        numpadToggleBtn = buildActionButton("123") {
            setDrawerMode(if (drawerMode == DrawerMode.NUMPAD) DrawerMode.NONE else DrawerMode.NUMPAD)
        }.apply { contentDescription = "Number keypad" }
        mainRow.addView(numpadToggleBtn)

        symbolToggleBtn = buildActionButton("?!#") {
            setDrawerMode(if (drawerMode == DrawerMode.SYMBOLS) DrawerMode.NONE else DrawerMode.SYMBOLS)
        }.apply { contentDescription = "Symbols" }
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

        styleToggleButton(clipboardToggleBtn, drawerMode == DrawerMode.CLIPBOARD)
        styleToggleButton(emojiToggleBtn, drawerMode == DrawerMode.EMOJI)
        styleToggleButton(symbolToggleBtn, drawerMode == DrawerMode.SYMBOLS)
        styleToggleButton(numpadToggleBtn, drawerMode == DrawerMode.NUMPAD)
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

    /** Re-reads clipboard state (quick Paste pill + clipboard drawer list). */
    fun refreshClipboard() {
        renderMainRow()
        if (drawerMode == DrawerMode.CLIPBOARD) renderDrawer()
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

    val isNumpadOpen: Boolean get() = drawerMode == DrawerMode.NUMPAD

    /** Opens the 123 Number Keypad drawer (used for automatic open on numeric/phone fields). */
    fun openNumpad(phoneMode: Boolean) {
        numpadPhoneMode = phoneMode
        if (drawerMode == DrawerMode.NUMPAD) renderDrawer() else setDrawerMode(DrawerMode.NUMPAD)
    }

    /** Sets the keypad layout for the current field (phone fields show * and # on the bottom row). */
    fun setNumpadPhoneMode(phoneMode: Boolean) {
        if (numpadPhoneMode == phoneMode) return
        numpadPhoneMode = phoneMode
        if (drawerMode == DrawerMode.NUMPAD) renderDrawer()
    }

    private fun setDrawerMode(mode: DrawerMode) {
        drawerMode = mode
        styleToggleButton(clipboardToggleBtn, mode == DrawerMode.CLIPBOARD)
        styleToggleButton(emojiToggleBtn, mode == DrawerMode.EMOJI)
        styleToggleButton(symbolToggleBtn, mode == DrawerMode.SYMBOLS)
        styleToggleButton(numpadToggleBtn, mode == DrawerMode.NUMPAD)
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
            // When showing next-word predictions after Space, keep a fresh Paste pill accessible.
            val freshForPred = if (suggestions.isNextWordPrediction) freshPasteClip() else null
            val maxPills = if (!freshForPred.isNullOrEmpty()) 2 else 3
            if (!freshForPred.isNullOrEmpty()) {
                addFreshPastePill(p, freshForPred, weight = 1.4f)
            }
            // iPhone-style 3-slot suggestion bar:
            // Left = quoted typed word, Middle = highlighted pending correction, Right = alternative.
            val pills = suggestions.pills.take(maxPills)
            val totalSlots = if (!freshForPred.isNullOrEmpty()) pills.size else 3
            for (idx in 0 until totalSlots) {
                if (idx > 0) {
                    val divider = View(context).apply {
                        setBackgroundColor(p.topHairline)
                        layoutParams = LayoutParams(dp(1), dp(20)).apply {
                            marginStart = dp(2)
                            marginEnd = dp(2)
                        }
                    }
                    leftContentContainer.addView(divider)
                }
                val pill = pills.getOrNull(idx)
                if (pill == null) {
                    val spacer = View(context).apply {
                        layoutParams = LayoutParams(0, dp(34), 1f)
                    }
                    leftContentContainer.addView(spacer)
                    continue
                }
                val tv = TextView(context).apply {
                    text = pill.label
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT
                    setTextColor(
                        when {
                            pill.isHighlighted -> p.textHighlight
                            pill.isLiteral -> p.textSecondary
                            else -> p.textPrimary
                        }
                    )
                    background = if (pill.isHighlighted) {
                        if (p.flat) roundedRect(p.pillHighlightBg, dp(8).toFloat())
                        else roundedRect(p.pillHighlightBg, dp(8).toFloat(), p.pillHighlightStroke, dp(1))
                    } else if (p.flat) {
                        null
                    } else {
                        roundedRect(p.pillBg, dp(10).toFloat())
                    }
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    layoutParams = LayoutParams(0, dp(34), 1f).apply {
                        marginStart = dp(2)
                        marginEnd = dp(2)
                    }
                    setOnClickListener { onPickSuggestion(pill) }
                }
                leftContentContainer.addView(tv)
            }
            return
        }

        // Idle strip: optional quick Paste pill on the left, then , ' ! ? .
        val fresh = freshPasteClip()
        if (!fresh.isNullOrEmpty()) {
            addFreshPastePill(p, fresh, weight = 2.4f)
        }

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

    private fun addFreshPastePill(p: Palette, fresh: String, weight: Float) {
        val pasteGroup = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(p.pillHighlightBg, dp(9).toFloat(), p.pillHighlightStroke, dp(1))
            layoutParams = LayoutParams(0, dp(34), weight).apply {
                marginEnd = dp(5)
            }
        }
        val pasteLabel = TextView(context).apply {
            text = ClipboardHistoryStore.pastePreviewLabel(fresh)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT
            setTextColor(p.textHighlight)
            setPadding(dp(8), 0, dp(2), 0)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                onPasteClip(fresh)
                onDismissPasteClip()
                refreshClipboard()
            }
        }
        val dismiss = TextView(context).apply {
            text = "×"
            gravity = Gravity.CENTER
            contentDescription = "Dismiss paste suggestion"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(p.textSecondary)
            setPadding(dp(4), 0, dp(8), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
            setOnClickListener {
                onDismissPasteClip()
                refreshClipboard()
            }
        }
        pasteGroup.addView(pasteLabel)
        pasteGroup.addView(dismiss)
        leftContentContainer.addView(pasteGroup)
    }

    private fun renderDrawer() {
        drawerContainer.removeAllViews()
        when (drawerMode) {
            DrawerMode.EMOJI -> renderEmojiDrawer()
            DrawerMode.SYMBOLS -> drawerContainer.addView(buildCompactGrid(SYMBOLS, columns = 8, textSizeSp = 16f) { onInsertText(it) })
            DrawerMode.CLIPBOARD -> renderClipboardDrawer()
            DrawerMode.NUMPAD -> renderNumpadDrawer()
            DrawerMode.NONE -> Unit
        }
    }

    // ---------------------------------------------------------------- Emoji drawer

    private fun renderEmojiDrawer() {
        val p = palette()
        val recent = recentEmojis()
        val activeId = activeEmojiCategoryId ?: EmojiCatalog.defaultCategoryId(recent)
        activeEmojiCategoryId = activeId

        val tabRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        }
        for (cat in EmojiCatalog.categories) {
            val selected = cat.id == activeId
            val tab = TextView(context).apply {
                text = cat.icon
                gravity = Gravity.CENTER
                contentDescription = cat.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                alpha = if (selected) 1f else 0.7f
                background = if (selected) {
                    roundedRect(p.pillHighlightBg, dp(8).toFloat(), p.pillHighlightStroke, dp(1))
                } else {
                    null
                }
                layoutParams = LayoutParams(dp(44), dp(30)).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    activeEmojiCategoryId = cat.id
                    renderDrawer()
                }
            }
            tabRow.addView(tab)
        }
        val tabScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36))
            setPadding(dp(6), dp(3), dp(6), dp(3))
            addView(tabRow)
        }
        drawerContainer.addView(tabScroll)

        val activeCat = EmojiCatalog.categories.firstOrNull { it.id == activeId } ?: EmojiCatalog.categories[1]
        val emojis = if (activeCat.id == EmojiCatalog.RECENT_ID) recent else activeCat.emojis

        val header = TextView(context).apply {
            text = activeCat.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.textSecondary)
            setPadding(dp(10), 0, dp(6), dp(2))
        }
        drawerContainer.addView(header)

        val content: View = if (emojis.isEmpty()) {
            TextView(context).apply {
                text = "Emoji you use will show up here"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(p.textSecondary)
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(80))
            }
        } else {
            buildCompactGrid(emojis, columns = 8, textSizeSp = 22f) { emoji ->
                onInsertEmoji(emoji)
            }
        }
        drawerContainer.addView(wrapScrollable(content, maxHeightDp = 168))
    }

    // ---------------------------------------------------------------- 123 Number Keypad drawer

    private fun renderNumpadDrawer() {
        val grid = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding(dp(6), dp(5), dp(6), dp(3))
        }
        for (rowKeys in NumpadLayout.rows(numpadPhoneMode)) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(NUMPAD_ROW_HEIGHT_DP)).apply {
                    bottomMargin = dp(NUMPAD_ROW_GAP_DP)
                }
            }
            for (key in rowKeys) {
                row.addView(buildNumpadKey(key))
            }
            grid.addView(row)
        }
        drawerContainer.addView(grid)
    }

    private fun buildNumpadKey(key: NumpadKey): TextView {
        val p = palette()
        val isDigit = key.action == NumpadAction.TEXT && key.label.length == 1 && key.label[0].isDigit()
        return TextView(context).apply {
            text = key.label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isDigit) 22f else 19f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (key.isAccent) p.textHighlight else p.textPrimary)
            background = keyBackground(if (key.isAccent && !isDigit) p.actionKeyBg else p.keyBg, p.keyPressedBg)
            isClickable = true
            contentDescription = when (key.action) {
                NumpadAction.BACKSPACE -> "Backspace"
                NumpadAction.ENTER -> "Enter"
                NumpadAction.TEXT -> key.label
            }
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            when (key.action) {
                NumpadAction.BACKSPACE -> attachHoldToRepeat(this) { onNumpadBackspace() }
                NumpadAction.ENTER -> setOnClickListener {
                    performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    onNumpadEnter()
                }
                NumpadAction.TEXT -> {
                    setOnClickListener {
                        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        onInsertText(key.output)
                    }
                    val alt = key.longPressOutput
                    if (alt != null) {
                        setOnLongClickListener {
                            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            onInsertText(alt)
                            true
                        }
                    }
                }
            }
        }
    }

    /** Rounded keycap with a visible pressed state. */
    private fun keyBackground(normal: Int, pressed: Int): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), roundedRect(pressed, dp(10).toFloat()))
            addState(intArrayOf(), roundedRect(normal, dp(10).toFloat()))
        }

    /** Tap deletes once; holding repeats the delete until the finger lifts or leaves the key. */
    @Suppress("ClickableViewAccessibility")
    private fun attachHoldToRepeat(view: TextView, action: () -> Unit) {
        var repeating = false
        val repeater = object : Runnable {
            override fun run() {
                if (!repeating) return
                action()
                repeatHandler.postDelayed(this, NUMPAD_REPEAT_INTERVAL_MS)
            }
        }
        fun stop() {
            repeating = false
            repeatHandler.removeCallbacks(repeater)
            view.isPressed = false
        }
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    action()
                    repeating = true
                    repeatHandler.removeCallbacks(repeater)
                    repeatHandler.postDelayed(repeater, NUMPAD_REPEAT_START_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ev.x < 0 || ev.y < 0 || ev.x > v.width || ev.y > v.height) stop()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    stop()
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    stop()
                    true
                }
                else -> false
            }
        }
    }

    override fun onDetachedFromWindow() {
        repeatHandler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------- Clipboard & Edit drawer

    private fun renderClipboardDrawer() {
        val p = palette()

        val actions = listOf(
            "Select All" to ClipboardShortcut.SELECT_ALL,
            "Copy" to ClipboardShortcut.COPY,
            "Cut" to ClipboardShortcut.CUT,
            "Paste" to ClipboardShortcut.PASTE,
        )
        val actionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
            setPadding(dp(6), dp(4), dp(6), dp(2))
        }
        for ((label, action) in actions) {
            val pill = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (action == ClipboardShortcut.PASTE) p.textHighlight else p.textPrimary)
                background = if (action == ClipboardShortcut.PASTE) {
                    roundedRect(p.pillHighlightBg, dp(9).toFloat(), p.pillHighlightStroke, dp(1))
                } else {
                    roundedRect(p.keyBg, dp(9).toFloat())
                }
                layoutParams = LayoutParams(0, dp(32), 1f).apply {
                    marginEnd = dp(5)
                }
                setOnClickListener { v ->
                    val ok = onEditAction(action)
                    flashFeedback(v as TextView, label, action, ok)
                    if (action == ClipboardShortcut.PASTE) {
                        onDismissPasteClip()
                        postDelayed({ if (drawerMode == DrawerMode.CLIPBOARD) collapseDrawer() }, 450L)
                    }
                    renderMainRow()
                }
            }
            actionRow.addView(pill)
        }
        drawerContainer.addView(actionRow)

        val items = clipboardItems()
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(26))
            setPadding(dp(10), 0, dp(8), 0)
        }
        headerRow.addView(TextView(context).apply {
            text = "Clipboard history"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.textSecondary)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })
        if (items.isNotEmpty()) {
            headerRow.addView(TextView(context).apply {
                text = "Clear"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(p.textHighlight)
                setPadding(dp(10), dp(2), dp(10), dp(2))
                background = roundedRect(p.pillBg, dp(8).toFloat())
                setOnClickListener {
                    onClearClipboard()
                    renderDrawer()
                    renderMainRow()
                }
            })
        }
        drawerContainer.addView(headerRow)

        val list = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            setPadding(dp(6), dp(2), dp(6), dp(6))
        }
        if (items.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "Nothing copied yet. Copy text, then tap 📋 to paste it."
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(p.textSecondary)
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(56))
            })
        } else {
            for (clip in items) {
                list.addView(TextView(context).apply {
                    text = clip.trim().replace(Regex("\\s+"), " ")
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(p.textPrimary)
                    background = roundedRect(p.keyBg, dp(8).toFloat())
                    setPadding(dp(12), 0, dp(12), 0)
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(36)).apply {
                        bottomMargin = dp(4)
                    }
                    setOnClickListener {
                        onPasteClip(clip)
                        onDismissPasteClip()
                        collapseDrawer()
                        renderMainRow()
                    }
                })
            }
        }
        drawerContainer.addView(wrapScrollable(list, maxHeightDp = 124))
    }

    private fun flashFeedback(view: TextView, original: String, action: ClipboardShortcut, ok: Boolean) {
        view.text = when {
            !ok && action != ClipboardShortcut.PASTE -> "—"
            action == ClipboardShortcut.COPY -> "Copied ✓"
            action == ClipboardShortcut.CUT -> "Cut ✓"
            action == ClipboardShortcut.SELECT_ALL -> "Selected ✓"
            action == ClipboardShortcut.PASTE -> "Pasted ✓"
            else -> original
        }
        view.postDelayed({ view.text = original }, 700L)
    }

    // ---------------------------------------------------------------- helpers

    /** Wraps content in a vertical ScrollView capped at [maxHeightDp] so drawers stay compact. */
    private fun wrapScrollable(content: View, maxHeightDp: Int): View {
        val maxPx = dp(maxHeightDp)
        return object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.AT_MOST),
                )
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun buildCompactGrid(
        items: List<String>,
        columns: Int,
        textSizeSp: Float,
        onTap: (String) -> Unit,
    ): View {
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
                    setOnClickListener { onTap(item) }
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

    private inner class ActionButton(private val label: String) : TextView(context) {
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val iconRect = RectF()
        var monochromeIcon: Boolean = false
            set(value) {
                field = value
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            if (!monochromeIcon) {
                super.onDraw(canvas)
                return
            }
            val size = dp(18).toFloat()
            canvas.save()
            canvas.translate((width - size) / 2f, (height - size) / 2f)
            canvas.scale(size / 24f, size / 24f)
            iconPaint.color = currentTextColor
            iconPaint.strokeWidth = 1.7f
            if (label == "📋") {
                iconRect.set(5f, 4f, 19f, 21f)
                canvas.drawRoundRect(iconRect, 2f, 2f, iconPaint)
                iconRect.set(9f, 2.5f, 15f, 6f)
                canvas.drawRoundRect(iconRect, 1f, 1f, iconPaint)
                canvas.drawLine(8.5f, 11f, 15.5f, 11f, iconPaint)
                canvas.drawLine(8.5f, 15.5f, 15.5f, 15.5f, iconPaint)
            } else {
                canvas.drawCircle(12f, 12f, 9f, iconPaint)
                canvas.drawPoint(9f, 9.5f, iconPaint)
                canvas.drawPoint(15f, 9.5f, iconPaint)
                iconRect.set(7.5f, 7.5f, 16.5f, 16.5f)
                canvas.drawArc(iconRect, 25f, 130f, false, iconPaint)
            }
            canvas.restore()
        }
    }

    private fun buildActionButton(label: String, onClick: () -> Unit): TextView =
        ActionButton(label).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(dp(38), dp(34)).apply {
                marginStart = dp(4)
            }
            setOnClickListener { onClick() }
        }

    private fun styleToggleButton(btn: TextView, active: Boolean) {
        val p = palette()
        if (btn is ActionButton) {
            val original = when {
                btn === clipboardToggleBtn -> "📋"
                btn === emojiToggleBtn -> "😊"
                btn === numpadToggleBtn -> "123"
                else -> "?!#"
            }
            val icon = original == "📋" || original == "😊"
            btn.monochromeIcon = p.flat && icon
            btn.text = if (btn.monochromeIcon) "" else original
            setButtonSizing(btn, p.flat, icon)
        }
        btn.setTextColor(
            if (active) p.textHighlight else if (p.flat) p.textSecondary else p.textPrimary
        )
        btn.background = if (active) {
            if (p.flat) roundedRect(p.pillHighlightBg, dp(8).toFloat())
            else roundedRect(p.pillHighlightBg, dp(9).toFloat(), p.pillHighlightStroke, dp(1))
        } else {
            roundedRect(p.pillBg, dp(9).toFloat())
        }
    }

    private fun setButtonSizing(btn: TextView, flat: Boolean, icon: Boolean) {
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (flat) 12f else 14f)
        btn.typeface = if (flat) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
        val lp = btn.layoutParams as LayoutParams
        lp.width = dp(if (!flat) 38 else if (icon) 28 else 29)
        lp.marginStart = dp(if (flat) 1 else 4)
        btn.layoutParams = lp
    }

    private fun palette(): Palette = when (theme) {
        KeyboardTheme.NEUTRAL -> Palette(
            barBg = Color.parseColor("#1C1C1E"),
            topHairline = Color.parseColor("#3A3A3C"),
            pillBg = Color.TRANSPARENT,
            pillHighlightBg = Color.parseColor("#3A3A3C"),
            pillHighlightStroke = Color.TRANSPARENT,
            textPrimary = Color.parseColor("#F2F2F7"),
            textHighlight = Color.parseColor("#FFFFFF"),
            textSecondary = Color.parseColor("#AEAEB2"),
            badgeBg = Color.parseColor("#3A3A3C"),
            badgeText = Color.parseColor("#F2F2F7"),
            drawerBg = Color.parseColor("#1C1C1E"),
            keyBg = Color.parseColor("#2C2C2E"),
            keyPressedBg = Color.parseColor("#48484A"),
            actionKeyBg = Color.parseColor("#2C2C2E"),
            flat = true,
        )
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
            keyPressedBg = Color.parseColor("#3A4E9E"),
            actionKeyBg = Color.parseColor("#2B3B7C"),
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
            keyPressedBg = Color.parseColor("#3A4658"),
            actionKeyBg = Color.parseColor("#2C3442"),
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
        private const val NUMPAD_ROW_HEIGHT_DP = 44
        private const val NUMPAD_ROW_GAP_DP = 4
        private const val NUMPAD_REPEAT_START_DELAY_MS = 400L
        private const val NUMPAD_REPEAT_INTERVAL_MS = 55L

        private val QUICK_PUNCTUATION = listOf(",", "'", "!", "?", ".")

        private val SYMBOLS = listOf(
            "@", "#", "$", "%", "&", "-", "+", "(",
            ")", "/", ":", ";", "\"", "~", "_", "=",
            "*", "[", "]", "{", "}", "<", ">", "\\",
            "|", "^", "°", "•", "€", "£", "¥", "—"
        )
    }
}
