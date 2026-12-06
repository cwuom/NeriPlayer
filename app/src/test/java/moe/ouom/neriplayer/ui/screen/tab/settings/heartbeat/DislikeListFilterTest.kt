package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「不喜欢名单」二级页的筛选、排序与搜索逻辑。
 *
 * 这部分拆成纯函数而不是塞进 ViewModel：Compose 状态机需要 Robolectric 才能跑，
 * 而列表如何被筛选、排序、匹配搜索词才是真正容易出错的地方，纯函数可以直接单测。
 *
 * 失效条目的归属是本类测试的重点：它只能出现在「失效」分类，
 * 且不得混进其余四个分类，否则用户会在「全部」里看到一堆已经无效的记录。
 */
class DislikeListFilterTest {

    // ---------- 分类筛选 ----------

    @Test
    fun `all excludes expired entries but keeps every active policy`() {
        val permanent = item(songEntry("a").copy(permanent = true))
        val suppressed = item(songEntry("b").copy(suppressCount = 3, suppressUsed = 1))
        val dateBlocked = item(songEntry("c").copy(blockUntilMs = NOW + DAY))
        val expired = item(songEntry("d").copy(suppressCount = 2, suppressUsed = 2))

        val result = applyFilter(listOf(permanent, suppressed, dateBlocked, expired), DislikeFilter.ALL, NOW, 2)

        assertEquals(listOf("a", "b", "c"), result.map { it.entry.key })
    }

    @Test
    fun `permanent filter keeps only permanent entries regardless of expiry fields`() {
        val permanent = item(songEntry("a").copy(permanent = true, suppressUsed = 99))
        val suppressed = item(songEntry("b").copy(suppressCount = 3))

        val result = applyFilter(listOf(permanent, suppressed), DislikeFilter.PERMANENT, NOW, 2)

        assertEquals(listOf("a"), result.map { it.entry.key })
    }

    @Test
    fun `suppress filter excludes expired entries`() {
        val active = item(songEntry("a").copy(suppressCount = 5, suppressUsed = 1))
        val exhausted = item(songEntry("b").copy(suppressCount = 2, suppressUsed = 2))

        val result = applyFilter(listOf(active, exhausted), DislikeFilter.SUPPRESS, NOW, 2)

        assertEquals(listOf("a"), result.map { it.entry.key })
    }

    @Test
    fun `A4 suppress filter includes entries following global default but excludes date only`() {
        val legacy = item(songEntry("a").copy(suppressUsed = 1))
        val explicit = item(songEntry("b").copy(suppressCount = 3, suppressUsed = 0))
        val dateOnly = item(songEntry("c").copy(blockUntilMs = NOW + DAY))

        val result = applyFilter(listOf(legacy, explicit, dateOnly), DislikeFilter.SUPPRESS, NOW, 2)

        assertEquals(setOf("a", "b"), result.map { it.entry.key }.toSet())
    }

    @Test
    fun `date filter excludes expired entries`() {
        val active = item(songEntry("a").copy(blockUntilMs = NOW + DAY))
        val expired = item(songEntry("b").copy(blockUntilMs = NOW - DAY))

        val result = applyFilter(listOf(active, expired), DislikeFilter.DATE, NOW, 2)

        assertEquals(listOf("a"), result.map { it.entry.key })
    }

    @Test
    fun `expired filter keeps both suppress exhausted and date expired entries`() {
        val suppressExhausted = item(songEntry("a").copy(suppressCount = 1, suppressUsed = 1))
        val dateExpired = item(songEntry("b").copy(blockUntilMs = NOW - DAY))
        val active = item(songEntry("c").copy(suppressCount = 5))

        val result = applyFilter(listOf(suppressExhausted, dateExpired, active), DislikeFilter.EXPIRED, NOW, 2)

        assertEquals(setOf("a", "b"), result.map { it.entry.key }.toSet())
    }

    @Test
    fun `expired filter never contains permanent entries`() {
        val permanent = item(songEntry("a").copy(permanent = true))

        val result = applyFilter(listOf(permanent), DislikeFilter.EXPIRED, NOW, 2)

        assertEquals(emptyList<String>(), result.map { it.entry.key })
    }

    @Test
    fun `legacy entry without policy follows default count and is not expired when default is high`() {
        val legacy = item(songEntry("a").copy(suppressUsed = 1))

        // 默认 3 次、已用 1 次 → 仍有效
        assertEquals(listOf("a"), applyFilter(listOf(legacy), DislikeFilter.ALL, NOW, 3).map { it.entry.key })
        // 默认 1 次、已用 1 次 → 失效
        assertEquals(emptyList<String>(), applyFilter(listOf(legacy), DislikeFilter.ALL, NOW, 1).map { it.entry.key })
    }

    // ---------- 排序 ----------

    @Test
    fun `sort by created time descending puts newest first`() {
        val older = item(songEntry("a").copy(createdAtMs = 100L))
        val newer = item(songEntry("b").copy(createdAtMs = 200L))

        val result = sortItems(
            listOf(older, newer),
            DislikeSortOrder(DislikeSortField.CREATED_TIME, descending = true),
        )

        assertEquals(listOf("b", "a"), result.map { it.entry.key })
    }

    @Test
    fun `sort by name follows collation order`() {
        val alpha = item(songEntry("a"), name = "阿尔法")
        val beta = item(songEntry("b"), name = "贝塔")

        val result = sortItems(
            listOf(beta, alpha),
            DislikeSortOrder(DislikeSortField.NAME, descending = false),
        )

        assertEquals(listOf("a", "b"), result.map { it.entry.key })
    }

    @Test
    fun `C2 suppress count sorting keeps unset entries last in both directions`() {
        val none = item(songEntry("none"))
        val small = item(songEntry("small").copy(suppressCount = 1))
        val large = item(songEntry("large").copy(suppressCount = 8))

        val desc = sortItems(
            listOf(none, small, large),
            DislikeSortOrder(DislikeSortField.SUPPRESS_COUNT, descending = true),
        )
        val asc = sortItems(
            listOf(none, small, large),
            DislikeSortOrder(DislikeSortField.SUPPRESS_COUNT, descending = false),
        )

        assertEquals(listOf("large", "small", "none"), desc.map { it.entry.key })
        assertEquals(listOf("small", "large", "none"), asc.map { it.entry.key })
    }

    @Test
    fun `sort by suppress count puts larger counts first and unset entries last`() {
        val small = item(songEntry("a").copy(suppressCount = 1))
        val large = item(songEntry("b").copy(suppressCount = 8))
        val none = item(songEntry("c"))

        val result = sortItems(
            listOf(small, large, none),
            DislikeSortOrder(DislikeSortField.SUPPRESS_COUNT, descending = true),
        )

        assertEquals(listOf("b", "a", "c"), result.map { it.entry.key })
    }

    // ---------- 搜索 ----------

    @Test
    fun `search matches name and subtitle`() {
        val byName = item(songEntry("a"), name = "夜空中最亮的星", subtitle = "逃跑计划")
        val byArtist = item(songEntry("b"), name = "海鸥", subtitle = "逃跑计划")
        val other = item(songEntry("c"), name = "夜曲", subtitle = "周杰伦")

        val result = searchItems(listOf(byName, byArtist, other), "逃跑")

        assertEquals(setOf("a", "b"), result.map { it.entry.key }.toSet())
    }

    @Test
    fun `blank query returns every item unchanged`() {
        val items = listOf(item(songEntry("a")), item(songEntry("b")))

        assertEquals(items, searchItems(items, "   "))
    }

    // ---------- 完整管线 ----------

    @Test
    fun `combined pipeline filters then searches then sorts`() {
        val kept = item(
            songEntry("a").copy(suppressCount = 2, suppressUsed = 0, createdAtMs = 100L),
            name = "海鸥",
            subtitle = "逃跑计划",
        )
        val filteredOut = item(
            songEntry("b").copy(permanent = true, createdAtMs = 300L),
            name = "海鸥",
            subtitle = "逃跑计划",
        )
        val searchedOut = item(
            songEntry("c").copy(suppressCount = 4, createdAtMs = 200L),
            name = "夜曲",
            subtitle = "周杰伦",
        )

        val result = buildVisibleItems(
            items = listOf(kept, filteredOut, searchedOut),
            query = "海鸥",
            filter = DislikeFilter.SUPPRESS,
            sort = DislikeSortOrder(DislikeSortField.CREATED_TIME, descending = true),
            nowMs = NOW,
            defaultSuppressCount = 2,
        )

        assertEquals(listOf("a"), result.map { it.entry.key })
    }

    @Test
    fun `artist entries and song entries remain distinguishable`() {
        val song = item(songEntry("a"))
        val artist = item(artistEntry("b"))

        assertEquals(DislikeKind.SONG, song.entry.kind)
        assertEquals(DislikeKind.ARTIST, artist.entry.kind)
    }

    private fun item(
        entry: DislikeEntry,
        name: String = entry.key,
        subtitle: String = "",
    ) = DislikeListItem(entry = entry, name = name, subtitle = subtitle, coverUrl = null)

    private fun songEntry(key: String) = DislikeEntry(key = key, kind = DislikeKind.SONG)

    private fun artistEntry(key: String) = DislikeEntry(key = key, kind = DislikeKind.ARTIST)

    private companion object {
        const val NOW = 1_000_000L
        const val DAY = 24L * 60L * 60L * 1000L
    }
}