package moe.ouom.neriplayer.core.startup.logging

import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.common.logging.NPLogger

private const val TAG = "Settings"
private val optionName = Regex("[A-Za-z_]{1,24}")

/** 设置分散在上百处写入，对比前后快照才能一处覆盖：先留完整现状，之后只记变化 */
internal suspend fun logSettings(settings: Flow<Preferences>) {
    var previous: Map<String, String>? = null
    settings.collect { preferences ->
        val current = preferences.asMap().entries.associate { (key, value) -> key.name to describeSetting(value) }
        val last = previous
        if (last == null) {
            NPLogger.i(TAG, "Saved settings: ${current.toSortedMap()}")
        } else {
            (last.keys + current.keys).filter { last[it] != current[it] }.sorted().forEach { key ->
                NPLogger.i(TAG, "Setting changed: $key: ${last[key] ?: "default"} -> ${current[key] ?: "default"}")
            }
        }
        previous = current
    }
}

/** 字符串里可能是代理地址、目录或整段 JSON，只有像枚举名的才记原值 */
internal fun describeSetting(value: Any): String = when (value) {
    is Boolean, is Number -> value.toString()
    is String -> if (optionName.matches(value)) value else "text(${value.length}, #${Integer.toHexString(value.hashCode())})"
    is Collection<*> -> "set(${value.size})"
    else -> value.javaClass.simpleName
}
