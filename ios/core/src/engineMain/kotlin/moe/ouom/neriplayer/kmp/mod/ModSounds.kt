package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlin.concurrent.Volatile
import moe.ouom.neriplayer.data.model.extension.ModQualityKey
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModFiles

/** 模组那边沿用网易云的档位键 */
internal val AudioQuality.forMods: String
    get() = when (this) {
        AudioQuality.LOW, AudioQuality.STANDARD -> "standard"
        AudioQuality.HIGHER, AudioQuality.HIGH -> "exhigh"
        AudioQuality.LOSSLESS -> "lossless"
        else -> "hires"
    }

internal val qualitiesForMods = mapOf(
    "standard" to AudioQuality.STANDARD, "exhigh" to AudioQuality.HIGH, "lossless" to AudioQuality.LOSSLESS, "hires" to AudioQuality.HIRES
)

/** 播放和下载从模组拿地址。地址里的模组标识要原样留着，取文件时凭它核对这个模组能去哪里 */
internal class ModSounds(
    private val audio: ModAudio, private val files: ModFiles, private val songs: SongBridge, private val now: () -> Long,
    /** 现在按哪一种网络挑音质 */
    private val streaming: () -> ModQualityUse = { ModQualityUse.Stream }
) {
    /** 最近放不了的歌各是什么原因。播放器只记得错误的种类，说给用户听还要这句话 */
    @Volatile
    private var troubles = emptyList<Pair<String, ModTrouble>>()

    fun trouble(song: Song): ModTrouble? = troubles.lastOrNull { it.first == song.key }?.second

    /** 来源在原因旁边给的按钮 */
    @Volatile
    private var actions = emptyList<Pair<String, ModFollow>>()

    fun action(song: Song): ModFollow? = actions.lastOrNull { it.first == song.key }?.second

    /** 能放，但来源有话要说 */
    class Note(val text: String, val follow: ModFollow?)

    @Volatile
    private var notes = emptyList<Pair<String, Note>>()

    fun note(song: Song): Note? = notes.lastOrNull { it.first == song.key }?.second

    /** 最近只给了试听，或者来源说了为什么不能放的歌 */
    @Volatile
    private var limits = emptyList<Pair<String, PlaybackLimit>>()

    /** 平台的歌只知道是不是试听，模组的歌还会说明原因 */
    fun limit(song: Song, stream: ResolvedStream?): PlaybackLimit? = when {
        stream != null && !stream.isPreview -> null
        else -> limits.lastOrNull { it.first == song.key }?.second ?: stream?.let { PlaybackLimit(PlaybackLimit.Kind.Preview) }
    }

    /** 模组自己的歌 */
    suspend fun resolve(song: Song, quality: AudioQuality, reason: ModUrlReason = ModUrlReason.Play): ResolvedStream {
        val item = songs.item(song)
        val use = if (reason == ModUrlReason.Download) ModQualityUse.Download else streaming()
        return try {
            modGuarded {
                val stream = audio.resolve(item, audio.qualityFor(item, quality.forMods, use), ModUrlRequest(reason))
                noteLimit(song, stream.preview?.let { PlaybackLimit(PlaybackLimit.Kind.Preview, message = stream.notice, preview = it) })
                if (reason != ModUrlReason.Download) notes = notes.with(song, stream.notice?.let { Note(it, stream.action?.let(::ModFollow)) })
                playable(stream)
            }
        } catch (error: NeriException) {
            val refusal = error.cause as? ModSongRefusedException
            refusal?.let { noteLimit(song, it.limit) }
            actions = actions.with(song, refusal?.action?.let(::ModFollow))
            error.trouble?.let { trouble ->
                val told = if (trouble.kind == ModTroubleKind.OTHER) trouble.copy(kind = ModTroubleKind.UNPLAYABLE) else trouble
                troubles = troubles.takeLast(MAX_TROUBLES) + (song.key to told)
            }
            throw error
        }
    }

    private fun noteLimit(song: Song, limit: PlaybackLimit?) {
        limits = limits.with(song, limit)
    }

    /** 每首歌只留最近的一条，[value] 为空就是去掉 */
    private fun <T> List<Pair<String, T>>.with(song: Song, value: T?): List<Pair<String, T>> {
        val others = filterNot { it.first == song.key }
        return if (value == null) others else others.takeLast(MAX_TROUBLES) + (song.key to value)
    }

    /** 用户为这个音源单独选了自有的档位时是 null，这时存下来的那份不知道够不够好，要先问来源 */
    fun wanted(song: Song, general: AudioQuality): AudioQuality? {
        val key = audio.qualityFor(songs.look(song), general.forMods, streaming())
        return if (key == general.forMods) general else qualitiesForMods[key]
    }

    /** 模组自己的歌带的歌词，没有时为空 */
    suspend fun lyrics(song: Song): LyricTexts? =
        audio.lyrics(songs.item(song))?.let { LyricTexts(it.lyric, it.translated.orEmpty(), it.romanized.orEmpty()) }

    /** 给平台的歌换源。没有模组能换时只做一次内存判断，换不到就当没问过 */
    suspend fun replacement(song: Song, quality: AudioQuality, unavailable: Boolean): ResolvedStream? {
        val item = songs.item(song)
        if (!audio.canReplace(item, unavailable)) return null
        return try {
            audio.replace(item, quality.forMods, unavailable)?.let(::playable)?.copy(replacement = Platform.MOD)
        } catch (_: IOException) {
            null
        }
    }

    private fun playable(stream: ModStream): ResolvedStream {
        val all = listOf(stream.url) + stream.candidateUrls
        // 有整个文件的地址就不用播放列表：那要把所有分片都接完才放得了
        val (lists, whole) = all.partition { it in stream.playlistUrls }
        val usable = whole.ifEmpty { lists }
        val file = usable.first()
        files.remember(file, usable.drop(1))
        val extension = if (whole.isEmpty()) "aac" else extensionOf(file.substringBefore('#').substringBefore('?'), stream.mimeType)
        return ResolvedStream(
            url = file, mimeType = stream.mimeType.takeIf { whole.isNotEmpty() }, fileExtension = extension,
            // 同一首歌换了来路就不是同一个文件，不能接着用上次的缓存
            cacheKey = "${stream.cacheKey}-${stream.origin}", bitrateKbps = stream.format.bitrateKbps ?: 0, isPreview = stream.preview != null,
            quality = qualitiesForMods[stream.quality], levelId = ModQualityKey.idOf(stream.quality),
            levelName = stream.choices.firstOrNull { it.key == stream.quality }?.title, resolvedAtMs = now()
        )
    }

    private fun extensionOf(path: String, type: String?): String {
        val written = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        if (written in extensions) return written
        return types.entries.firstOrNull { it.key in type.orEmpty().lowercase() }?.value ?: "mp3"
    }

    private companion object {
        const val MAX_TROUBLES = 50
        val extensions = setOf("mp3", "flac", "m4a", "aac", "mp4", "wav", "ogg", "opus")
        val types = mapOf("flac" to "flac", "mp4" to "m4a", "aac" to "aac", "wav" to "wav", "ogg" to "ogg")
    }
}
