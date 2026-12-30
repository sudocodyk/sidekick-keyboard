package com.sudocodyk.sidekickkeyboard.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sudocodyk.sidekickkeyboard.BuildConfig
import com.sudocodyk.sidekickkeyboard.engine.KeyboardSettings
import com.sudocodyk.sidekickkeyboard.engine.KeyboardTheme
import com.sudocodyk.sidekickkeyboard.engine.TextShortcut
import com.sudocodyk.sidekickkeyboard.ime.SidekickImeService
import com.sudocodyk.sidekickkeyboard.prefs.PreferencesStore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefsStore = PreferencesStore(this)
        setContent {
            SidekickKeyboardApp(prefsStore = prefsStore)
        }
    }
}

private data class UiColors(
    val bg: Color,
    val cardBg: Color,
    val cardBorder: Color,
    val accent: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val success: Color,
)

private fun uiColorsFor(theme: KeyboardTheme): UiColors = when (theme) {
    KeyboardTheme.NEUTRAL -> UiColors(
        bg = Color(0xFF1C1C1E),
        cardBg = Color(0xFF2C2C2E),
        cardBorder = Color(0xFF3A3A3C),
        accent = Color(0xFFE5E5EA),
        onAccent = Color(0xFF1C1C1E),
        textPrimary = Color(0xFFF2F2F7),
        textSecondary = Color(0xFFAEAEB2),
        success = Color(0xFFD1D1D6),
    )
    KeyboardTheme.SIDEKICK_DISNEY -> UiColors(
        bg = Color(0xFF131B3E),
        cardBg = Color(0xFF1B2654),
        cardBorder = Color(0xFF33478F),
        accent = Color(0xFFE8C15A),
        onAccent = Color(0xFF141D42),
        textPrimary = Color(0xFFF6F0DF),
        textSecondary = Color(0xFFB8C4E5),
        success = Color(0xFF5BD18B),
    )
    KeyboardTheme.DARK_SLATE -> UiColors(
        bg = Color(0xFF12151B),
        cardBg = Color(0xFF1C1F26),
        cardBorder = Color(0xFF2E3440),
        accent = Color(0xFF5B9BFF),
        onAccent = Color(0xFF0E1420),
        textPrimary = Color(0xFFF4F6FA),
        textSecondary = Color(0xFF9AA3B5),
        success = Color(0xFF5BD18B),
    )
}

@Composable
private fun SidekickKeyboardApp(prefsStore: PreferencesStore) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var settings by remember { mutableStateOf(prefsStore.loadSettings()) }
    var personalWords by remember { mutableStateOf(prefsStore.loadPersonalWords().sortedBy { it.lowercase() }) }
    var textShortcuts by remember { mutableStateOf(prefsStore.loadTextShortcuts()) }
    var showPersonalDict by remember { mutableStateOf(false) }
    var showTextShortcuts by remember { mutableStateOf(false) }
    var isEnabled by remember { mutableStateOf(isSidekickImeEnabled(context)) }
    var isSelected by remember { mutableStateOf(isSidekickImeSelected(context)) }
    var testText by remember { mutableStateOf("") }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isEnabled = isSidekickImeEnabled(context)
                isSelected = isSidekickImeSelected(context)
                personalWords = prefsStore.loadPersonalWords().sortedBy { it.lowercase() }
                textShortcuts = prefsStore.loadTextShortcuts()
                settings = prefsStore.loadSettings()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val colors = uiColorsFor(settings.theme)
    val materialScheme = darkColorScheme(
        primary = colors.accent,
        onPrimary = colors.onAccent,
        background = colors.bg,
        surface = colors.cardBg,
        onBackground = colors.textPrimary,
        onSurface = colors.textPrimary,
    )

    fun updateSettings(newSettings: KeyboardSettings) {
        settings = newSettings
        prefsStore.saveSettings(newSettings)
    }

    MaterialTheme(colorScheme = materialScheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = colors.bg,
        ) {
            if (showPersonalDict) {
                PersonalDictionaryScreen(
                    colors = colors,
                    words = personalWords,
                    onAdd = { word ->
                        personalWords = prefsStore.addPersonalWord(word).sortedBy { it.lowercase() }
                    },
                    onRemove = { word ->
                        personalWords = prefsStore.removePersonalWord(word).sortedBy { it.lowercase() }
                    },
                    onBack = { showPersonalDict = false },
                )
            } else if (showTextShortcuts) {
                TextShortcutsScreen(
                    colors = colors,
                    shortcuts = textShortcuts,
                    onAdd = { trigger, expansion ->
                        textShortcuts = prefsStore.addTextShortcut(trigger, expansion)
                    },
                    onRemove = { trigger ->
                        textShortcuts = prefsStore.removeTextShortcut(trigger)
                    },
                    onBack = { showTextShortcuts = false },
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Header
                    Column {
                        Text(
                            text = "Sidekick QWERTY",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent,
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} · Tuned for Titan 2 Elite",
                            fontSize = 13.sp,
                            color = colors.textSecondary,
                        )
                    }

                    // Setup Card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Quick Setup",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                            )

                            SetupStepRow(
                                stepNumber = "1",
                                title = "Enable Sidekick QWERTY",
                                subtitle = if (isEnabled) "Enabled in Android Keyboard Settings" else "Turn on in On-screen / Physical Keyboard Settings",
                                done = isEnabled,
                                buttonLabel = if (isEnabled) "Settings" else "Enable",
                                colors = colors,
                                onClick = {
                                    context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                                },
                            )

                            HorizontalDivider(color = colors.cardBorder.copy(alpha = 0.6f))

                            SetupStepRow(
                                stepNumber = "2",
                                title = "Switch to Sidekick QWERTY",
                                subtitle = if (isSelected) "Active as your current keyboard" else "Pick Sidekick QWERTY from the keyboard switcher",
                                done = isSelected,
                                buttonLabel = if (isSelected) "Active" else "Switch",
                                colors = colors,
                                onClick = {
                                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                                    imm.showInputMethodPicker()
                                },
                            )
                        }
                    }

                    // Live Test Box
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Live Test Box",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                )
                                if (testText.isNotEmpty()) {
                                    TextButton(onClick = { testText = "" }) {
                                        Text("Clear", color = colors.accent, fontSize = 13.sp)
                                    }
                                }
                            }
                            Text(
                                text = "Try typing: im at epcot teh qwerrty works  (double-space for period, Backspace to undo!)",
                                fontSize = 12.sp,
                                color = colors.textSecondary,
                            )
                            OutlinedTextField(
                                value = testText,
                                onValueChange = { testText = it },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 2,
                                maxLines = 4,
                                placeholder = {
                                    Text(
                                        text = "Tap here and type on your Titan QWERTY...",
                                        color = colors.textSecondary.copy(alpha = 0.7f),
                                        fontSize = 14.sp,
                                    )
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = colors.cardBorder,
                                    focusedTextColor = colors.textPrimary,
                                    unfocusedTextColor = colors.textPrimary,
                                    cursorColor = colors.accent,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            )
                        }
                    }

                    // Typing Settings Card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Typing & Autocorrect",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                            )
                            Spacer(Modifier.height(4.dp))

                            SettingToggleRow(
                                title = "Double-space for period",
                                subtitle = "Tap Space twice quickly to insert \". \"",
                                checked = settings.doubleSpacePeriod,
                                colors = colors,
                                onCheckedChange = { updateSettings(settings.copy(doubleSpacePeriod = it)) },
                            )
                            SettingToggleRow(
                                title = "Autocorrect on space",
                                subtitle = "Automatically fix typos when pressing Space or punctuation",
                                checked = settings.autocorrectOnSpace,
                                colors = colors,
                                onCheckedChange = { updateSettings(settings.copy(autocorrectOnSpace = it)) },
                            )
                            SettingToggleRow(
                                title = "Auto-capitalize",
                                subtitle = "Capitalize start of sentences and standalone \"I\"",
                                checked = settings.autoCapitalize,
                                colors = colors,
                                onCheckedChange = { updateSettings(settings.copy(autoCapitalize = it)) },
                            )
                            SettingToggleRow(
                                title = "Smart contractions",
                                subtitle = "Auto-fix im → I'm, dont → don't, thats → that's",
                                checked = settings.smartContractions,
                                colors = colors,
                                onCheckedChange = { updateSettings(settings.copy(smartContractions = it)) },
                            )
                        }
                    }

                    // Theme Selector Card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Bar Theme",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                KeyboardTheme.entries.forEach { option ->
                                    val selected = settings.theme == option
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { updateSettings(settings.copy(theme = option)) },
                                        color = if (selected) colors.accent.copy(alpha = 0.18f) else colors.bg,
                                        border = BorderStroke(
                                            width = if (selected) 1.5.dp else 1.dp,
                                            color = if (selected) colors.accent else colors.cardBorder,
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = option.displayName,
                                                fontSize = 14.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) colors.accent else colors.textPrimary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Personal Dictionary Card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showPersonalDict = true },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Personal Dictionary",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                )
                                Text(
                                    text = "${personalWords.size} learned words · 3x typed or Backspace undo adds words",
                                    fontSize = 12.sp,
                                    color = colors.textSecondary,
                                )
                            }
                            Text(
                                text = "Manage ›",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent,
                            )
                        }
                    }

                    // Text Shortcuts Card
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showTextShortcuts = true },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Text Shortcuts",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                )
                                val preview = textShortcuts.firstOrNull()?.let { "${it.trigger} → ${it.expansion}" } ?: "Add custom expansions"
                                Text(
                                    text = "${textShortcuts.size} shortcuts · $preview",
                                    fontSize = 12.sp,
                                    color = colors.textSecondary,
                                )
                            }
                            Text(
                                text = "Manage ›",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent,
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun SetupStepRow(
    stepNumber: String,
    title: String,
    subtitle: String,
    done: Boolean,
    buttonLabel: String,
    colors: UiColors,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (done) colors.success else colors.accent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (done) "✓" else stepNumber,
                color = colors.onAccent,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = colors.textSecondary,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (done) {
            OutlinedButton(
                onClick = onClick,
                border = BorderStroke(1.dp, colors.cardBorder),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(buttonLabel, color = colors.textPrimary, fontSize = 13.sp)
            }
        } else {
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(buttonLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    colors: UiColors,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = colors.textSecondary,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
            ),
        )
    }
}

@Composable
private fun PersonalDictionaryScreen(
    colors: UiColors,
    words: List<String>,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onBack: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Personal Dictionary",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = colors.accent,
            )
            TextButton(onClick = onBack) {
                Text("Done", color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Add a word (e.g. sudocodyk)", color = colors.textSecondary) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.cardBorder,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent,
                ),
                shape = RoundedCornerShape(10.dp),
            )
            Button(
                onClick = {
                    val clean = draft.trim()
                    if (clean.isNotEmpty()) {
                        onAdd(clean)
                        draft = ""
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Add", fontWeight = FontWeight.Bold)
            }
        }

        if (words.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No personal words yet.\nAdd words above or press Backspace after an autocorrect to teach Sidekick QWERTY.",
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(words, key = { it }) { word ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(word, color = colors.textPrimary, fontSize = 15.sp)
                            TextButton(onClick = { onRemove(word) }) {
                                Text("Remove", color = Color(0xFFFF7A7A), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextShortcutsScreen(
    colors: UiColors,
    shortcuts: List<TextShortcut>,
    onAdd: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onBack: () -> Unit,
) {
    var triggerInput by remember { mutableStateOf("") }
    var expansionInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onBack,
                border = BorderStroke(1.dp, colors.accent),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accent),
            ) {
                Text("← Back")
            }
            Text(
                text = "Text Shortcuts",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = colors.accent,
            )
        }

        Text(
            text = "Type a shortcut and press Space to expand it. Press Backspace right after to undo.",
            fontSize = 13.sp,
            color = colors.textSecondary,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = triggerInput,
                onValueChange = { triggerInput = it },
                placeholder = { Text("omw", color = colors.textSecondary) },
                singleLine = true,
                modifier = Modifier.weight(0.38f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.cardBorder,
                ),
            )
            OutlinedTextField(
                value = expansionInput,
                onValueChange = { expansionInput = it },
                placeholder = { Text("On my way!", color = colors.textSecondary) },
                singleLine = true,
                modifier = Modifier.weight(0.62f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.cardBorder,
                ),
            )
        }

        Button(
            onClick = {
                val trig = triggerInput.trim()
                val exp = expansionInput.trim()
                if (trig.isNotEmpty() && exp.isNotEmpty()) {
                    onAdd(trig, exp)
                    triggerInput = ""
                    expansionInput = ""
                }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
            ),
        ) {
            Text("Add Shortcut", fontWeight = FontWeight.Bold)
        }

        if (shortcuts.isEmpty()) {
            Text(
                text = "No shortcuts yet. Add one above (e.g. omw → On my way!).",
                fontSize = 13.sp,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 12.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(shortcuts, key = { it.trigger }) { shortcut ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.cardBg),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = shortcut.trigger,
                                    color = colors.accent,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = shortcut.expansion,
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                )
                            }
                            TextButton(onClick = { onRemove(shortcut.trigger) }) {
                                Text("Remove", color = Color(0xFFFF7A7A), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun isSidekickImeEnabled(context: Context): Boolean {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    val expectedPackage = context.packageName
    return imm.enabledInputMethodList.any { it.packageName == expectedPackage }
}

private fun isSidekickImeSelected(context: Context): Boolean {
    val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        ?: return false
    val expected = ComponentName(context, SidekickImeService::class.java).flattenToShortString()
    val expectedFull = ComponentName(context, SidekickImeService::class.java).flattenToString()
    return current == expected || current == expectedFull
}
