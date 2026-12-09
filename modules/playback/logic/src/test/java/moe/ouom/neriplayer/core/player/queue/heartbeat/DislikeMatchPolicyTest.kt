package moe.ouom.neriplayer.core.player.queue.heartbeat

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 「不喜欢」记录与播放中和候选歌曲的匹配判定。
 *
 * 判定放在 `playback/logic` 而不是 `playback/runtime`：这里不依赖平台与网络，
 * 可以直接单测；runtime 只负责取数据快照、映射成 [DislikeBlockingRule] 后调用，
 * 口径不会分裂。
 */
class DislikeMatchPolicyTest {

    @Test
    fun `song entry matches the same identity key`() {
        val song = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = rule(identityKeyOf(song), DislikeTarget.SONG)

        assertSame(entry, matchBlockingEntry(listOf(entry), song, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `song entry does not match a different id`() {
        val disliked = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val other = song(id = 2L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = rule(identityKeyOf(disliked), DislikeTarget.SONG)

        assertNull(matchBlockingEntry(listOf(entry), other, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `artist entry matches every song of that artist`() {
        val entry = rule(artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")), DislikeTarget.ARTIST)
        val anotherSong = song(id = 3L, name = "海鸥", artist = "逃跑计划")

        assertSame(entry, matchBlockingEntry(listOf(entry), anotherSong, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `artist entry does not match another artist`() {
        val entry = rule(artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")), DislikeTarget.ARTIST)
        val other = song(id = 3L, name = "夜曲", artist = "周杰伦")

        assertNull(matchBlockingEntry(listOf(entry), other, nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `permanent artist entry keeps blocking before and after long time`() {
        val entry = rule(
            artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")),
            DislikeTarget.ARTIST,
            permanent = true,
        )
        val target = song(id = 3L, name = "海鸥", artist = "逃跑计划")

        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 0L, defaultSuppressCount = 2))
        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = Long.MAX_VALUE / 4, defaultSuppressCount = 2))
    }

    @Test
    fun `expired entry no longer matches`() {
        val song = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = rule(identityKeyOf(song), DislikeTarget.SONG, blockUntilMs = 1_000L)

        assertNull(matchBlockingEntry(listOf(entry), song, nowMs = 1_000L, defaultSuppressCount = 2))
    }

    @Test
    fun `returns the first matching entry when several apply`() {
        val song = song(id = 1L, name = "海鸥", artist = "逃跑计划")
        val artistEntry = rule(artistKeyOf(song), DislikeTarget.ARTIST, permanent = true)
        val songEntry = rule(identityKeyOf(song), DislikeTarget.SONG, permanent = true)

        assertEquals(artistEntry, matchBlockingEntry(listOf(artistEntry, songEntry), song, 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `empty entry list never matches`() {
        assertNull(matchBlockingEntry(emptyList(), song(1L, "任意", "任意"), nowMs = 0L, defaultSuppressCount = 2))
    }

    @Test
    fun `A2 entry without explicit suppress count follows default and matches until used up`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val entry = rule(identityKeyOf(target), DislikeTarget.SONG, suppressUsed = 1)

        // null 表示跟随全局默认 2：已用 1 次仍拦截
        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 0L, defaultSuppressCount = 2))
        // 全局默认 1：已用 1 次即失效
        assertNull(matchBlockingEntry(listOf(entry), target, nowMs = 0L, defaultSuppressCount = 1))
    }

    @Test
    fun `date only entry stays blocking until its deadline regardless of default count`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val entry = rule(identityKeyOf(target), DislikeTarget.SONG, blockUntilMs = 10_000L)

        // 日期未到期：无论全局默认次数是多少都应拦截
        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 1L, defaultSuppressCount = 2))
        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 9_999L, defaultSuppressCount = 99))
        // 到期后放行
        assertNull(matchBlockingEntry(listOf(entry), target, nowMs = 10_000L, defaultSuppressCount = 2))
    }

    @Test
    fun `isDateOnlyPolicy is true only when date is set without explicit suppress count`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val key = identityKeyOf(target)

        assertEquals(true, rule(key, DislikeTarget.SONG, blockUntilMs = 10_000L).isDateOnlyPolicy)
        // 显式次数 + 日期：不是纯日期
        assertEquals(
            false,
            rule(key, DislikeTarget.SONG, suppressCount = 3, blockUntilMs = 10_000L).isDateOnlyPolicy,
        )
        // 只有次数
        assertEquals(false, rule(key, DislikeTarget.SONG, suppressCount = 3).isDateOnlyPolicy)
        // 都没有（老条目，跟随全局默认）
        assertEquals(false, rule(key, DislikeTarget.SONG).isDateOnlyPolicy)
    }

    @Test
    fun `suppress and date combined require both to still be active`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val entry = rule(
            identityKeyOf(target),
            DislikeTarget.SONG,
            suppressCount = 3,
            suppressUsed = 3,
            blockUntilMs = 10_000L,
        )

        // 次数已用尽，即使日期未到期也不再拦截
        assertNull(matchBlockingEntry(listOf(entry), target, nowMs = 1L, defaultSuppressCount = 2))
    }

    /** 测试替身：只承载判定需要的字段，与运行时的映射结构等价。 */
    private data class TestRule(
        override val key: String,
        override val target: DislikeTarget,
        override val suppressCount: Int? = null,
        override val suppressUsed: Int = 0,
        override val blockUntilMs: Long? = null,
        override val permanent: Boolean = false,
    ) : DislikeBlockingRule

    private fun rule(
        key: String,
        target: DislikeTarget,
        suppressCount: Int? = null,
        suppressUsed: Int = 0,
        blockUntilMs: Long? = null,
        permanent: Boolean = false,
    ) = TestRule(key, target, suppressCount, suppressUsed, blockUntilMs, permanent)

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