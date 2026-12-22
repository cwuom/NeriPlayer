package moe.ouom.neriplayer.core.mod

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** 只取回脚本文本，不执行。安装与否由用户看过权限以后决定 */
class ModScriptLoader(private val context: Context, client: OkHttpClient) {
    // 跳转到明文地址时宁可失败，脚本在路上被换掉用户是看不出来的
    private val client = client.newBuilder().followSslRedirects(false).build()

    suspend fun fromFile(uri: Uri): String = runInterruptible(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
        stream.use(::readScript)
    }

    suspend fun fromUrl(address: String): String {
        val url = address.trim().toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw InsecureAddressException()
        return runInterruptible(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body.byteStream().use(::readScript)
            }
        }
    }

    class InsecureAddressException : IOException("only https addresses are accepted")

    companion object {
        /** 一个汉字三个字节，按上限字数留足空间 */
        private const val MAX_BYTES = ModManifestParser.MAX_SCRIPT_CHARS * 3

        internal fun readScript(stream: InputStream): String {
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) return output.toString(Charsets.UTF_8.name())
                if (output.size() + read > MAX_BYTES) throw ManifestException(ManifestProblem.TooLarge)
                output.write(chunk, 0, read)
            }
        }
    }
}
