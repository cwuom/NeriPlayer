package moe.ouom.neriplayer.ui.bigscreen.shell

import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.home.BigHomeShelf
import moe.ouom.neriplayer.ui.bigscreen.home.bigRecentShelf
import org.junit.Assert.assertEquals
import org.junit.Test

class BigRecentPodcastTest {
    private val radio = NeteasePodcastRadio(7L, "Night Talks", "cover", programCount = 12)

    @Test
    fun `a podcast opened on the big screen is remembered and can be opened again`() {
        val entry = bigUsageEntry(BigCollection.Podcast(radio))!!

        assertEquals(PlaylistUsageRepository.SOURCE_NETEASE_PODCAST, entry.source)
        assertEquals(12, entry.trackCount)
        assertEquals(BigCollection.Podcast(radio), bigCollectionOf(entry, null))
    }

    @Test
    fun `a podcast without a known number of episodes is still remembered`() {
        // 期数是 0 的记录会被当成空歌单删掉
        assertEquals(1, bigUsageEntry(BigCollection.Podcast(radio.copy(programCount = 0)))!!.trackCount)
    }

    @Test
    fun `the recent shelf shows podcasts next to playlists`() {
        fun entry(id: Long, source: String) = UsageEntry(id, "Item $id", null, 3, source = source, lastOpened = 0L, openCount = 1)
        val shelf = bigRecentShelf(listOf(entry(1L, "netease"), entry(7L, "neteasePodcast"), entry(8L, "from-a-newer-version")), null)

        assertEquals(listOf("netease:1", "podcast:7"), (shelf as BigHomeShelf.Collections).items.map { it.key })
    }
}
