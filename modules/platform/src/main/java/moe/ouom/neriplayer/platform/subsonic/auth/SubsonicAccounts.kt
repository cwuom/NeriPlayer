@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.platform.subsonic.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicCoverReference
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import java.util.UUID

/**
 * Public configuration excludes the password. Its address and username are immutable; editing keeps its ID and
 * increments revision so requests and caches cannot publish results from the previous settings.
 */
data class SubsonicProfile(
    val id: String,
    val label: String,
    val baseUrl: String,
    val username: String,
    val enabled: Boolean = true,
    val revision: Long = 0L
)

class SubsonicCredentials(val profile: SubsonicProfile, val password: String) {
    override fun toString(): String = "SubsonicCredentials(profileId=${profile.id})"
}

/** Separate encrypted store, following the existing platform account repositories. */
class SubsonicAccounts(
    context: Context,
    openPreferences: () -> SharedPreferences = {
        val key = MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context.applicationContext, "subsonic_accounts_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
) {
    private val preferences by lazy(openPreferences)
    private val state = MutableStateFlow<List<SubsonicProfile>>(emptyList())
    val profiles = state.asStateFlow()
    @Volatile private var snapshot: List<SubsonicProfile>? = null
    val isLoaded: Boolean get() = snapshot != null

    suspend fun load() = withContext(Dispatchers.IO) {
        synchronized(this@SubsonicAccounts) {
            if (snapshot == null) publish(readProfiles())
        }
    }

    /** Memory only: safe for composition and lyric first-frame reads. */
    fun profile(id: String): SubsonicProfile? = snapshot?.firstOrNull { it.id == id && it.enabled }

    /** Blocking encrypted storage access; only call from an IO worker/interceptor. */
    fun credentials(id: String): SubsonicCredentials = synchronized(this) {
        if (snapshot == null) publish(readProfiles())
        val profile = profile(id) ?: throw IllegalStateException("音乐服务器账号不可用")
        SubsonicCredentials(profile, preferences.getString("password:$id", null)
            ?: throw IllegalStateException("服务器账号需要重新登录"))
    }

    fun coverCredentials(reference: SubsonicCoverReference): SubsonicCredentials = synchronized(this) {
        if (snapshot == null) publish(readProfiles())
        val profile = snapshot?.lastOrNull { it.enabled && reference.matches(it) }
            ?: throw IllegalStateException("音乐服务器账号不可用")
        credentials(profile.id)
    }

    fun portableCoverUrl(raw: String?): String? {
        val url = raw?.toHttpUrlOrNull() ?: return raw
        if (url.host != ServerSongRef.RESOURCE_HOST || url.scheme != "https" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return raw
        val path = url.pathSegments
        if (path.size != 4 || path[0] != "v1" || path[2] != "cover") return raw
        return runCatching {
            val ref = ServerSongRef.reference(path[1], path[3])
            val profile = profile(ref.profileId) ?: return raw
            SubsonicCoverReference.create(profile, ref.songId)
        }.getOrDefault(raw)
    }

    suspend fun save(profile: SubsonicProfile, password: String, expectedRevision: Long? = null) = withContext(Dispatchers.IO) {
        synchronized(this@SubsonicAccounts) {
            val current = readProfiles()
            current.firstOrNull { it.id == profile.id }?.let { existing ->
                require(existing.baseUrl == profile.baseUrl && existing.username == profile.username) {
                    "更换服务器地址或用户名请新增配置"
                }
            }
            if (expectedRevision != null) {
                if (current.none { it.id == profile.id && it.revision == expectedRevision && it.username == profile.username }) {
                    NPLogger.w(TAG, "保存服务器账号时配置已变化: profile=${profile.id}, expectedRevision=$expectedRevision")
                    throw SubsonicException(-1, "Configuration changed", SubsonicFailureKind.CONFIG_CHANGED)
                }
            }
            val all = current.filterNot { it.id == profile.id } + profile
            check(preferences.commitEdit {
                putString("profiles", serialize(all))
                putString("password:${profile.id}", password)
            }) { "无法保存服务器账号" }
            publish(all)
            NPLogger.i(TAG, "服务器账号已保存: profile=${profile.id}, enabled=${profile.enabled}, revision=${profile.revision}")
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        synchronized(this@SubsonicAccounts) {
            val all = readProfiles().filterNot { it.id == id }
            check(preferences.commitEdit {
                putString("profiles", serialize(all))
                remove("password:$id")
            }) { "无法移除服务器账号" }
            publish(all)
            NPLogger.i(TAG, "服务器账号已移除: profile=$id")
        }
    }

    private fun publish(profiles: List<SubsonicProfile>) {
        NPLogger.d(TAG, "服务器账号列表: total=${profiles.size}, enabled=${profiles.count { it.enabled }}")
        snapshot = profiles
        state.value = profiles
    }

    private fun readProfiles(): List<SubsonicProfile> = runCatching(::decodeProfiles)
        .logFailure(TAG) { "读取加密的服务器账号失败" }.getOrThrow()

    private fun decodeProfiles(): List<SubsonicProfile> {
        val data = JSONArray(preferences.getString("profiles", "[]"))
        return List(data.length()) { index ->
            val item = data.getJSONObject(index)
            SubsonicProfile(item.getString("id"), item.getString("label"),
                item.getString("baseUrl"), item.getString("username"), item.optBoolean("enabled", true), item.optLong("revision", 0L))
        }
    }

    private fun serialize(profiles: List<SubsonicProfile>): String = JSONArray().apply {
        profiles.forEach { profile -> put(JSONObject().put("id", profile.id)
            .put("label", profile.label).put("baseUrl", profile.baseUrl)
            .put("username", profile.username).put("enabled", profile.enabled)
            .put("revision", profile.revision)) }
    }.toString()

    companion object {
        private const val TAG = "NERI-SubsonicAccounts"

        fun draft(label: String, address: String, username: String): SubsonicProfile {
            val url = address.trim().toHttpUrl()
            require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
                "请填写不含账号、查询参数或片段的服务器基础地址"
            }
            require(username.isNotBlank()) { "请填写用户名" }
            val normalized = url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/").build()
            return SubsonicProfile(UUID.randomUUID().toString(), label.trim().ifBlank { url.host },
                normalized.toString(), username.trim())
        }
    }
}

@SuppressLint("UseKtx")
private inline fun SharedPreferences.commitEdit(action: SharedPreferences.Editor.() -> Unit): Boolean {
    // KTX edit(commit = true) hides commit failure; account state must only publish after success.
    val editor = edit()
    editor.action()
    return editor.commit()
}
