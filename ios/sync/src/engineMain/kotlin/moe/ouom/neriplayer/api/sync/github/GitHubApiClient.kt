package moe.ouom.neriplayer.api.sync.github

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.api.sync.http.SyncResponseBodyReader
import moe.ouom.neriplayer.api.sync.http.suspendSyncTransportResult
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/*
 * 安卓的 GitHubApiClient.kt 靠 Gson 反射读仓库信息，苹果平台没有反射，这一层单独写；
 * 真正的归档读写仍由共用的 GitHubRepositorySyncTransport 完成
 */

class TokenExpiredException(message: String) : IOException(message)

class GitHubFileNotFoundException(message: String) : IOException(message)

open class GitHubApiException(val statusCode: Int, message: String) : IOException(message)

class GitHubContentConflictException(statusCode: Int, message: String) : GitHubApiException(statusCode, message)

data class GitHubSyncHead(val branch: String, val sha: String)

data class GitHubRepository(val owner: String, val name: String, val isPrivate: Boolean, val defaultBranch: String)

class GitHubApiClient(
    private val token: String,
    private val client: OkHttpClient,
    private val tokenExpiredMessage: String,
    private val apiBase: String = "https://api.github.com",
    checkpointDirectory: File? = null
) {
    private val transport = GitHubRepositorySyncTransport(client, token, apiBase, tokenExpiredMessage, checkpointDirectory)

    /** 令牌有效时返回登录名 */
    suspend fun validateToken(): Result<String> = request("$apiBase/user") { body -> body.text("login") }

    suspend fun createRepository(name: String): Result<GitHubRepository> {
        val body = JSONObject().put("name", name).put("description", "NeriPlayer backup data").put("private", true).put("auto_init", true)
        return request("$apiBase/user/repos", body.toString(), ::repository)
    }

    suspend fun checkRepository(owner: String, repo: String): Result<GitHubRepository> = request("$apiBase/repos/$owner/$repo", read = ::repository)

    suspend fun getFileContentStrict(owner: String, repo: String, path: String): Result<Pair<ByteArray, String>> =
        transport.getFileContent(owner, repo, path, strict = true)

    suspend fun getRepositoryHead(owner: String, repo: String): Result<GitHubSyncHead> = transport.getRepositoryHead(owner, repo)
    suspend fun getArchiveHead(owner: String, repo: String): Result<GitHubArchiveHead> = transport.getArchiveHead(owner, repo)

    suspend fun getArchiveProof(owner: String, repo: String, snapshot: GitHubArchiveHead): Result<GitHubArchiveProof> =
        transport.getArchiveProof(owner, repo, snapshot)

    suspend fun getFileContentAtRef(owner: String, repo: String, path: String, ref: String): Result<ByteArray> =
        transport.getFileContentAtRef(owner, repo, path, ref)

    suspend fun getArchiveObjectIds(owner: String, repo: String, ref: String): Result<Map<String, String>> =
        transport.getArchiveObjectIds(owner, repo, ref)

    suspend fun updateFilesContent(
        owner: String,
        repo: String,
        files: Sequence<Pair<String, ByteArray>>,
        expectedHead: GitHubSyncHead,
        message: String = "Update sync archive",
        retainedArchivePaths: Set<String>? = null,
        archiveProof: GitHubArchiveProof? = null
    ): Result<String> = transport.updateFilesContent(owner, repo, files, expectedHead, message, retainedArchivePaths, archiveProof)

    private suspend fun <T> request(url: String, body: String? = null, read: (JsonObject) -> T): Result<T> = suspendSyncTransportResult {
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(url).header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json")
            if (body != null) builder.post(body.toRequestBody("application/json".toMediaType()))
            client.newCall(builder.build()).execute().use { response -> read(parse(response)) }
        }
    }

    private fun parse(response: Response): JsonObject {
        val body = SyncResponseBodyReader.readText(response.body)
        if (response.code == 401) throw TokenExpiredException(tokenExpiredMessage)
        val json = runCatching { Gson().fromJson(body, JsonObject::class.java) }.getOrNull()
        if (!response.isSuccessful) {
            val reason = json?.get("message")?.takeIf { it.isJsonPrimitive }?.asString ?: body.take(240)
            throw GitHubApiException(response.code, "GitHub ${response.code}: $reason")
        }
        return json ?: throw IOException("Invalid GitHub response")
    }

    private fun repository(body: JsonObject) = GitHubRepository(
        owner = body.text("full_name").substringBefore('/'),
        name = body.text("name"),
        isPrivate = body.get("private")?.asBoolean == true,
        defaultBranch = body.text("default_branch")
    )

    private fun JsonObject.text(name: String): String =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString ?: throw IOException("GitHub response has no $name")
}
