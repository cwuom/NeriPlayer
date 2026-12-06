package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** D1：真实展示元数据优先，老条目回退从身份键解析，列表不会出现空白行。 */
class DislikeItemFactoryTest {

    private val factory = FallbackDislikeItemFactory(
        DislikeKindStrings(song = "歌曲", artist = "歌手"),
    )

    @Test
    fun `D1 persisted metadata wins over key parsing`() {
        val entry = DislikeEntry(
            key = "netease:12345",
            kind = DislikeKind.SONG,
            displayName = "夜曲",
            displaySubtitle = "周杰伦",
            coverUrl = "https://example.com/cover.jpg",
        )

        val item = factory.create(entry)

        assertEquals("夜曲", item.name)
        assertEquals("周杰伦", item.subtitle)
        assertEquals("https://example.com/cover.jpg", item.coverUrl)
    }

    @Test
    fun `D1 legacy entry without metadata falls back to key and kind`() {
        val song = factory.create(DislikeEntry("netease:12345", DislikeKind.SONG))
        val artist = factory.create(DislikeEntry("artist:逃跑计划", DislikeKind.ARTIST))

        assertEquals("12345", song.name)
        assertEquals("歌曲", song.subtitle)
        assertNull(song.coverUrl)
        assertEquals("逃跑计划", artist.name)
        assertEquals("歌手", artist.subtitle)
    }
}