package moe.ouom.neriplayer.core.player.heartbeat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

/** 一份放在内存里的名单，写回的次数和放行提示都记下来 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DislikesFixture(vararg entries: DislikeEntry) {
    private val scope = TestScope(StandardTestDispatcher())
    val entries = MutableStateFlow(entries.toList())
    val enabled = MutableStateFlow(true)
    val rejected = mutableListOf<Set<DislikeEntryRevision>>()
    val notices = mutableListOf<Pair<SongItem, DislikeEntry>>()
    var shared = false
    var now = 0L
    var blockingChanges = 0
    var onMoreBlocked: () -> Unit = {}
    var recordFailure: Exception? = null
    val dislikes = PlaybackDislikes(
        this.entries, enabled, scope,
        record = { rejected, released ->
            recordFailure?.let { throw it }
            this.rejected += rejected
            this.entries.value.filter { it.revision in released }
        },
        queueIsShared = { shared }, onReleased = { song, entry -> notices += song to entry },
        onBlockingChanged = { more ->
            blockingChanges++
            if (more) onMoreBlocked()
        }, nowMs = { now }
    )

    init {
        settle()
    }

    fun settle() = scope.runCurrent()

    /** 播放一个列表，从 [song] 开始 */
    fun start(song: SongItem) = dislikes.onStarting(song, dislikes.takeOpening())

    fun advance(ms: Long) {
        now += ms
        scope.advanceTimeBy(ms)
        settle()
    }

    /** [block] 期间切歌看这份名单 */
    inline fun installedDuring(block: () -> Unit) {
        PlaybackDislikes.installed = dislikes
        try {
            block()
            settle()
        } finally {
            PlaybackDislikes.installed = null
        }
    }
}

internal fun dislikedSong(song: SongItem, count: Int? = null, used: Int = 0) =
    DislikeEntry(HeartbeatSongIdentity.identityKey(song), DislikeKind.SONG, count, used, permanent = count == null)

internal fun dislikedArtist(name: String, count: Int? = null) =
    DislikeEntry("artist:$name", DislikeKind.ARTIST, count, permanent = count == null)

internal fun queuedSong(id: Long, artist: String = "Artist") =
    SongItem(id, "Song $id", artist, "", 0L, 60_000L, null, channelId = "netease")
