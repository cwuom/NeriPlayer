package moe.ouom.neriplayer.core.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

internal val Context.appUpdateStateDataStore by preferencesDataStore(
    name = "app_update_state",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

/** 检查时间和跳过的版本只属于本机，不进配置导出 */
internal interface AppUpdateMemory {
    suspend fun lastAutomaticCheckAt(): Long

    suspend fun setLastAutomaticCheckAt(timestamp: Long)

    suspend fun skippedBuildUuid(): String?

    suspend fun setSkippedBuildUuid(buildUuid: String?)

    /** 启动时只主动提议一次 GitHub 代理，之后只在更新页提示 */
    suspend fun isGitHubProxyOffered(): Boolean

    suspend fun setGitHubProxyOffered()
}

internal class AppUpdateStateStore(private val dataStore: DataStore<Preferences>) : AppUpdateMemory {
    constructor(context: Context) : this(context.applicationContext.appUpdateStateDataStore)

    private val lastCheckKey = longPreferencesKey("last_automatic_check_at")
    private val skippedKey = stringPreferencesKey("skipped_build_uuid")
    private val proxyOfferedKey = booleanPreferencesKey("github_proxy_offered")

    override suspend fun lastAutomaticCheckAt(): Long = dataStore.data.first()[lastCheckKey] ?: 0L

    override suspend fun setLastAutomaticCheckAt(timestamp: Long) {
        dataStore.edit { it[lastCheckKey] = timestamp }
    }

    override suspend fun skippedBuildUuid(): String? = dataStore.data.first()[skippedKey]

    override suspend fun setSkippedBuildUuid(buildUuid: String?) {
        dataStore.edit { preferences ->
            if (buildUuid == null) preferences.remove(skippedKey) else preferences[skippedKey] = buildUuid
        }
    }

    override suspend fun isGitHubProxyOffered(): Boolean = dataStore.data.first()[proxyOfferedKey] == true

    override suspend fun setGitHubProxyOffered() {
        dataStore.edit { it[proxyOfferedKey] = true }
    }
}
