package moe.ouom.neriplayer.data.local.media.tags

import android.annotation.SuppressLint
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

private const val NETEASE_CLIENT_KEY_MARKER = "163 key(Don't modify):"
private const val NETEASE_CLIENT_SONG_PREFIX = "music:"
private val NETEASE_CLIENT_KEY = "#14ljk_!\\]&0U<'(".toByteArray(Charsets.US_ASCII)

/**
 * 从网易云官方客户端写进音频备注的歌曲标识里读出歌曲 id
 *
 * 官方客户端下载的文件会在备注里留一段 `163 key(Don't modify):` 开头的密文，
 * 解开后是 `music:{"musicId":…}`。电台节目等其他类型不是歌曲，不处理
 */
@SuppressLint("GetInstance") // 第三方文件的既定格式，只解密不加密
internal fun neteaseSongIdFromClientKey(comment: String?): Long? {
    val markerIndex = comment?.indexOf(NETEASE_CLIENT_KEY_MARKER) ?: return null
    if (markerIndex < 0) return null
    val payload = comment.substring(markerIndex + NETEASE_CLIENT_KEY_MARKER.length).trim()
    return runCatching {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(NETEASE_CLIENT_KEY, "AES"))
        val plain = String(cipher.doFinal(Base64.getMimeDecoder().decode(payload)), Charsets.UTF_8)
        if (!plain.startsWith(NETEASE_CLIENT_SONG_PREFIX)) return null
        JSONObject(plain.substring(NETEASE_CLIENT_SONG_PREFIX.length)).optLong("musicId")
    }.getOrNull()?.takeIf { it > 0L }
}
