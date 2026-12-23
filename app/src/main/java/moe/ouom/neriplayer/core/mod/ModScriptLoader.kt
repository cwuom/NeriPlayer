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
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** 只取回内容，不执行。单个脚本和 ZIP 都收，安装与否由用户看过权限以后决定 */
class ModScriptLoader(private val context: Context, client: OkHttpClient) {
    // 跳转到明文地址时宁可失败，脚本在路上被换掉用户是看不出来的
    private val client = client.newBuilder().followSslRedirects(false).build()

    suspend fun fromFile(uri: Uri): ModPackage = runInterruptible(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
        stream.use(::read)
    }

    suspend fun fromUrl(address: String): ModPackage {
        val url = address.trim().toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw InsecureAddressException()
        return client.newCall(Request.Builder().url(url).build()).awaitResponse { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body.byteStream().use(::read)
        }
    }

    class InsecureAddressException : IOException("only https addresses are accepted")

    companion object {
        internal fun read(stream: InputStream): ModPackage {
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) return ModPackage.read(output.toByteArray())
                if (output.size() + read > ModPackage.MAX_TOTAL_BYTES) throw ManifestException(ManifestProblem.PackageTooLarge)
                output.write(chunk, 0, read)
            }
        }
    }
}
