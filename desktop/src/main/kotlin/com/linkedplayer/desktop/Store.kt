package com.linkedplayer.desktop

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File

/** Where the app keeps its data: %APPDATA%\Linked Player (or ~/.linkedplayer elsewhere). */
object Files {
    val dir: File by lazy {
        val base = System.getenv("APPDATA")?.let { File(it, "Linked Player") } ?: File(System.getProperty("user.home"), ".linkedplayer")
        base.apply { mkdirs() }
    }
    val cacheDir: File by lazy {
        val base = System.getenv("LOCALAPPDATA")?.let { File(it, "Linked Player") } ?: File(dir, "cache")
        base.apply { mkdirs() }
    }

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun file(name: String) = File(dir, name)

    fun <T> save(value: T, serializer: KSerializer<T>, name: String) {
        runCatching {
            val f = file(name)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(json.encodeToString(serializer, value))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun <T> load(serializer: KSerializer<T>, name: String): T? = runCatching {
        val f = file(name)
        if (!f.exists()) null else json.decodeFromString(serializer, f.readText())
    }.getOrNull()
}

/** Small settings (like the phones' SharedPreferences / UserDefaults), saved as one JSON file. */
object Prefs {
    private val values: MutableMap<String, JsonElement> =
        (Files.load(JsonObject.serializer(), "settings.json") ?: JsonObject(emptyMap())).toMutableMap()

    @Synchronized private fun save() = Files.save(JsonObject(values.toMap()), JsonObject.serializer(), "settings.json")

    fun string(key: String): String? = runCatching { values[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
    fun bool(key: String, default: Boolean) = runCatching { values[key]?.jsonPrimitive?.booleanOrNull }.getOrNull() ?: default
    fun long(key: String, default: Long) = runCatching { values[key]?.jsonPrimitive?.longOrNull }.getOrNull() ?: default
    fun double(key: String, default: Double) = runCatching { values[key]?.jsonPrimitive?.doubleOrNull }.getOrNull() ?: default

    @Synchronized fun set(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = JsonPrimitive(value); save() }
    @Synchronized fun set(key: String, value: Boolean) { values[key] = JsonPrimitive(value); save() }
    @Synchronized fun set(key: String, value: Long) { values[key] = JsonPrimitive(value); save() }
    @Synchronized fun set(key: String, value: Double) { values[key] = JsonPrimitive(value); save() }
    @Synchronized fun remove(key: String) { values.remove(key); save() }
}
