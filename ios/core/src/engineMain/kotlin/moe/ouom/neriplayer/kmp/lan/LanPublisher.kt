package moe.ouom.neriplayer.kmp.lan

import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.data.model.lan.LanSharedLyricLine
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation
import moe.ouom.neriplayer.data.model.lan.LanSharedWordTiming
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.engine.lan.HostAudio
import moe.ouom.neriplayer.engine.lan.share
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.lyrics.LyricsAssembler
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanPresentationCodec
import moe.ouom.neriplayer.lanltw.media.LanReadableMedia
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource

/** 房主这一侧：把正在放的声音、歌词和封面交给媒体服务器，成员从那里取 */
internal class LanPublisher(
    private val platform: LanPlatform,
    private val resolve: suspend (Song) -> ResolvedStream,
    private val lyrics: suspend (Song) -> Lyrics?,
    private val onBroken: (String) -> Unit
) {
    private class Shared(val server: LanMediaServer, val song: Song, val source: LanPreparedSource, val file: LanAudioFile) {
        val covers = ArrayDeque<LanFileResource>()
    }

    var server: LanMediaServer? = null
    private var active: Shared? = null

    /** 自己放的就是分享出去的这一份 */
    fun file(mediaId: String): LanAudioFile? = active?.takeIf { it.source.streamResource.mediaId == mediaId }?.file

    suspend fun offer(track: ListenTogetherTrack, song: Song): LanPreparedSource {
        val host = checkNotNull(server) { "LOCAL_TRANSFER" }
        val file = openFresh(song)
        try {
            check(host === server) { "LOCAL_TRANSFER" }
            val id = UUID.randomUUID().toString()
            host.share(id, file.mimeType, SharedFile(file)) { onBroken(id) }
            val clean = track.copy(streamUrl = null, streamUrls = emptyList(), mediaUri = null, coverUrl = null)
            val next = Shared(host, song, LanPreparedSource(clean, LanStreamResource(id, file.mimeType, file.lengthBytes)), file)
            active?.let(::retire)
            active = next
            return next.source
        } catch (failure: Throwable) {
            if (active?.file !== file) file.close()
            throw failure
        }
    }

    /** 平台的地址偶尔一拿到手就是坏的，换一个再试一次 */
    private suspend fun openFresh(song: Song): LanAudioFile = try {
        open(song)
    } catch (failure: IllegalStateException) {
        if (failure is CancellationException || failure.message == "FULL_AUDIO_REQUIRED") throw failure
        open(song)
    }

    private suspend fun open(song: Song): LanAudioFile {
        val stream = try {
            resolve(song)
        } catch (failure: NeriException) {
            error(if (failure.kind == ErrorKind.PURCHASE_REQUIRED) "FULL_AUDIO_REQUIRED" else "SOURCE")
        }
        check(!stream.isPreview) { "FULL_AUDIO_REQUIRED" }
        return platform.openFile(stream)
    }

    private class SharedFile(private val file: LanAudioFile) : HostAudio {
        override val path: String = file.path
        override val lengthBytes: Long = file.lengthBytes
        override fun available(offset: Long): Long = file.available(offset)
    }

    // region 歌名、歌词和封面

    /** 歌名马上给，歌词和封面准备好一样给一样 */
    fun presentation(mediaId: String): Flow<LanSharedPresentation> {
        val shared = active?.takeIf { it.source.streamResource.mediaId == mediaId } ?: return flow {}
        val song = shared.song
        val names = LanSharedPresentation(song.title, song.artist, song.album)
        return combine(
            flow { emit(names); lyrics(song)?.takeIf { it.isSynced }?.let { emit(it.toShared(names)) } },
            flow { emit(null); publishCover(shared)?.let { emit(it) } }
        ) { words, cover -> words.copy(cover = cover) }.distinctUntilChanged()
    }

    private suspend fun publishCover(shared: Shared): LanFileResource? {
        val path = shared.song.coverUrl?.let { platform.coverFile(it, COVER_PIXELS) } ?: return null
        val bytes = withContext(Dispatchers.Default) { File(path).let { file -> file.readBytes().also { file.delete() } } }
        if (bytes.isEmpty() || bytes.size > LanPresentationCodec.MAX_BYTES) return null
        val (media, hash) = LanReadableMedia.fingerprint { ByteArrayInputStream(bytes) }
        if (active !== shared) return null
        val resource = LanFileResource(UUID.randomUUID().toString(), hash, media.byteLength, "image/png")
        shared.server.publishBorrowed(resource.mediaId, media, resource.mimeType)
        shared.covers.addLast(resource)
        return resource
    }

    // endregion

    private fun retire(shared: Shared) {
        shared.server.retire(shared.source.streamResource.mediaId)
        shared.covers.forEach { shared.server.retire(it.mediaId) }
        shared.file.close()
    }

    fun clear() {
        active?.let(::retire)
        active = null
        server = null
    }

    private companion object { const val COVER_PIXELS = 512 }
}

internal suspend fun LanPlatform.openFile(stream: ResolvedStream): LanAudioFile = suspendCancellableCoroutine { waiting ->
    open(stream) { file, problem ->
        // 等的人已经走了，打开的这份没人要
        if (!waiting.isActive) file?.close()
        else if (file != null) waiting.resume(file)
        else waiting.resumeWith(Result.failure(IllegalStateException(problem ?: "SOURCE")))
    }
}

internal suspend fun LanPlatform.coverFile(reference: String, pixels: Int): String? =
    suspendCancellableCoroutine { waiting ->
        cover(reference, pixels) { path ->
            // 等的人已经走了，写好的这张没人会删
            if (waiting.isActive) waiting.resume(path) else path?.let { File(it).delete() }
        }
    }

internal suspend fun LanPlatform.embeddedLyrics(song: Song): LyricTexts? =
    suspendCancellableCoroutine { waiting -> lyrics(song) { text -> if (waiting.isActive) waiting.resume(text) } }

/** 各家歌词默认要提前多少 */
private val LyricSource?.lead: Long get() = when (this) { LyricSource.NETEASE -> 1_000; LyricSource.QQ -> 500; else -> 0 }

/**
 * 歌词按安卓的结构传：译文和音译各是一份带时间的行。
 *
 * 里面没有写是哪家的，收到的人一律按网易云的默认提前量显示，所以别家的先把差的那点扣掉，大家才会同时换句
 */
internal fun Lyrics.toShared(names: LanSharedPresentation): LanSharedPresentation = names.copy(
    lyricOffsetMs = offsetMs + source.lead - LyricSource.NETEASE.lead,
    lyrics = lines.map { line ->
        LanSharedLyricLine(line.text, line.startMs, maxOf(line.startMs, line.endMs), line.words.takeIf { it.isNotEmpty() }?.map { LanSharedWordTiming(it.startMs, maxOf(it.startMs, it.endMs), it.text.length) })
    },
    translations = lines.mapNotNull { line -> line.translation?.let { LanSharedLyricLine(it, line.startMs, maxOf(line.startMs, line.endMs)) } },
    // 收到的人要按时间重新找行。没有音译的行用占位符占住，后面那行的音译才不会放到它这里：
    // 可能是它还没唱完下一行就开始了，也可能是两行同时开始
    romanized = if (!hasRomanized) emptyList()
    else lines.map { line -> LanSharedLyricLine(line.romanized ?: "//", line.startMs, maxOf(line.startMs, line.endMs), borrowsTime = true) }
)

internal fun LanSharedPresentation.toLyrics(): Lyrics? =
    if (lyrics.isEmpty()) null else LyricsAssembler.assemble(lyrics.map { it.toEntry() }, translations.map { it.toEntry() }, romanized.map { it.toEntry() }).copy(offsetMs = lyricOffsetMs, source = LyricSource.ROOM)

private fun LanSharedLyricLine.toEntry() = LyricEntry(text, startTimeMs, endTimeMs, words?.map { WordTiming(it.startTimeMs, it.endTimeMs, it.charCount) }, translation, borrowsTime)
