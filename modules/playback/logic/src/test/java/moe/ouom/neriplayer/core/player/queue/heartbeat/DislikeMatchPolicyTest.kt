package moe.ouom.neriplayer.core.player.queue.heartbeat

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 「不喜欢」条目与播放中和候选歌曲的匹配判定。
 *
 * 判定放在 `playback/logic` 而不是 `playback/runtime`：这里不依赖平台与网络，
 * 可以直接单测；runtime 只负责取数据快照并调用本判定，口径不会分裂。
 */
class DislikeMatchPolicyTest {

    @Test
    fun `song entry matches the same identity key`() {
        val song = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = DislikeEntry(identityKeyOf(song), DislikeKind.SONG)

        assertSame(entry, matchBlockingEntry(listOf(entry), song, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `song entry does not match a different id`() {
        val disliked = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val other = song(id = 2L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = DislikeEntry(identityKeyOf(disliked), DislikeKind.SONG)

        assertNull(matchBlockingEntry(listOf(entry), other, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `artist entry matches every song of that artist`() {
        val entry = DislikeEntry(
            key = artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")),
            kind = DislikeKind.ARTIST,
        )
        val anotherSong = song(id = 3L, name = "海鸥", artist = "逃跑计划")

        assertSame(entry, matchBlockingEntry(listOf(entry), anotherSong, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `artist entry does not match another artist`() {
        val entry = DislikeEntry(
            key = artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")),
            kind = DislikeKind.ARTIST,
        )
        val other = song(id = 3L, name = "夜曲", artist = "周杰伦")

        assertNull(matchBlockingEntry(listOf(entry), other, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `permanent artist entry keeps blocking before and after long time`() {
        val entry = DislikeEntry(
            key = artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")),
            kind = DislikeKind.ARTIST,
            permanent = true,
        )
        val target = song(id = 3L, name = "海鸥", artist = "逃跑计划")

        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 0L, defaultSuppressCount = 2))
        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = Long.MAX_VALUE / 4, defaultSuppressCount = 2))
    }

    @Test
    fun `expired entry no longer matches`() {
        val song = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = DislikeEntry(
            key = identityKeyOf(song),
            kind = DislikeKind.SONG,
            blockUntilMs = 1_000L,
        )

        assertNull(matchBlockingEntry(listOf(entry), song, nowMs = 1_000L, defaultSuppressCount = 2))
    }

    @Test
    fun `returns the first matching entry when several apply`() {
        val song = song(id = 1L, name = "海鸥", artist = "逃跑计划")
        val artistEntry = DislikeEntry(
            key = artistKeyOf(song),
            kind = DislikeKind.ARTIST,
            permanent = true,
            createdAtMs = 1L,
        )
        val songEntry = DislikeEntry(
            key = identityKeyOf(song),
            kind = DislikeKind.SONG,
            permanent = true,
            createdAtMs = 2L,
        )

        assertEquals(artistEntry, matchBlockingEntry(listOf(artistEntry, songEntry), song, 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `empty entry list never matches`() {
        assertNull(matchBlockingEntry(emptyList(), song(1L, "任意", "任意"), nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `A2 entry without explicit suppress count follows default and matches until used up`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val entry = DislikeEntry(identityKeyOf(target), DislikeKind.SONG, suppressUsed = 1)

        // null 表示跟随全局默认 2：已用 1 次仍拦截
        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 0L, defaultSuppressCount = 2))
        // 全局默认 1：已用 1 次即失效
        assertNull(matchBlockingEntry(listOf(entry), target, nowMs = 0L, defaultSuppressCount = 1))
    }

    private fun song(id: Long, name: String, artist: String): SongItem = SongItem(
        id = id,
        name = name,
        artist = artist,
        album = "",
        // SongItem 的 albumId / durationMs / coverUrl 没有默认值，测试构造必须补齐；
        // 这三个字段只参与展示，不影响身份键与匹配判定。
        albumId = 0L,
        durationMs = 0L,
        coverUrl = null,
    )

    private fun identityKeyOf(song: SongItem): String =
        HeartbeatSongIdentity.identityKey(song)

    private fun artistKeyOf(song: SongItem): String = song.artistIdentityKey()
}