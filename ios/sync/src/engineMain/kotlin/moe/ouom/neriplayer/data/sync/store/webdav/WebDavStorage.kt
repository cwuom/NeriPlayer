package moe.ouom.neriplayer.data.sync.store.webdav

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.data.model.sync.transport.WebDavArchiveObjectPolicy
import moe.ouom.neriplayer.data.sync.remote.WebDavArchiveGcCandidate
import moe.ouom.neriplayer.data.sync.remote.WebDavArchiveGcJournal
import moe.ouom.neriplayer.data.sync.remote.WebDavArchiveGcState
import moe.ouom.neriplayer.data.sync.store.SyncPreferences
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.data.sync.store.SyncTargetStore
import moe.ouom.neriplayer.data.sync.store.replace

/** 与安卓同名，共用的 WebDAV 后端按这个名字读写进度和远端清理记录 */
class WebDavStorage(directory: File, private val secrets: SyncSecrets) :
    SyncTargetStore(SyncPreferences(File(directory, "webdav.json"))) {
    /** [password] 为 null 时只记下地址，等用户重新登录 */
    fun save(serverUrl: String, basePath: String, username: String, password: String?, automatic: Boolean? = null) = secrets.replace(KEY_PASSWORD, password) {
        val server = serverUrl.trim().trimEnd('/')
        val path = basePath.trim().trim('/')
        changeTarget(listOf(server, path, username), automatic) { values ->
            values[KEY_SERVER] = server
            values[KEY_PATH] = path
            values[KEY_USERNAME] = username
        }
    }

    fun clear(automatic: Boolean? = null) = secrets.replace(KEY_PASSWORD, null) {
        changeTarget(emptyList(), automatic) { values -> listOf(KEY_SERVER, KEY_PATH, KEY_USERNAME).forEach(values::remove) }
    }

    fun getServerUrl(): String? = preferences.string(KEY_SERVER)
    fun getBasePath(): String = preferences.string(KEY_PATH).orEmpty()
    fun getUsername(): String? = preferences.string(KEY_USERNAME)
    fun getPassword(): String? = secrets.read(KEY_PASSWORD)
    fun getLastRemoteFingerprint(): String? = preferences.string(KEY_REMOTE_VERSION)
    fun saveLastRemoteFingerprint(fingerprint: String) = preferences.put(KEY_REMOTE_VERSION to fingerprint)

    fun archiveLockSupported(scope: String): Boolean = preferences.boolean("lock_$scope", false)
    fun rememberArchiveLock(scope: String) = preferences.put("lock_$scope" to true)

    fun archiveGcState(scope: String): WebDavArchiveGcState {
        val saved = preferences.string("gc_$scope") ?: return WebDavArchiveGcState()
        val state = runCatching { Json.decodeFromString(GcRecord.serializer(), saved).toState() }.getOrNull()
        return state?.takeIf(WebDavArchiveGcJournal::valid) ?: WebDavArchiveGcState()
    }

    fun saveArchiveGcState(scope: String, state: WebDavArchiveGcState) {
        require(WebDavArchiveGcJournal.valid(state)) { "Invalid WebDAV archive maintenance state" }
        val record = GcRecord(state.wallMs, state.uptimeMs, state.candidates.map { GcItem(it.path, it.etag, it.firstSeenMs, it.observedAgeMs) })
        preferences.put("gc_$scope" to Json.encodeToString(GcRecord.serializer(), record))
    }

    /** 本机完整读取并核对过的远端对象，以及当时的 ETag */
    fun archiveReceipts(scope: String): Map<String, String> = preferences.string("receipts_$scope").orEmpty().lineSequence()
        .mapNotNull { line ->
            val (path, etag) = line.split('\t', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            if (WebDavArchiveObjectPolicy.isOwnedPath(path)) path to etag else null
        }.toMap()

    fun saveArchiveReceipts(scope: String, receipts: Map<String, String>) {
        val lines = receipts.entries.filter { '\n' !in it.value }.take(MAX_RECEIPTS)
        preferences.put("receipts_$scope" to lines.joinToString("\n") { "${it.key}\t${it.value}" })
    }

    override fun target(): List<String> = listOf(getServerUrl().orEmpty(), getBasePath(), getUsername().orEmpty())

    @Serializable
    private data class GcItem(val path: String, val etag: String, val firstSeenMs: Long, val observedAgeMs: Long)

    @Serializable
    private data class GcRecord(val wallMs: Long, val uptimeMs: Long, val candidates: List<GcItem>) {
        fun toState() = WebDavArchiveGcState(wallMs = wallMs, uptimeMs = uptimeMs,
            candidates = candidates.map { WebDavArchiveGcCandidate(it.path, it.etag, it.firstSeenMs, it.observedAgeMs) })
    }

    private companion object {
        const val KEY_PASSWORD = "sync_webdav_password"
        const val KEY_SERVER = "server"
        const val KEY_PATH = "path"
        const val KEY_USERNAME = "username"
        const val MAX_RECEIPTS = 8192
    }
}
