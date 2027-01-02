package moe.ouom.neriplayer.core.player.queue.heartbeat

import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.dislikeSongKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 「不喜欢」记录与播放中和候选歌曲的匹配判定。
 *
 * 判定放在 `playback/logic` 而不是 `playback/runtime`：这里不依赖平台与网络，
 * 可以直接单测；runtime 只负责取数据快照、映射成 [DislikeBlockingRule] 建好 [DislikeRuleIndex]，
 * 心动补歌、电台补歌和切歌都问它，口径不会分裂。
 */
class DislikeMatchPolicyTest {

    @Test
    fun `song entry matches the same identity key`() {
        val song = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = rule(identityKeyOf(song), DislikeTarget.SONG)

        assertSame(entry, matchBlockingEntry(listOf(entry), song, nowMs = 0L))
    }

    @Test
    fun `a song marked by an older version is still skipped`() {
        val entry = rule("39175763|netease|", DislikeTarget.SONG)
        val fromPlaylist = song(id = 39175763L, name = "海鸥", artist = "逃跑计划").copy(channelId = "netease")
        val fromStats = fromPlaylist.copy(sourceStableKey = "39175763|netease|")

        assertSame(entry, matchBlockingEntry(listOf(entry), fromPlaylist, nowMs = 0L))
        assertSame(entry, matchBlockingEntry(listOf(entry), fromStats, nowMs = 0L))
        assertNull(matchBlockingEntry(listOf(entry), fromPlaylist.copy(id = 1L), nowMs = 0L))
    }

    @Test
    fun `a song marked by its name is found when the name is a number`() {
        val song = song(id = -5L, name = "123", artist = "A|B")
        val entry = rule(HeartbeatSongIdentity.identityKey(song), DislikeTarget.SONG)
        assertSame(entry, matchBlockingEntry(listOf(entry), song, nowMs = 0L))
    }

    @Test
    fun `song entry does not match a different id`() {
        val disliked = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val other = song(id = 2L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = rule(identityKeyOf(disliked), DislikeTarget.SONG)

        assertNull(matchBlockingEntry(listOf(entry), other, nowMs = 0L))
    }

    @Test
    fun `artist entry matches every song of that artist`() {
        val entry = rule(artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")), DislikeTarget.ARTIST)
        val anotherSong = song(id = 3L, name = "海鸥", artist = "逃跑计划")

        assertSame(entry, matchBlockingEntry(listOf(entry), anotherSong, nowMs = 0L))
    }

    @Test
    fun `artist entry does not match another artist`() {
        val entry = rule(artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")), DislikeTarget.ARTIST)
        val other = song(id = 3L, name = "夜曲", artist = "周杰伦")

        assertNull(matchBlockingEntry(listOf(entry), other, nowMs = 0L))
    }

    @Test
    fun `permanent artist entry keeps blocking before and after long time`() {
        val entry = rule(
            artistKeyOf(song(id = 9L, name = "任意", artist = "逃跑计划")),
            DislikeTarget.ARTIST,
            permanent = true,
        )
        val target = song(id = 3L, name = "海鸥", artist = "逃跑计划")

        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 0L))
        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = Long.MAX_VALUE / 4))
    }

    @Test
    fun `expired entry no longer matches`() {
        val song = song(id = 1L, name = "夜空中最亮的星", artist = "逃跑计划")
        val entry = rule(identityKeyOf(song), DislikeTarget.SONG, blockUntilMs = 1_000L)

        assertNull(matchBlockingEntry(listOf(entry), song, nowMs = 1_000L))
    }

    @Test
    fun `returns the first matching entry when several apply`() {
        val song = song(id = 1L, name = "海鸥", artist = "逃跑计划")
        val artistEntry = rule(artistKeyOf(song), DislikeTarget.ARTIST, permanent = true)
        val songEntry = rule(identityKeyOf(song), DislikeTarget.SONG, permanent = true)

        assertEquals(artistEntry, matchBlockingEntry(listOf(artistEntry, songEntry), song, 0L))
    }

    @Test
    fun `empty entry list never matches`() {
        assertNull(matchBlockingEntry(emptyList(), song(1L, "任意", "任意"), nowMs = 0L))
    }

    @Test
    fun `legacy entry with no strategy continues to block after any number of skips`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val entry = rule(identityKeyOf(target), DislikeTarget.SONG, suppressUsed = 50)

        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = Long.MAX_VALUE))
    }

    @Test
    fun `date only entry stays blocking until its deadline`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val entry = rule(identityKeyOf(target), DislikeTarget.SONG, suppressUsed = 50, blockUntilMs = 10_000L)

        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 9_999L))
        assertNull(matchBlockingEntry(listOf(entry), target, nowMs = 10_000L))
        assertEquals("the rule still says which song it is about", listOf(entry), DislikeRuleIndex(listOf(entry)).matching(target))
    }

    @Test
    fun `count only entry stops blocking at the limit`() {
        val target = song(id = 1L, name = "夜曲", artist = "周杰伦")
        val entry = rule(identityKeyOf(target), DislikeTarget.SONG, suppressCount = 3, suppressUsed = 2)

        assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = Long.MAX_VALUE))
        assertNull(matchBlockingEntry(listOf(entry.copy(suppressUsed = 3)), target, nowMs = 0L))
    }

    @Test
    fun `artist entry matches each collaborator by id and normalized name`() {
        val target = song(1L, "Collab", "First / Second").copy(
            neteaseArtists = listOf(NeteaseArtistSummary(22L, " Second "), NeteaseArtistSummary(11L, "First")),
        )

        for (key in listOf("netease-artist:11", "netease-artist:22", "artist:first", "artist:second")) {
            val entry = rule(key, DislikeTarget.ARTIST)
            assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 0L))
        }
    }

    @Test
    fun `artist entry falls back to individual slash separated names and accepts the legacy combined key`() {
        val target = song(1L, "Collab", "  First /  / Second ")
        val legacyKey = target.artistIdentityKey()

        for (key in listOf("artist:first", "artist:second", legacyKey)) {
            val entry = rule(key, DislikeTarget.ARTIST)
            assertSame(entry, matchBlockingEntry(listOf(entry), target, nowMs = 0L))
        }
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

        val unused = entry.copy(suppressUsed = 0)

        assertSame(unused, matchBlockingEntry(listOf(unused), target, nowMs = 1L))
        assertNull(matchBlockingEntry(listOf(entry), target, nowMs = 1L))
        assertNull(matchBlockingEntry(listOf(unused), target, nowMs = 10_000L))
        val permanent = entry.copy(permanent = true)
        assertSame(permanent, matchBlockingEntry(listOf(permanent), target, nowMs = 10_000L))
    }

    @Test
    fun `an index lists every rule about a song in the given order and nothing else`() {
        val target = song(id = 1L, name = "海鸥", artist = "逃跑计划 / 周杰伦")
        val spent = rule(identityKeyOf(target), DislikeTarget.SONG, suppressCount = 1, suppressUsed = 1)
        val first = rule("artist:周杰伦", DislikeTarget.ARTIST)
        val second = rule("artist:逃跑计划", DislikeTarget.ARTIST)
        // 歌曲键和歌手键各查各的，同样的文本换一种身份就不算命中
        val otherKind = rule(identityKeyOf(target), DislikeTarget.ARTIST)
        val index = DislikeRuleIndex(listOf(spent, first, otherKind, second))

        assertEquals(listOf(spent, first, second), index.matching(target))
        assertSame("a spent rule does not hide the next one", first, index.blocking(target, nowMs = 0L))
        assertEquals(emptyList<TestRule>(), index.matching(song(id = 2L, name = "海鸥", artist = "别人")))
        assertEquals(listOf(false, true), listOf(index.isEmpty, DislikeRuleIndex(emptyList<TestRule>()).isEmpty))
    }

    private fun matchBlockingEntry(rules: List<TestRule>, song: SongItem, nowMs: Long): TestRule? =
        DislikeRuleIndex(rules).blocking(song, nowMs)

    @Test
    fun `the next deadline is the earliest one still ahead`() {
        val rules = listOf(rule("a", DislikeTarget.SONG, blockUntilMs = 3_000L), rule("b", DislikeTarget.ARTIST, blockUntilMs = 1_000L))
        assertEquals(1_000L, DislikeRuleIndex(rules).nextDeadline(999L))
        assertEquals(3_000L, DislikeRuleIndex(rules).nextDeadline(1_000L))
        assertEquals(Long.MAX_VALUE, DislikeRuleIndex(rules).nextDeadline(3_000L))
        assertEquals(Long.MAX_VALUE, DislikeRuleIndex(emptyList<TestRule>()).nextDeadline(0L))
    }

    @Test
    fun `an artist marked by number is found by name in songs that lost the number`() {
        val entry = rule("netease-artist:11", DislikeTarget.ARTIST, permanent = true).copy(artistNameKey = "artist:first")
        val nameless = rule("netease-artist:12", DislikeTarget.ARTIST, permanent = true)
        val rules = listOf(nameless, entry)
        val restored = song(1L, "Song", "Second / first").copy(channelId = "netease")

        assertSame(entry, matchBlockingEntry(rules, restored, 0L))
        assertNull(matchBlockingEntry(rules, restored.copy(artist = "Second"), 0L))
        val slashed = rule("netease-artist:13", DislikeTarget.ARTIST, permanent = true).copy(artistNameKey = "artist:ac/dc")
        assertSame(slashed, matchBlockingEntry(listOf(slashed), restored.copy(artist = "Queen / AC/DC"), 0L))
        val partOfIt = rule("netease-artist:14", DislikeTarget.ARTIST, permanent = true).copy(artistNameKey = "artist:dc")
        assertNull("DC is somebody else", matchBlockingEntry(listOf(partOfIt), restored.copy(artist = "AC/DC"), 0L))
        assertSame(partOfIt, matchBlockingEntry(listOf(partOfIt), restored.copy(artist = "Queen / DC"), 0L))
        val namesake = restored.copy(neteaseArtists = listOf(NeteaseArtistSummary(id = 99L, name = "First")))
        assertNull("another artist with the same name", matchBlockingEntry(rules, namesake, 0L))
        assertNull("the number says nothing about other sources", matchBlockingEntry(rules, restored.copy(channelId = "local"), 0L))
    }

    /** 测试替身：只承载判定需要的字段，与运行时的映射结构等价。 */
    private data class TestRule(
        override val keys: Set<String>,
        override val target: DislikeTarget,
        override val suppressCount: Int? = null,
        override val suppressUsed: Int = 0,
        override val blockUntilMs: Long? = null,
        override val permanent: Boolean = false,
        override val artistNameKey: String? = null,
    ) : DislikeBlockingRule

    private fun rule(
        key: String,
        target: DislikeTarget,
        suppressCount: Int? = null,
        suppressUsed: Int = 0,
        blockUntilMs: Long? = null,
        permanent: Boolean = false,
    ) = TestRule(
        if (target == DislikeTarget.SONG) dislikeSongKeys(key) else setOf(key),
        target, suppressCount, suppressUsed, blockUntilMs, permanent
    )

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
