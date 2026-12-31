package moe.ouom.neriplayer.data.sync.store.github

import java.io.File
import moe.ouom.neriplayer.data.sync.store.SyncPreferences
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.data.sync.store.SyncTargetStore
import moe.ouom.neriplayer.data.sync.store.replace

/** 与安卓同名，共用的 GitHub 后端按这个名字读写进度 */
class SecureTokenStorage(directory: File, private val secrets: SyncSecrets) :
    SyncTargetStore(SyncPreferences(File(directory, "github.json"))) {
    /** [token] 为 null 时只记下地址，等用户重新登录。[isVetted] 见 [isVetted] */
    fun save(owner: String, repository: String, token: String?, automatic: Boolean? = null, isVetted: Boolean = false) = secrets.replace(KEY_TOKEN, token) {
        changeTarget(listOf(owner, repository), automatic) { values ->
            values[KEY_OWNER] = owner
            values[KEY_REPOSITORY] = repository
            if (isVetted) values[KEY_VETTED] = "$owner/$repository" else values.remove(KEY_VETTED)
        }
    }

    fun clear(automatic: Boolean? = null) = secrets.replace(KEY_TOKEN, null) {
        changeTarget(emptyList(), automatic) { values ->
            values.remove(KEY_OWNER)
            values.remove(KEY_REPOSITORY)
            values.remove(KEY_VETTED)
        }
    }

    /**
     * 查过是私有的，或者是公开的而用户答应了。没有记的是从备份恢复来的，和以前版本连上的，同步之前要先看一眼。
     *
     * 记的是仓库的名字：装回旧版本再换仓库时，旧版本不会改这一项
     */
    fun isVetted(): Boolean = preferences.string(KEY_VETTED) == "${getRepoOwner()}/${getRepoName()}"

    /** 查的这段时间里可能换了仓库，查的不是现在这个就不算 */
    fun vet(owner: String, repository: String) = preferences.edit { values ->
        if (values[KEY_OWNER] == owner && values[KEY_REPOSITORY] == repository) values[KEY_VETTED] = "$owner/$repository"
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
        const val KEY_VETTED = "vetted"
    }
}
