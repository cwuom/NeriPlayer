package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import moe.ouom.neriplayer.platform.lyrics.matching.hasCollapsedTimedLyricTimeline
import moe.ouom.neriplayer.core.player.metadata.resolveKnownNeteaseLyricSongId
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.metadata.resolveLyricTextForPlayback
import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.component.lyrics.buildPhoneticLyricEntries
import moe.ouom.neriplayer.ui.component.lyrics.AdvancedLyricsPreparationCache
import moe.ouom.neriplayer.ui.component.lyrics.buildPreparedAdvancedLyrics
import moe.ouom.neriplayer.ui.component.lyrics.inScript
import moe.ouom.neriplayer.ui.screen.lyrics.resolveEffectivePhoneticLyrics
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.parser.flattenWordTimedEntries
import moe.ouom.neriplayer.lyrics.parser.isNeteaseYrc
import moe.ouom.neriplayer.lyrics.parser.parsePlaybackLyricTimeline
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter
import moe.ouom.neriplayer.core.download.DownloadedLyricsBundle

internal fun resolvePreferredNeteaseLyricSongId(song: SongItem?): Long? {
    return song?.let(::resolveKnownNeteaseLyricSongId)
}

internal data class NowPlayingConfirmedLyricsKey(
    val original: String?,
    val translated: String?,
    val phonetic: String?
)

internal data class LoadedLyricsState(
    val rawLyrics: String?,
    val rawTranslatedLyrics: String?,
    val rawPhoneticLyrics: String?,
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry>,
    val phoneticLyrics: List<LyricEntry>,
    val plainLyrics: List<LyricEntry>,
    val plainTranslatedLyrics: List<LyricEntry>,
    val embeddedPhoneticLyrics: List<LyricEntry>,
    val preferredSource: LyricSourcePreference? = null,
    val confirmedLyricsKey: NowPlayingConfirmedLyricsKey? = null
) {
    // 高级歌词与完整显示快照共用寿命，重开可复用结果，内容 copy 则建立新准备状态
    var advancedLyricsPreparation = AdvancedLyricsPreparationCache()
        private set

    // 跟着快照一起留下，重开播放页不用再转一遍，高级歌词也能接着用排好的版
    private var converted: ConvertedLyrics? = null

    // 换上逐词时间以前显示的那一份
    private var convertedBefore: ConvertedLyrics? = null

    fun inScript(converter: ChineseScriptConverter): LoadedLyricsState =
        converted?.takeIf { it.converter === converter }?.state
            ?: convertedBy(converter).also { converted = ConvertedLyrics(converter, it) }

    // rawLyrics 留着原文：高级歌词要先解析它，解析完才换字形
    private fun convertedBy(converter: ChineseScriptConverter): LoadedLyricsState {
        val replaced = (converted ?: convertedBefore)?.state ?: this
        return copy(
            lyrics = converter.convert(lyrics),
            translatedLyrics = converter.convert(translatedLyrics),
            plainLyrics = converter.convert(plainLyrics),
            plainTranslatedLyrics = converter.convert(plainTranslatedLyrics)
        ).also {
            it.advancedLyricsPreparation = AdvancedLyricsPreparationCache(replacing = replaced.advancedLyricsPreparation) { input ->
                buildPreparedAdvancedLyrics(input).inScript(converter)
            }
            // 一直开着转换时原文没有排过版，关掉的瞬间先留着转换过的
            advancedLyricsPreparation.replacing = it.advancedLyricsPreparation
        }
    }

    /** 换上逐词时间。新歌词排好版之前继续显示原来的，同一份歌词不能闪成空白 */
    fun withWordTimes(aligned: AlignedLyrics): LoadedLyricsState {
        // 单独给了翻译或者清空过翻译时，原文里自带的那份一直不显示
        val timed = if (rawTranslatedLyrics == null) aligned.lyrics else aligned.lyrics.map { it.copy(translation = null) }
        return copy(
            // 高级歌词会直接解析网易云的逐词原文，留着它就看不到新的时间
            rawLyrics = rawLyrics?.takeUnless(::isNeteaseYrc),
            lyrics = timed,
            // 翻译原文里还是旧的行时间，重新解析会配错行，只用已经跟着原文走的那一份；空白表示用户清空过
            rawTranslatedLyrics = rawTranslatedLyrics?.takeIf(String::isBlank),
            translatedLyrics = aligned.follow(translatedLyrics),
            phoneticLyrics = aligned.follow(phoneticLyrics),
            plainLyrics = timed.flattenWordTimedEntries(),
            plainTranslatedLyrics = aligned.follow(plainTranslatedLyrics),
            embeddedPhoneticLyrics = aligned.follow(embeddedPhoneticLyrics)
        ).also {
            it.advancedLyricsPreparation = AdvancedLyricsPreparationCache(replacing = advancedLyricsPreparation)
            it.convertedBefore = converted
        }
    }
}

private class ConvertedLyrics(val converter: ChineseScriptConverter, val state: LoadedLyricsState)

internal fun LoadedLyricsState.effectivePhoneticLyrics(): List<LyricEntry> =
    resolveEffectivePhoneticLyrics(rawPhoneticLyrics, phoneticLyrics, embeddedPhoneticLyrics)

internal enum class ManagedLyricVariant(
    val localText: (LocalLyricsScanMetadata) -> String?,
    val downloadedText: (DownloadedLyricsBundle) -> String?,
    val localSidecar: (LocalLyricsScanMetadata) -> Boolean,
    val downloadedSidecar: (DownloadedLyricsBundle) -> Boolean,
    val matchedText: (SongItem) -> String?,
    val legacyText: (SongItem) -> String?
) {
    ORIGINAL(
        { it.lyric }, { it.lyric }, { it.hasOriginalSidecar }, { it.hasOriginalSidecar },
        { it.matchedLyric }, { it.originalLyric }
    ),
    TRANSLATED(
        { it.translatedLyric }, { it.translatedLyric },
        { it.hasTranslatedSidecar }, { it.hasTranslatedSidecar },
        { it.matchedTranslatedLyric }, { it.originalTranslatedLyric }
    ),
    ROMANIZED(
        { it.romanizedLyric }, { it.romanizedLyric },
        { it.hasRomanizedSidecar }, { it.hasRomanizedSidecar },
        { it.matchedRomanizedLyric }, { it.originalRomanizedLyric }
    )
}

internal fun resolveManagedDownloadFastLyricText(
    localLyrics: LocalLyricsScanMetadata?,
    downloadedLyrics: DownloadedLyricsBundle?,
    storedLyric: String?,
    variant: ManagedLyricVariant
): String? {
    val indexed = downloadedLyrics?.let {
        LyricSidecarCandidate(variant.downloadedSidecar(it), variant.downloadedText(it))
    }
    val local = localLyrics?.let {
        LyricSidecarCandidate(variant.localSidecar(it), variant.localText(it))
    }
    return chooseManagedLyricText(indexed, local, storedLyric)
}

private data class LyricSidecarCandidate(val hasSidecar: Boolean, val text: String?)

private fun chooseManagedLyricText(
    indexed: LyricSidecarCandidate?,
    local: LyricSidecarCandidate?,
    stored: String?
): String? {
    if (indexed?.hasSidecar == true) return indexed.text
    if (local?.hasSidecar == true) return local.text
    return fallbackManagedLyricText(indexed, local, stored)
}

private fun fallbackManagedLyricText(
    indexed: LyricSidecarCandidate?,
    local: LyricSidecarCandidate?,
    stored: String?
): String? = indexed?.text ?: local?.text ?: stored

internal fun resolveNowPlayingLyricText(
    song: SongItem?,
    managed: Boolean,
    local: LocalLyricsScanMetadata?,
    downloaded: DownloadedLyricsBundle?,
    variant: ManagedLyricVariant
): String? {
    song.confirmedLyricFor(variant)?.let { return it }
    val stored = song.storedLyricFor(variant)
    val text = if (managed) {
        resolveManagedDownloadFastLyricText(local, downloaded, stored, variant)
    } else {
        resolveLyricTextForPlayback(false, local.lyricFor(variant), stored, downloaded.lyricFor(variant))
    }
    if (variant != ManagedLyricVariant.TRANSLATED || text != "") return text
    if (hasTranslationSidecar(local, downloaded)) return text
    // 本地导入用空串记录没有独立译文，快读和后台扫描都可能回填它，不能因此清掉双语歌词里的译文
    return text.takeUnless { song.hasMissingTranslationBaseline() }
}

private fun hasTranslationSidecar(local: LocalLyricsScanMetadata?, downloaded: DownloadedLyricsBundle?): Boolean =
    local?.hasTranslatedSidecar == true || downloaded?.hasTranslatedSidecar == true

private fun SongItem?.hasMissingTranslationBaseline(): Boolean =
    this != null && originalTranslatedLyric == "" && matchedTranslatedLyric == null && isLocalSong()

internal fun buildNowPlayingFastLyricsState(
    rawLyrics: String?,
    rawTranslatedLyrics: String?,
    rawPhoneticLyrics: String?
): LoadedLyricsState {
    val bypassRawLyrics = shouldBypassCollapsedStoredLyric(rawLyrics)
    val bypassTranslatedLyrics = shouldBypassCollapsedStoredLyric(rawTranslatedLyrics)
    val lyrics = parseFastLyric(rawLyrics, bypassRawLyrics)
    val translatedLyrics = parseFastLyric(rawTranslatedLyrics, bypassTranslatedLyrics)
    val phoneticLyrics = parseFastLyric(rawPhoneticLyrics, bypass = false)
    return LoadedLyricsState(
        rawLyrics = rawLyrics.takeUnless { bypassRawLyrics },
        rawTranslatedLyrics = rawTranslatedLyrics.takeUnless { bypassTranslatedLyrics },
        rawPhoneticLyrics = rawPhoneticLyrics,
        lyrics = lyrics,
        translatedLyrics = translatedLyrics,
        phoneticLyrics = phoneticLyrics,
        plainLyrics = lyrics.flattenWordTimedEntries(),
        plainTranslatedLyrics = translatedLyrics.flattenWordTimedEntries(),
        embeddedPhoneticLyrics = buildPhoneticLyricEntries(
            rawLyrics = rawLyrics,
            lyrics = lyrics
        )
    )
}

private fun parseFastLyric(raw: String?, bypass: Boolean): List<LyricEntry> {
    if (raw.isNullOrBlank() || bypass) return emptyList()
    return parsePlaybackLyricTimeline(raw)
}

internal fun buildPreferredLyricSourceState(
    result: PreferredLyricSourceResult
): LoadedLyricsState = LoadedLyricsState(
    rawLyrics = null,
    rawTranslatedLyrics = null,
    rawPhoneticLyrics = null,
    lyrics = result.lyrics,
    translatedLyrics = result.translatedLyrics,
    phoneticLyrics = result.romanizedLyrics,
    plainLyrics = result.lyrics.flattenWordTimedEntries(),
    plainTranslatedLyrics = result.translatedLyrics.flattenWordTimedEntries(),
    embeddedPhoneticLyrics = emptyList(),
    preferredSource = result.source
)

/**
 * 为当前曲目建立无需磁盘访问的首帧歌词快照
 */
internal fun buildNowPlayingImmediateLyricsState(song: SongItem?): LoadedLyricsState =
    buildFastState(song, managed = false, local = null, downloaded = null)

internal fun buildNowPlayingInitialLyricsState(
    song: SongItem?,
    cachedPreferredLyrics: PreferredLyricSourceResult?
): LoadedLyricsState {
    if (cachedPreferredLyrics == null) return buildNowPlayingImmediateLyricsState(song)
    return overlayConfirmedUserLyrics(song, buildPreferredLyricSourceState(cachedPreferredLyrics))
}

internal fun buildNowPlayingCachedInitialLyricsState(
    song: SongItem?,
    cachedPreferredLyrics: PreferredLyricSourceResult?
): LoadedLyricsState {
    // 首帧只采用已解析的在线缓存，文件和编辑文本交给现有 IO 快读阶段
    if (cachedPreferredLyrics == null || song?.isLocalSong() == true || song.hasConfirmedLyricOverride()) {
        return buildNowPlayingFastLyricsState(null, null, null)
    }
    return buildPreferredLyricSourceState(cachedPreferredLyrics)
}

internal fun SongItem?.hasConfirmedLyricOverride(): Boolean = this?.lyricSyncEdited == true &&
    listOf(matchedLyric, matchedTranslatedLyric, matchedRomanizedLyric).any { it != null }

internal fun overlayConfirmedUserLyrics(song: SongItem?, fallback: LoadedLyricsState): LoadedLyricsState {
    if (song?.lyricSyncEdited != true) return fallback
    val key = NowPlayingConfirmedLyricsKey(song.matchedLyric, song.matchedTranslatedLyric, song.matchedRomanizedLyric)
    // IO 阶段已处理的同一份编辑结果可以直接发布，避免主线程再次解析和复制分轨
    if (fallback.confirmedLyricsKey == key) return fallback
    val original = overlayConfirmedOriginal(song.matchedLyric, fallback)
    val translated = overlayConfirmedTranslation(song.matchedTranslatedLyric, original)
    return overlayConfirmedPhonetic(song.matchedRomanizedLyric, translated).copy(confirmedLyricsKey = key)
}

private fun overlayConfirmedOriginal(text: String?, fallback: LoadedLyricsState): LoadedLyricsState {
    if (text == null) return fallback
    val parsed = parseFastLyric(text, bypass = false)
    return fallback.copy(rawLyrics = text, lyrics = parsed,
        plainLyrics = parsed.flattenWordTimedEntries(),
        embeddedPhoneticLyrics = buildPhoneticLyricEntries(text, parsed), preferredSource = null)
}

private fun overlayConfirmedTranslation(text: String?, fallback: LoadedLyricsState): LoadedLyricsState {
    if (text == null) return fallback
    val parsed = parseFastLyric(text, bypass = false)
    return fallback.copy(rawTranslatedLyrics = text, translatedLyrics = parsed,
        lyrics = fallback.lyrics.map { it.copy(translation = null) },
        plainLyrics = fallback.plainLyrics.map { it.copy(translation = null) },
        plainTranslatedLyrics = parsed.flattenWordTimedEntries(), preferredSource = null)
}

private fun overlayConfirmedPhonetic(text: String?, fallback: LoadedLyricsState): LoadedLyricsState {
    if (text == null) return fallback
    // 独立音译分轨一旦明确提供，也不能再从旧原文中回退嵌入音译
    return fallback.copy(rawPhoneticLyrics = text, phoneticLyrics = parseFastLyric(text, bypass = false),
        embeddedPhoneticLyrics = emptyList(), preferredSource = null)
}

internal fun shouldReplaceLyricsAfterRefresh(
    sameSong: Boolean,
    loadedHasLyrics: Boolean
): Boolean = !sameSong || loadedHasLyrics

internal fun shouldBackfillDownloadedLyricsAfterFastMiss(
    isManagedLocalDownload: Boolean,
    canReadManagedDownloadLyrics: Boolean,
    fastLyrics: DownloadedLyricsBundle?
): Boolean {
    if (!isManagedLocalDownload || !canReadManagedDownloadLyrics) {
        return false
    }
    // 音频快照命中不代表 Lyrics 索引已经完成, 首播也必须补齐过期或部分索引
    return fastLyrics?.let {
        listOf(it.hasOriginalSidecar, it.hasTranslatedSidecar, it.hasRomanizedSidecar).any { present -> !present }
    } ?: true
}

internal fun shouldReadEmbeddedLyricsForNowPlayingFastStage(): Boolean = false

internal fun resolveNowPlayingLyricsMediaReloadKey(
    song: SongItem?,
    currentMediaUrl: String?
): String? {
    // 本地音频的播放地址可能在首播期间从索引 URI 切换为可播放 URI, 不应取消歌词补读
    return currentMediaUrl.takeUnless { song?.isLocalSong() == true }
}

internal fun shouldBypassCollapsedStoredLyric(rawLyric: String?): Boolean {
    return rawLyric?.let(::hasCollapsedTimedLyricTimeline) == true
}
