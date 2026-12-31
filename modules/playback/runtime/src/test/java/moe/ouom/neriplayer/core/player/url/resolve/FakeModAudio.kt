package moe.ouom.neriplayer.core.player.url.resolve

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.extension.ModLyrics
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest

internal class FakeModAudio : ModAudioProvider {
    var beforePlatform: ModStream? = null
    var afterFailure: ModStream? = null
    var own: () -> ModStream = { throw IOException("not signed in") }
    val asked = mutableListOf<Boolean>()

    /** 前几次搜不到 */
    var misses = 0

    /** 收到的歌词文字 */
    val lyricTexts = mutableListOf<String>()

    override val revision = 0
    override var changesLyrics = false
    var lyricsForSilence: String? = null
    val requests = mutableListOf<ModUrlRequest>()
    var offline = false

    override suspend fun resolve(song: SongItem, quality: String, request: ModUrlRequest): ModStream {
        requests += request
        return own()
    }

    /** 用户给模组单独选过的音质 */
    var picked: String? = null

    override fun qualityFor(song: SongItem, general: String, use: ModQualityUse) = picked ?: general
    override fun chooseQuality(song: SongItem, key: String, use: ModQualityUse) {
        picked = key
    }

    var otherKeys = emptyList<String>()

    override fun otherCacheKeys(song: SongItem, quality: String) = otherKeys
    override fun worksOffline(song: SongItem) = offline
    override fun canReplace(song: SongItem, unavailable: Boolean) =
        if (unavailable) afterFailure != null else beforePlatform != null

    override suspend fun replace(song: SongItem, quality: String, unavailable: Boolean): ModStream? {
        asked += unavailable
        if (misses-- > 0) return null
        return if (unavailable) afterFailure else beforePlatform
    }

    override suspend fun lyrics(song: SongItem): ModLyrics? = null
    override suspend fun changeLyrics(song: SongItem, kind: ModLyricKind, text: String): String? {
        lyricTexts += text
        return text.ifEmpty { lyricsForSilence ?: "" }.replace("spam", "")
    }
}
