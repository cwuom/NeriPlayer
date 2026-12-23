package moe.ouom.neriplayer.kmp.mod

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** 模组登录后的会话放进钥匙串，每个模组一条 */
internal class KeychainModSessions(private val vault: CredentialVault) : ModSessionVault {
    override fun read(modId: String): String? = vault.read(PREFIX + modId)

    /** 钥匙串写失败时不会报错，读回来对一遍才知道 */
    override fun write(modId: String, session: String?) {
        vault.write(PREFIX + modId, session)
        if (vault.read(PREFIX + modId) != session) throw IOException("the mod session could not be saved")
    }

    private companion object {
        const val PREFIX = "mod_session_"
    }
}

/** 只取回脚本文本，不执行。安装与否由用户看过权限以后决定 */
internal class ScriptLoader(client: OkHttpClient) {
    // 跳转到明文地址时宁可失败，脚本在路上被换掉用户是看不出来的
    private val client = client.newBuilder().followSslRedirects(false).build()

    suspend fun fromUrl(address: String): String {
        val url = address.trim().toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw InsecureAddressException()
        return client.newCall(Request.Builder().url(url).build()).awaitResponse { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val stream = response.body.byteStream()
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(CHUNK_BYTES)
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) break
                if (output.size() + read > MAX_BYTES) throw ManifestException(ManifestProblem.TooLarge)
                output.write(chunk, 0, read)
            }
            decode(output.toByteArray())
        }
    }

    suspend fun fromFile(path: String): String = withContext(Dispatchers.Default) {
        val file = File(path)
        if (file.length() > MAX_BYTES) throw ManifestException(ManifestProblem.TooLarge)
        decode(file.readBytes())
    }

    private fun decode(bytes: ByteArray): String = bytes.decodeToString()

    private companion object {
        const val CHUNK_BYTES = 16 * 1024

        /** 一个汉字三个字节，按上限字数留足空间 */
        const val MAX_BYTES = ModManifestParser.MAX_SCRIPT_CHARS * 3
    }
}
