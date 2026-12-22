package moe.ouom.neriplayer.ui.screen.playlist.completion

import kotlinx.coroutines.CompletableDeferred
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.CompletedTrack
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.SongCompletionQuery

internal fun video(id: Long, title: String = "【4K】晴天 周杰伦 $id") = SongItem(
    id = id, name = title, artist = "UP$id", album = "Bilibili|BV$id", albumId = 0L, durationMs = 200_000L,
    coverUrl = "https://b.test/$id.jpg", channelId = ListenTogetherChannels.BILIBILI, audioId = "$id"
)

internal fun cloudSong(id: Long, coverUrl: String? = "https://n.test/$id.jpg") = SongItem(
    id = id, name = "歌$id", artist = "歌手$id", album = "Netease专辑", albumId = 1L, durationMs = 200_000L,
    coverUrl = coverUrl, channelId = ListenTogetherChannels.NETEASE, audioId = "$id"
)

internal fun track(
    title: String = "晴天",
    confidence: EditableLyricMatchConfidence = EditableLyricMatchConfidence.HIGH,
    coverUrl: String? = "https://n.test/$title.jpg"
) = CompletedTrack(title, "周杰伦", coverUrl, 200_000L, confidence)

internal fun lyrics(
    text: String = "[00:01.00]故事的小黄花",
    confidence: EditableLyricMatchConfidence = EditableLyricMatchConfidence.HIGH,
    timelineFits: Boolean = true,
    coverUrl: String? = null
) = CompletedLyrics(
    text, null, EditableLyricMatchSource.QQ_MUSIC, "qq-$text", "晴天", "周杰伦", coverUrl, confidence, hasWordTiming = false, timelineFits
)

internal class FakePorts(
    private val tracks: (SongCompletionQuery) -> List<CompletedTrack> = { listOf(track()) },
    private val lyrics: (CompletedTrack) -> List<CompletedLyrics> = { listOf(lyrics("[00:01.00]${it.title}")) },
    private val timing: (List<CompletedLyrics>) -> SongLyricTiming = { SongLyricTiming.Unavailable },
    private val listens: Boolean = false,
    private val saved: (SongItem) -> SongItem = { it }
) : SongCompletionPorts {
    val queries = mutableListOf<SongCompletionQuery>()
    val listened = mutableListOf<Long>()
    val written = mutableListOf<Pair<Long, SongCompletion>>()
    val failing = mutableSetOf<Long>()

    /** 和它一起存的都会存不成 */
    val breaking = mutableSetOf<Long>()
    val batches = mutableListOf<Int>()
    var finished: Pair<Int, Int>? = null
    var options: SongCompletionOptions? = null

    /** 不为空时，查找和保存停在这里 */
    var gate: CompletableDeferred<Unit>? = null

    /** 每次找歌之前先做 */
    var beforeTracks: suspend (SongCompletionQuery) -> Unit = {}

    /** 不为空时，听歌声停在这里 */
    var hearing: CompletableDeferred<Unit>? = null

    override suspend fun canListen() = listens
    override suspend fun withSaved(songs: List<SongItem>) = songs.map(saved)
    override suspend fun findTracks(query: SongCompletionQuery): List<CompletedTrack> {
        gate?.await()
        beforeTracks(query)
        queries += query
        return tracks(query)
    }

    override suspend fun findLyrics(query: SongCompletionQuery, track: CompletedTrack, preferWordTimed: Boolean): List<CompletedLyrics> {
        gate?.await()
        return lyrics(track)
    }

    override suspend fun timeLyrics(song: SongItem, candidates: List<CompletedLyrics>): SongLyricTiming {
        listened += song.id
        hearing?.await()
        return timing(candidates)
    }

    override suspend fun save(songs: List<Pair<SongItem, SongCompletion>>): List<Boolean> {
        gate?.await()
        batches += songs.size
        check(songs.none { it.first.id in breaking }) { "disk full" }
        return songs.map { (song, completion) ->
            (song.id !in failing).also { stored -> if (stored) written += song.id to completion }
        }
    }

    override fun notifyFinished(saved: Int, failed: Int) {
        finished = saved to failed
    }

    override fun loadOptions() = options
    override fun saveOptions(options: SongCompletionOptions) {
        this.options = options
    }
}
