package com.linkedplayer.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File

/**
 * The bits of libmpv's C API the player uses (https://mpv.io/manual/master/#embedding-into-other-programs-libmpv).
 * libmpv-2.dll ships with the app (CI puts it in the installer's resources); mpv decodes every
 * format, plays gaplessly, and talks to Windows' audio through WASAPI, shared or exclusive.
 */
interface MpvLib : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(h: Pointer): Int
    fun mpv_set_option_string(h: Pointer, name: String, data: String): Int
    fun mpv_set_property_string(h: Pointer, name: String, data: String): Int
    fun mpv_get_property_string(h: Pointer, name: String): Pointer?
    fun mpv_free(p: Pointer)
    fun mpv_command(h: Pointer, args: Array<String?>): Int
    fun mpv_observe_property(h: Pointer, userdata: Long, name: String, format: Int): Int
    fun mpv_wait_event(h: Pointer, timeout: Double): Pointer
    fun mpv_wakeup(h: Pointer)
    fun mpv_error_string(error: Int): String?

    companion object {
        const val FORMAT_STRING = 1
        const val FORMAT_FLAG = 3
        const val FORMAT_INT64 = 4
        const val FORMAT_DOUBLE = 5

        const val EVENT_NONE = 0
        const val EVENT_SHUTDOWN = 1
        const val EVENT_START_FILE = 6
        const val EVENT_END_FILE = 7
        const val EVENT_FILE_LOADED = 8
        const val EVENT_AUDIO_RECONFIG = 18
        const val EVENT_PROPERTY_CHANGE = 22

        const val END_EOF = 0
        const val END_STOP = 2
        const val END_ERROR = 4

        /** Loads libmpv-2.dll: from the installed app's resources folder, else wherever Windows finds it. */
        fun load(): MpvLib? {
            val dirs = listOfNotNull(
                System.getProperty("compose.application.resources.dir"),
                File("resources/windows").absolutePath,
                File("desktop/resources/windows").absolutePath,
            )
            val existing = System.getProperty("jna.library.path").orEmpty()
            System.setProperty("jna.library.path", (dirs + existing).filter { it.isNotBlank() }.joinToString(File.pathSeparator))
            val options = mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")
            for (name in listOf("libmpv-2", "mpv-2", "mpv")) {
                runCatching { return Native.load(name, MpvLib::class.java, options) }
            }
            return null
        }
    }
}

/** One libmpv player, with plain helpers. All calls are thread-safe on mpv's side. */
class Mpv(private val lib: MpvLib, val handle: Pointer) {
    fun option(name: String, value: String) = lib.mpv_set_option_string(handle, name, value)
    fun initialize(): Int = lib.mpv_initialize(handle)
    fun set(name: String, value: String) = lib.mpv_set_property_string(handle, name, value)
    fun command(vararg args: String): Int = lib.mpv_command(handle, arrayOf(*args, null))

    fun get(name: String): String? {
        val p = lib.mpv_get_property_string(handle, name) ?: return null
        return try { p.getString(0, "UTF-8") } finally { lib.mpv_free(p) }
    }

    fun getDouble(name: String): Double? = get(name)?.toDoubleOrNull()
    fun observe(name: String, format: Int, id: Long) = lib.mpv_observe_property(handle, id, name, format)
    fun waitEvent(timeout: Double): Pointer = lib.mpv_wait_event(handle, timeout)
    fun wakeup() = lib.mpv_wakeup(handle)

    /** The event's fields (struct mpv_event: int event_id, int error, uint64 reply_userdata, void* data). */
    class Event(val id: Int, val error: Int, val userdata: Long, val data: Pointer?)

    fun read(p: Pointer) = Event(p.getInt(0), p.getInt(4), p.getLong(8), p.getPointer(16))

    companion object {
        fun create(): Mpv? {
            val lib = MpvLib.load() ?: return null
            val h = lib.mpv_create() ?: return null
            return Mpv(lib, h)
        }
    }
}
