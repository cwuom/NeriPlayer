package moe.ouom.neriplayer.data.sync.store

import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.common.logging.NPLogger

/** 安卓的 SharedPreferences 换成一个文件，每次修改整份替换 */
class FilePreferences(private val file: File) : SharedPreferences {
    private val lock = Any()
    private var values: Map<String, JsonElement> = load()

    private fun load(): Map<String, JsonElement> {
        if (!file.isFile) return emptyMap()
        return try {
            Json.decodeFromString(serializer, String(file.readBytes(), Charsets.UTF_8))
        } catch (error: Exception) {
            NPLogger.w("FilePreferences", "Preferences are unreadable, starting over", error)
            emptyMap()
        }
    }

    override val all: Map<String, Any?> get() = synchronized(lock) { values }

    override fun contains(key: String): Boolean = key in all

    override fun getBoolean(key: String, fallback: Boolean): Boolean =
        synchronized(lock) { (values[key] as? JsonPrimitive)?.booleanOrNull } ?: fallback

    override fun getStringSet(key: String, fallback: Set<String>?): Set<String>? =
        synchronized(lock) { values[key] as? JsonArray }?.mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.contentOrNull } ?: fallback

    override fun edit(): SharedPreferences.Editor = Editor()

    private inner class Editor : SharedPreferences.Editor {
        private val changes = mutableListOf<(MutableMap<String, JsonElement>) -> Unit>()

        private fun change(step: (MutableMap<String, JsonElement>) -> Unit): SharedPreferences.Editor = this.also { changes += step }

        override fun putBoolean(key: String, value: Boolean) = change { it[key] = JsonPrimitive(value) }
        override fun putStringSet(key: String, values: Set<String>?) =
            if (values == null) remove(key) else JsonArray(values.map(::JsonPrimitive)).let { list -> change { it[key] = list } }
        override fun remove(key: String) = change { it.remove(key) }
        override fun clear() = change { it.clear() }

        override fun commit(): Boolean = synchronized(lock) {
            val next = values.toMutableMap()
            changes.forEach { it(next) }
            if (next == values) return@synchronized true
            try {
                file.replaceText(Json.encodeToString(serializer, next))
            } catch (error: IOException) {
                NPLogger.w("FilePreferences", "Preferences were not saved", error)
                return@synchronized false
            }
            values = next
            true
        }

        override fun apply() {
            commit()
        }
    }

    private companion object {
        val serializer = MapSerializer(String.serializer(), JsonElement.serializer())
    }
}
