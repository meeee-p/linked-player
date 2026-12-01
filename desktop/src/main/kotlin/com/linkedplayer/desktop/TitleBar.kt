package com.linkedplayer.desktop

import androidx.compose.ui.graphics.Color
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.ptr.IntByReference

/**
 * Colors Windows' own title bar like the app (its background, text and light/dark), so the
 * window looks like one piece. Windows still draws it, so dragging, double-click to maximize,
 * snapping and resizing all work as usual. The colors need Windows 11; Windows 10 gets the
 * dark or light bar only.
 */
object TitleBar {
    private interface Dwm : Library {
        fun DwmSetWindowAttribute(hwnd: WinDef.HWND, attribute: Int, value: IntByReference, size: Int): Int
    }

    private const val USE_DARK_MODE_OLD = 19
    private const val USE_DARK_MODE = 20
    private const val BORDER_COLOR = 34
    private const val CAPTION_COLOR = 35
    private const val TEXT_COLOR = 36

    private val dwm: Dwm? by lazy {
        if (!System.getProperty("os.name", "").startsWith("Windows")) null
        else runCatching { Native.load("dwmapi", Dwm::class.java) }.getOrNull()
    }

    /** Returns false if the window isn't on screen yet (try again shortly). */
    fun apply(window: java.awt.Window, background: Color, text: Color, border: Color, dark: Boolean): Boolean {
        val d = dwm ?: return true
        if (!window.isDisplayable) return false
        val hwnd = runCatching { WinDef.HWND(Native.getWindowPointer(window)) }.getOrNull() ?: return false
        fun set(attribute: Int, value: Int) = runCatching { d.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), 4) }
        set(USE_DARK_MODE, if (dark) 1 else 0)
        set(USE_DARK_MODE_OLD, if (dark) 1 else 0)
        set(CAPTION_COLOR, colorRef(background))
        set(TEXT_COLOR, colorRef(text))
        set(BORDER_COLOR, colorRef(border))
        return true
    }

    /** Windows' COLORREF: 0x00BBGGRR. */
    private fun colorRef(c: Color): Int {
        val r = (c.red * 255).toInt(); val g = (c.green * 255).toInt(); val b = (c.blue * 255).toInt()
        return (b shl 16) or (g shl 8) or r
    }
}
