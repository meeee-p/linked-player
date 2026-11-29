package com.linkedplayer.desktop

import com.sun.jna.Platform
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The keyboard's media keys (play/pause, next, previous, stop), wherever the focus is. Registered
 * as Windows hotkeys on a thread of their own. If another app has taken a key already (some
 * players do), that key keeps going to that app.
 */
object MediaKeys {
    private const val VK_MEDIA_NEXT = 0xB0
    private const val VK_MEDIA_PREV = 0xB1
    private const val VK_MEDIA_STOP = 0xB2
    private const val VK_MEDIA_PLAY_PAUSE = 0xB3
    private const val MOD_NOREPEAT = 0x4000

    fun start() {
        if (!Platform.isWindows()) return
        Thread({
            runCatching {
                val u = User32.INSTANCE
                val keys = mapOf(1 to VK_MEDIA_PLAY_PAUSE, 2 to VK_MEDIA_NEXT, 3 to VK_MEDIA_PREV, 4 to VK_MEDIA_STOP)
                for ((id, vk) in keys) u.RegisterHotKey(null, id, MOD_NOREPEAT, vk)
                val msg = WinUser.MSG()
                while (u.GetMessage(msg, null, 0, 0) > 0) {
                    if (msg.message == WinUser.WM_HOTKEY) {
                        val id = msg.wParam.toInt()
                        appScope.launch(Dispatchers.Main) {
                            when (id) {
                                1 -> Player.toggle()
                                2 -> Player.next()
                                3 -> Player.previous()
                                4 -> Player.pause()
                            }
                        }
                    }
                }
            }
        }, "media-keys").apply { isDaemon = true }.start()
    }
}
