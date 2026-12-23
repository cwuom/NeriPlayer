package moe.ouom.neriplayer.data.sync.store.github

import java.io.File
import moe.ouom.neriplayer.data.sync.store.SyncPreferences
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.data.sync.store.SyncTargetStore

/** 与安卓同名，共用的 GitHub 后端按这个名字读写进度 */
class SecureTokenStorage(directory: File, private val secrets: SyncSecrets) :
    SyncTargetStore(SyncPreferences(File(directory, "github.json"))) {
    fun save(owner: String, repository: String, token: String) {
        secrets.write(KEY_TOKEN, token)
        changeTarget(listOf(owner, repository)) { values ->
            values[KEY_OWNER] = owner
            values[KEY_REPOSITORY] = repository
        }
    }

    fun clear() {
        secrets.write(KEY_TOKEN, null)
        changeTarget(emptyList()) { values ->
            values.remove(KEY_OWNER)
            values.remove(KEY_REPOSITORY)
        }
    }

    fun getToken(): String? = secrets.read(KEY_TOKEN)
    fun getRepoOwner(): String? = preferences.string(KEY_OWNER)
    fun getRepoName(): String? = preferences.string(KEY_REPOSITORY)
    fun getLastRemoteSha(): String? = preferences.string(KEY_REMOTE_VERSION)
    fun saveLastRemoteSha(sha: String) = preferences.put(KEY_REMOTE_VERSION to sha)

    /** 只决定读旧格式时先找哪个文件；iOS 只写新格式 */
    fun isDataSaverMode(): Boolean = true

    override fun target(): List<String> = listOf(getRepoOwner().orEmpty(), getRepoName().orEmpty())

    private companion object {
        const val KEY_TOKEN = "sync_github_token"
        const val KEY_OWNER = "owner"
        const val KEY_REPOSITORY = "repository"
    }
}
