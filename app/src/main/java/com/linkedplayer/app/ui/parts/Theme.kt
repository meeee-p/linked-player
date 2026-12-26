package com.linkedplayer.app.ui.parts

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import com.linkedplayer.app.NowPlayingWidget
import com.linkedplayer.app.library.ThemeMode

/** Accent colors to pick from in Settings → Appearance. Purple is the app icon's, and the default. */
enum class AccentChoice(val label: String, private val argb: Long) {
    Red("Red", 0xFFFA2D48),
    Pink("Pink", 0xFFFF375F),
    Orange("Orange", 0xFFFF9F0A),
    Green("Green", 0xFF30D158),
    Teal("Teal", 0xFF30B0C7),
    Blue("Blue", 0xFF0A84FF),
    Indigo("Indigo", 0xFF5E5CE6),
    Purple("Purple (app icon)", 0xFFAF52DE);

    val color: Color get() = Color(argb)

    companion object {
        /** Until one is picked (the same on every platform). */
        val Default = Purple
    }
}

/** The chosen accent color, used for buttons, links, highlights and the theme's primary color. */
object Accent {
    var choice by mutableStateOf(AccentChoice.Default)
        private set

    /** Call before the first screen is drawn, so it doesn't flash the default color. */
    fun load(context: Context) {
        choice = saved(context)
    }

    /** The saved choice (also read by the home-screen widget, outside Compose). */
    fun saved(context: Context): AccentChoice {
        val name = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("accent", null)
        return AccentChoice.entries.firstOrNull { it.name == name } ?: AccentChoice.Default
    }

    fun set(context: Context, value: AccentChoice) {
        choice = value
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit { putString("accent", value.name) }
        NowPlayingWidget.refresh(context) // its Shuffle button uses the accent too
    }
}

/** The accent color (reading it in a screen redraws that screen when the color changes). */
internal val AccentColor: Color get() = Accent.choice.color

@Composable
fun AppTheme(themeMode: ThemeMode = ThemeMode.System, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    // The accent as text and icons: moved a little lighter (dark theme) or darker (light theme) when
    // it's too faint to read on the cards, like Apple's own "increased contrast" colors.
    val accent = AccentColor
    val primary = remember(accent, dark) { opaque(GlassColors.legible(accent.rgb(), if (dark) 0x1C1C1E else 0xF2F2F7)) }
    val scheme = if (dark) {
        darkColorScheme(
            primary = primary, onPrimary = Color.White,
            background = Color.Black, onBackground = Color.White,
            surface = Color.Black, onSurface = Color.White,
            surfaceVariant = Color(0xFF1C1C1E), onSurfaceVariant = Color(0xFF8E8E93),
            // Chosen segments and pop-up messages in gray (Android's defaults are purple).
            secondaryContainer = Color(0xFF48484A), onSecondaryContainer = Color.White,
            inverseSurface = Color(0xFFE5E5EA), inverseOnSurface = Color.Black,
            inversePrimary = remember(accent) { opaque(GlassColors.legible(accent.rgb(), 0xE5E5EA)) }, // "Undo" on a message
            surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0E0E0F),
            surfaceContainer = Color(0xFF161618), surfaceContainerHigh = Color(0xFF1C1C1E),
            surfaceContainerHighest = Color(0xFF2C2C2E),
            outlineVariant = Color(0xFF38383A),
        )
    } else {
        lightColorScheme(
            primary = primary, onPrimary = Color.White,
            background = Color.White, onBackground = Color.Black,
            surface = Color.White, onSurface = Color.Black,
            surfaceVariant = Color(0xFFF2F2F7), onSurfaceVariant = Color(0xFF8E8E93),
            secondaryContainer = Color(0xFFE5E5EA), onSecondaryContainer = Color.Black,
            inverseSurface = Color(0xFF2C2C2E), inverseOnSurface = Color.White,
            inversePrimary = remember(accent) { opaque(GlassColors.legible(accent.rgb(), 0x2C2C2E)) },
            surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFAFAFA),
            surfaceContainer = Color(0xFFF7F7F7), surfaceContainerHigh = Color.White,
            surfaceContainerHighest = Color(0xFFF2F2F7),
            outlineVariant = Color(0xFFE5E5EA),
        )
    }
    CompositionLocalProvider(LocalBlurOn provides rememberBlurOn()) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

internal val Secondary @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
