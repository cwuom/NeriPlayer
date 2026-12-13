package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 名单页的分组、统计、筛选与排序。分组必须互不重叠，概览上的数字才能和列表对上。 */
class DislikeListFilterTest {

    @Test
    fun `status groups are disjoint and follow the blocking rule`() {
        assertEquals(DislikeStatus.PERMANENT, song("a", permanent = true).statusAt(NOW))
        assertEquals(DislikeStatus.PERMANENT, song("b").statusAt(NOW))
        assertEquals(DislikeStatus.COUNT, song("c", count = 3, used = 1).statusAt(NOW))
        assertEquals(DislikeStatus.COUNT, song("d", count = 3, until = NOW + DAY).statusAt(NOW))
        assertEquals(DislikeStatus.DATE, song("e", until = NOW + DAY).statusAt(NOW))
        assertEquals(DislikeStatus.EXPIRED, song("f", count = 2, used = 2).statusAt(NOW))
        assertEquals(DislikeStatus.EXPIRED, song("g", until = NOW - 1).statusAt(NOW))
        // 次数和天数都设了时，天数先到期也算失效
        assertEquals(DislikeStatus.EXPIRED, song("h", count = 5, until = NOW - 1).statusAt(NOW))
    }

    @Test
    fun `overview counts every kind but splits status by the kind filter`() {
        val items = listOf(
            song("a", permanent = true),
            song("b", count = 2, used = 2),
            artist("artist:x", until = NOW + DAY),
        ).map { it.toListItem(NOW) }

        val all = buildOverview(items, DislikeKindFilter.ALL)
        assertEquals(2, all.songCount)
        assertEquals(1, all.artistCount)
        assertEquals(2, all.blockingCount)
        assertEquals(1, all.countOf(DislikeStatus.EXPIRED))

        val artists = buildOverview(items, DislikeKindFilter.ARTIST)
        assertEquals(3, artists.total)
        assertEquals(1, artists.visibleTotal)
        assertEquals(1, artists.countOf(DislikeStatus.DATE))
    }

    @Test
    fun `status and kind filters combine`() {
        val items = listOf(
            song("a", permanent = true),
            artist("artist:b", permanent = true),
            song("c", until = NOW + DAY),
        ).map { it.toListItem(NOW) }

        val visible = buildVisibleItems(items, "", DislikeStatus.PERMANENT, DislikeKindFilter.SONG, DislikeSortOrder.RECENT)

        assertEquals(listOf("netease:a"), visible.map { it.entry.key })
    }

    @Test
    fun `recent sort puts migrated entries without a real time last`() {
        val items = listOf(
            song("old", createdAt = 1L),
            song("new", createdAt = NOW),
            song("mid", createdAt = NOW - DAY),
            song("older", createdAt = 0L),
        ).map { it.toListItem(NOW) }

        assertEquals(
            listOf("netease:new", "netease:mid", "netease:older", "netease:old"),
            sortItems(items, DislikeSortOrder.RECENT).map { it.entry.key },
        )
        assertEquals(
            listOf("netease:mid", "netease:new", "netease:older", "netease:old"),
            sortItems(items, DislikeSortOrder.OLDEST).map { it.entry.key },
        )
    }

    @Test
    fun `name sort keeps unnamed entries at the bottom in both directions`() {
        val items = listOf(
            song("1", title = "Beta"),
            song("2"),
            song("3", title = "Alpha"),
        ).map { it.toListItem(NOW) }

        assertEquals(
            listOf("netease:3", "netease:1", "netease:2"),
            sortItems(items, DislikeSortOrder.NAME_ASC).map { it.entry.key },
        )
        assertEquals(
            listOf("netease:1", "netease:3", "netease:2"),
            sortItems(items, DislikeSortOrder.NAME_DESC).map { it.entry.key },
        )
    }

    @Test
    fun `search matches title and artist`() {
        val items = listOf(
            song("1", title = "晴天", subtitle = "周杰伦"),
            song("2", title = "海阔天空", subtitle = "Beyond"),
        ).map { it.toListItem(NOW) }

        assertEquals(listOf("netease:2"), searchItems(items, "beyond").map { it.entry.key })
        assertEquals(listOf("netease:1"), searchItems(items, "晴").map { it.entry.key })
    }

    @Test
    fun `artist entries keyed by name fall back to that name`() {
        assertEquals("beyond", artist("artist:beyond").toListItem(NOW).name)
        assertNull(artist("netease-artist:11127").toListItem(NOW).name)
        assertEquals("Beyond", artist("netease-artist:11127", title = "Beyond").toListItem(NOW).name)
    }

    @Test
    fun `leaving the page keeps the sort order and drops the filters`() {
        val controls = DislikeListControls(
            query = "chen",
            kind = DislikeKindFilter.ARTIST,
            status = DislikeStatus.DATE,
            sort = DislikeSortOrder.NAME_ASC,
        )

        assertEquals(DislikeListControls(sort = DislikeSortOrder.NAME_ASC), controls.clearedFilters())
    }

    private fun song(
        id: String,
        permanent: Boolean = false,
        count: Int? = null,
        used: Int = 0,
        until: Long? = null,
        createdAt: Long = NOW,
        title: String? = null,
        subtitle: String? = null,
    ) = DislikeEntry(
        key = "netease:$id",
        kind = DislikeKind.SONG,
        suppressCount = count,
        suppressUsed = used,
        blockUntilMs = until,
        permanent = permanent,
        createdAtMs = createdAt,
        updatedAtMs = createdAt,
        title = title,
        subtitle = subtitle,
    )

    private fun artist(
        key: String,
        permanent: Boolean = false,
        until: Long? = null,
        title: String? = null,
    ) = DislikeEntry(
        key = key,
        kind = DislikeKind.ARTIST,
        blockUntilMs = until,
        permanent = permanent,
        createdAtMs = NOW,
        title = title,
    )

    private companion object {
        const val NOW = 1_765_000_000_000L
        const val DAY = 24L * 60L * 60L * 1000L
    }
}
