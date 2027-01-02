package moe.ouom.neriplayer.data.model

import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

/**
 * 一次读出很多首歌时，让相同的文字共用一份
 *
 * 几千首歌往往只有几百位歌手、几百张专辑和封面，逐行解析却会给每首歌各留一份。
 * 池子只活在这一次读取里，读完就随之释放，不像 [SyncLyricTexts] 那样长期登记，
 * 因为给每段短文字留一个登记项，比省下的还多。歌曲的内容和相等性都不变
 *
 * 只能在一个线程里用
 */
class SongTextPool {
    private val texts = HashMap<String, String>()
    private val artistLists = HashMap<List<NeteaseArtistSummary>, List<NeteaseArtistSummary>>()
    private val modInfos = HashMap<ModSongInfo, ModSongInfo>()

    fun share(text: String): String = texts.getOrPut(text) { text }

    fun shareOrNull(text: String?): String? = text?.let(::share)

    /** 长歌词在各处共用一份，"纯音乐"这样的短句只在这次读取里共用 */
    fun shareLyric(text: String?): String? =
        if (text != null && text.length < SyncLyricTexts.MIN_SHARED_LENGTH) share(text) else SyncLyricTexts.share(text)

    fun share(song: SongItem): SongItem = unlessBroken(song) { shareTexts(it) }

    fun shareOrNull(info: ModSongInfo?): ModSongInfo? =
        info?.let { given -> unlessBroken(given) { shareTexts(it) } }

    private fun shareTexts(info: ModSongInfo): ModSongInfo = modInfos.shared(info) {
        ModSongInfo(
            artists = info.artists.map { it.copy(id = share(it.id), name = share(it.name)) },
            albumId = shareOrNull(info.albumId),
            badges = info.badges.map { it.copy(text = share(it.text), tone = shareOrNull(it.tone)) },
            disabled = shareOrNull(info.disabled)
        )
    }

    private fun shareTexts(song: SongItem): SongItem = song.copy(
        name = share(song.name),
        subtitle = shareOrNull(song.subtitle),
        artist = share(song.artist),
        album = share(song.album),
        coverUrl = shareOrNull(song.coverUrl),
        mediaUri = shareOrNull(song.mediaUri),
        streamUrl = shareOrNull(song.streamUrl),
        matchedLyric = shareLyric(song.matchedLyric),
        matchedTranslatedLyric = shareLyric(song.matchedTranslatedLyric),
        matchedSongId = shareOrNull(song.matchedSongId),
        customCoverUrl = shareOrNull(song.customCoverUrl),
        customName = shareOrNull(song.customName),
        customArtist = shareOrNull(song.customArtist),
        originalName = shareOrNull(song.originalName),
        originalArtist = shareOrNull(song.originalArtist),
        originalCoverUrl = shareOrNull(song.originalCoverUrl),
        originalLyric = shareLyric(song.originalLyric),
        originalTranslatedLyric = shareLyric(song.originalTranslatedLyric),
        localFileName = shareOrNull(song.localFileName),
        localFilePath = shareOrNull(song.localFilePath),
        channelId = shareOrNull(song.channelId),
        audioId = shareOrNull(song.audioId),
        subAudioId = shareOrNull(song.subAudioId),
        playlistContextId = shareOrNull(song.playlistContextId),
        sourceStableKey = shareOrNull(song.sourceStableKey),
        neteaseArtists = song.neteaseArtists?.let { artists -> unlessBroken(artists) { shareArtists(it) } },
        matchedRomanizedLyric = shareLyric(song.matchedRomanizedLyric),
        originalRomanizedLyric = shareLyric(song.originalRomanizedLyric),
        createdAtSource = shareOrNull(song.createdAtSource),
        createdAtConfidence = shareOrNull(song.createdAtConfidence),
        explicitLocalSourceReference = shareOrNull(song.explicitLocalSourceReference),
        modInfo = shareOrNull(song.modInfo),
        syncMembershipTokens = song.syncMembershipTokens?.let { tokens -> unlessBroken(tokens) { shareTokens(it) } }
    )

    private fun shareTokens(tokens: List<SyncCausalToken>): List<SyncCausalToken> =
        if (tokens.isEmpty()) emptyList() else tokens.map { it.copy(deviceId = share(it.deviceId)) }

    /** 旧记录缺了字段时，声明为非空的内容其实是空的。缺了什么就原样留着什么，不能连累整份歌单读不出来 */
    private inline fun <T> unlessBroken(value: T, share: (T) -> T): T = runCatching { share(value) }.getOrDefault(value)

    private fun shareArtists(list: List<NeteaseArtistSummary>): List<NeteaseArtistSummary> =
        if (list.isEmpty()) emptyList() else artistLists.shared(list) { list.map { it.copy(name = share(it.name)) } }

    /** 键也用整理后的那一份，不然原来那份连同它的文字要留到整次读取结束 */
    private inline fun <T : Any> HashMap<T, T>.shared(value: T, build: () -> T): T = this[value] ?: build().also { this[it] = it }
}
