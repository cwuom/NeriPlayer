package moe.ouom.neriplayer.data.listentogether

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.listentogether.profile.buildDefaultListenTogetherNickname
import moe.ouom.neriplayer.listentogether.profile.buildListenTogetherUserUuid
import moe.ouom.neriplayer.api.ltw.http.LISTEN_TOGETHER_SERVER_UNCONFIRMED_REASON
import moe.ouom.neriplayer.api.ltw.http.configuredListenTogetherBaseUrlOrNull
import moe.ouom.neriplayer.api.ltw.http.isDefaultListenTogetherBaseUrl
import moe.ouom.neriplayer.listentogether.profile.sanitizeListenTogetherNicknameOrNull
import moe.ouom.neriplayer.data.model.config.ListenTogetherConfigSnapshot

// 文件损坏时回到默认昵称，否则一起听会一直打不开；
// 读不出房主以前关没关这两项权限，先当作关着，由房主自己再打开；
// 原来用的可能是自建服务器，用户确认前不能把身份和歌单发给默认服务器
internal val listenTogetherCorruptionHandler = ReplaceFileCorruptionHandler {
    preferencesOf(
        ListenTogetherPreferenceKeys.ALLOW_MEMBER_CONTROL to false,
        ListenTogetherPreferenceKeys.SHARE_AUDIO_LINKS to false,
        ListenTogetherPreferenceKeys.SERVER_UNCONFIRMED to true
    )
}

internal val Context.listenTogetherDataStore by preferencesDataStore(
    name = "listen_together_prefs",
    corruptionHandler = listenTogetherCorruptionHandler
)

object ListenTogetherPreferenceKeys {
    val WORKER_BASE_URL = stringPreferencesKey("listen_together_worker_base_url")
    val WORKER_BASE_URL_INPUT = stringPreferencesKey("listen_together_worker_base_url_input")
    val LAST_USER_ID = stringPreferencesKey("listen_together_last_user_id")
    val LAST_USER_UUID = stringPreferencesKey("listen_together_last_user_uuid")
    val LAST_NICKNAME = stringPreferencesKey("listen_together_last_nickname")
    val ALLOW_MEMBER_CONTROL = booleanPreferencesKey("listen_together_allow_member_control")
    val AUTO_PAUSE_ON_MEMBER_CHANGE = booleanPreferencesKey("listen_together_auto_pause_on_member_change")
    val SHARE_AUDIO_LINKS = booleanPreferencesKey("listen_together_share_audio_links")
    val SERVER_UNCONFIRMED = booleanPreferencesKey("listen_together_server_unconfirmed")
}

class ListenTogetherPreferences(private val context: Context) {
    val workerBaseUrlFlow: Flow<String> =
        context.listenTogetherDataStore.data.map { prefs ->
            customWorkerBaseUrl(prefs[ListenTogetherPreferenceKeys.WORKER_BASE_URL])
        }

    val workerBaseUrlInputFlow: Flow<String> =
        context.listenTogetherDataStore.data.map { prefs ->
            prefs.trimmed(ListenTogetherPreferenceKeys.WORKER_BASE_URL_INPUT).ifBlank {
                customWorkerBaseUrl(prefs[ListenTogetherPreferenceKeys.WORKER_BASE_URL])
            }
        }

    val userUuidFlow: Flow<String> =
        context.listenTogetherDataStore.data.map { prefs ->
            prefs.trimmed(ListenTogetherPreferenceKeys.LAST_USER_UUID)
        }

    val nicknameFlow: Flow<String> =
        context.listenTogetherDataStore.data.map { prefs ->
            sanitizeListenTogetherNicknameOrNull(prefs[ListenTogetherPreferenceKeys.LAST_NICKNAME])
                ?: sanitizeListenTogetherNicknameOrNull(prefs[ListenTogetherPreferenceKeys.LAST_USER_ID])
                .orEmpty()
        }

    /** 所有设置一次读出，不会一部分是初始值、一部分是保存过的值 */
    val snapshotFlow: Flow<ListenTogetherConfigSnapshot> =
        context.listenTogetherDataStore.data.map { it.toConfigSnapshot() }

    /** 创建或加入房间前调用；[addresses] 里没有明确的服务器地址时，要连的就是默认服务器 */
    suspend fun requireConfirmedServer(vararg addresses: String?) {
        if (addresses.any { configuredListenTogetherBaseUrlOrNull(it) != null }) return
        check(!context.listenTogetherDataStore.data.first().serverUnconfirmed()) { LISTEN_TOGETHER_SERVER_UNCONFIRMED_REASON }
    }

    /** 用户在服务器设置里点了保存，地址和确认标记一次写完，不会只存下一半 */
    suspend fun saveConfirmedServer(value: String) {
        context.listenTogetherDataStore.edit { prefs ->
            prefs.putOrRemove(ListenTogetherPreferenceKeys.WORKER_BASE_URL, customWorkerBaseUrl(value))
            prefs.putServerInput(value)
            prefs.remove(ListenTogetherPreferenceKeys.SERVER_UNCONFIRMED)
        }
    }

    suspend fun setWorkerBaseUrl(value: String) {
        context.listenTogetherDataStore.edit { prefs ->
            prefs.keepCustomServerAsInput()
            prefs.putOrRemove(ListenTogetherPreferenceKeys.WORKER_BASE_URL, customWorkerBaseUrl(value))
        }
    }

    suspend fun setWorkerBaseUrlInput(value: String) {
        context.listenTogetherDataStore.edit { prefs -> prefs.putServerInput(value) }
    }

    suspend fun setNickname(value: String) {
        context.listenTogetherDataStore.edit { prefs ->
            val normalized = value.trim()
            if (normalized.isBlank()) {
                prefs.remove(ListenTogetherPreferenceKeys.LAST_NICKNAME)
            } else {
                prefs[ListenTogetherPreferenceKeys.LAST_NICKNAME] = normalized
            }
        }
    }

    suspend fun setUserUuid(value: String) {
        context.listenTogetherDataStore.edit { prefs ->
            val normalized = value.trim()
            if (normalized.isBlank()) {
                prefs.remove(ListenTogetherPreferenceKeys.LAST_USER_UUID)
            } else {
                prefs[ListenTogetherPreferenceKeys.LAST_USER_UUID] = normalized
            }
        }
    }

    suspend fun getOrCreateUserUuid(): String {
        var resolvedUserUuid = ""
        context.listenTogetherDataStore.edit { prefs ->
            resolvedUserUuid = prefs.trimmed(ListenTogetherPreferenceKeys.LAST_USER_UUID)
                .ifBlank(::buildListenTogetherUserUuid)
            prefs[ListenTogetherPreferenceKeys.LAST_USER_UUID] = resolvedUserUuid
        }
        return resolvedUserUuid
    }

    suspend fun resetUserUuid(): String {
        val nextUserUuid = buildListenTogetherUserUuid()
        context.listenTogetherDataStore.edit { prefs ->
            prefs[ListenTogetherPreferenceKeys.LAST_USER_UUID] = nextUserUuid
        }
        return nextUserUuid
    }

    suspend fun getOrCreateNickname(): String {
        var resolvedNickname = ""
        context.listenTogetherDataStore.edit { prefs ->
            resolvedNickname = prefs.storedNickname().ifBlank(::buildDefaultListenTogetherNickname)
            prefs[ListenTogetherPreferenceKeys.LAST_NICKNAME] = resolvedNickname
        }
        return resolvedNickname
    }

    suspend fun setAllowMemberControl(value: Boolean) {
        context.listenTogetherDataStore.edit { prefs ->
            prefs[ListenTogetherPreferenceKeys.ALLOW_MEMBER_CONTROL] = value
        }
    }

    suspend fun setAutoPauseOnMemberChange(value: Boolean) {
        context.listenTogetherDataStore.edit { prefs ->
            prefs[ListenTogetherPreferenceKeys.AUTO_PAUSE_ON_MEMBER_CHANGE] = value
        }
    }

    suspend fun setShareAudioLinks(value: Boolean) {
        context.listenTogetherDataStore.edit { prefs ->
            prefs[ListenTogetherPreferenceKeys.SHARE_AUDIO_LINKS] = value
        }
    }

    suspend fun snapshot(): ListenTogetherConfigSnapshot {
        return context.listenTogetherDataStore.data.first().toConfigSnapshot()
    }

    suspend fun restore(snapshot: ListenTogetherConfigSnapshot) {
        context.listenTogetherDataStore.edit { prefs -> prefs.restoreFrom(snapshot) }
    }
}

private fun customWorkerBaseUrl(value: String?): String =
    configuredListenTogetherBaseUrlOrNull(value)
        .takeUnless { isDefaultListenTogetherBaseUrl(it) }
        .orEmpty()

private fun namesDefaultServer(input: String): Boolean =
    configuredListenTogetherBaseUrlOrNull(input)?.let(::isDefaultListenTogetherBaseUrl) == true

private fun restorableWorkerBaseUrlInput(input: String, workerBaseUrl: String): String =
    input.takeUnless { it == workerBaseUrl || namesDefaultServer(it) }.orEmpty()

private fun Preferences.trimmed(key: Preferences.Key<String>): String = this[key]?.trim().orEmpty()

internal fun Preferences.serverUnconfirmed(): Boolean = this[ListenTogetherPreferenceKeys.SERVER_UNCONFIRMED] == true

private fun Preferences.enabledByDefault(key: Preferences.Key<Boolean>): Boolean = this[key] ?: true

private fun Preferences.storedNickname(): String =
    this[ListenTogetherPreferenceKeys.LAST_NICKNAME]
        ?.let(::sanitizeListenTogetherNicknameOrNull)
        .orEmpty()
        .ifBlank { sanitizeListenTogetherNicknameOrNull(this[ListenTogetherPreferenceKeys.LAST_USER_ID]).orEmpty() }

private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String) {
    if (value.isBlank()) remove(key) else this[key] = value
}

private fun MutablePreferences.putServerInput(value: String) = putOrRemove(
    ListenTogetherPreferenceKeys.WORKER_BASE_URL_INPUT,
    value.trim().takeUnless(::namesDefaultServer).orEmpty()
)

private fun MutablePreferences.keepCustomServerAsInput() {
    if (trimmed(ListenTogetherPreferenceKeys.WORKER_BASE_URL_INPUT).isNotBlank()) return
    val currentCustomServer = customWorkerBaseUrl(this[ListenTogetherPreferenceKeys.WORKER_BASE_URL])
    if (currentCustomServer.isNotBlank()) {
        this[ListenTogetherPreferenceKeys.WORKER_BASE_URL_INPUT] = currentCustomServer
    }
}

private fun Preferences.toConfigSnapshot(): ListenTogetherConfigSnapshot {
    val workerBaseUrl = customWorkerBaseUrl(this[ListenTogetherPreferenceKeys.WORKER_BASE_URL])
    return ListenTogetherConfigSnapshot(
        workerBaseUrl = workerBaseUrl,
        workerBaseUrlInput = trimmed(ListenTogetherPreferenceKeys.WORKER_BASE_URL_INPUT).ifBlank { workerBaseUrl },
        userUuid = trimmed(ListenTogetherPreferenceKeys.LAST_USER_UUID),
        nickname = sanitizeListenTogetherNicknameOrNull(this[ListenTogetherPreferenceKeys.LAST_NICKNAME]).orEmpty(),
        allowMemberControl = enabledByDefault(ListenTogetherPreferenceKeys.ALLOW_MEMBER_CONTROL),
        autoPauseOnMemberChange = enabledByDefault(ListenTogetherPreferenceKeys.AUTO_PAUSE_ON_MEMBER_CHANGE),
        shareAudioLinks = enabledByDefault(ListenTogetherPreferenceKeys.SHARE_AUDIO_LINKS),
        serverUnconfirmed = serverUnconfirmed()
    )
}

private fun MutablePreferences.restoreFrom(snapshot: ListenTogetherConfigSnapshot) {
    val workerBaseUrl = customWorkerBaseUrl(snapshot.workerBaseUrl)
    putOrRemove(ListenTogetherPreferenceKeys.WORKER_BASE_URL, workerBaseUrl)
    putOrRemove(
        ListenTogetherPreferenceKeys.WORKER_BASE_URL_INPUT,
        restorableWorkerBaseUrlInput(snapshot.workerBaseUrlInput.trim(), workerBaseUrl)
    )
    putOrRemove(ListenTogetherPreferenceKeys.LAST_USER_UUID, snapshot.userUuid.trim())
    putOrRemove(
        ListenTogetherPreferenceKeys.LAST_NICKNAME,
        sanitizeListenTogetherNicknameOrNull(snapshot.nickname).orEmpty()
    )
    this[ListenTogetherPreferenceKeys.ALLOW_MEMBER_CONTROL] = snapshot.allowMemberControl
    this[ListenTogetherPreferenceKeys.AUTO_PAUSE_ON_MEMBER_CHANGE] = snapshot.autoPauseOnMemberChange
    this[ListenTogetherPreferenceKeys.SHARE_AUDIO_LINKS] = snapshot.shareAudioLinks
    // 备份里写明了服务器，留空就是默认服务器；备份时就没确认过的除外
    if (snapshot.serverUnconfirmed && workerBaseUrl.isBlank()) {
        this[ListenTogetherPreferenceKeys.SERVER_UNCONFIRMED] = true
    } else {
        remove(ListenTogetherPreferenceKeys.SERVER_UNCONFIRMED)
    }
}
