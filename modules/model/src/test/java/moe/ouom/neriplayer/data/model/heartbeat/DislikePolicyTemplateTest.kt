package moe.ouom.neriplayer.data.model.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Test

class DislikePolicyTemplateTest {

    @Test
    fun `normalization makes empty policies permanent and clamps positive limits`() {
        val permanent = DislikePolicyTemplate(permanent = true)

        assertEquals(permanent, DislikePolicyTemplate.DEFAULT)
        assertEquals(permanent, DislikePolicyTemplate(true, 2, 3).normalized())
        assertEquals(permanent, DislikePolicyTemplate(false, 0, -1).normalized())
        assertEquals(DislikePolicyTemplate(false, 10, 90), DislikePolicyTemplate(false, 11, 91).normalized())
        assertEquals(DislikePolicyTemplate(false, null, 1), DislikePolicyTemplate(false, -1, 1).normalized())
        assertEquals(DislikePolicyTemplate(false, 1, null), DislikePolicyTemplate(false, 1, 0).normalized())
    }

    @Test
    fun `new entry stores normalized policy and display with initial revision`() {
        val entry = DislikePolicyTemplate(false, 2, 3).newEntry(
            key = "artist:a",
            kind = DislikeKind.ARTIST,
            nowMs = 100L,
            display = DislikeDisplay("artist A", "subtitle", "cover"),
        )

        assertEquals(
            DislikeEntry(
                key = "artist:a",
                kind = DislikeKind.ARTIST,
                suppressCount = 2,
                blockUntilMs = 259_200_100L,
                createdAtMs = 100L,
                updatedAtMs = 100L,
                title = "artist A",
                subtitle = "subtitle",
                coverUrl = "cover",
            ),
            entry,
        )
    }

    @Test
    fun `policy revision resets usage and expiry while retaining identity and display`() {
        val old = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            suppressCount = 2,
            suppressUsed = 3,
            blockUntilMs = 200L,
            createdAtMs = 100L,
            exhaustedAtMs = 180L,
            updatedAtMs = 150L,
            title = "song",
            subtitle = "artist",
            coverUrl = "cover",
        )

        assertEquals(
            DislikeEntry(
                key = "netease:1",
                kind = DislikeKind.SONG,
                permanent = true,
                createdAtMs = 100L,
                updatedAtMs = 300L,
                title = "song",
                subtitle = "artist",
                coverUrl = "cover",
            ),
            DislikePolicyTemplate.DEFAULT.applyTo(old, nowMs = 300L),
        )
    }

    @Test
    fun `existing policy prefills rounded up remaining days with one day minimum`() {
        val entry = DislikeEntry("song", DislikeKind.SONG, suppressCount = 2, blockUntilMs = 86_400_101L)

        assertEquals(DislikePolicyTemplate(false, 2, 2), DislikePolicyTemplate.fromEntry(entry, nowMs = 100L))
        assertEquals(DislikePolicyTemplate(false, 2, 1), DislikePolicyTemplate.fromEntry(entry, nowMs = 101L))
        assertEquals(DislikePolicyTemplate(false, 2, 1), DislikePolicyTemplate.fromEntry(entry, nowMs = 86_400_102L))
        assertEquals(
            DislikePolicyTemplate(false, 2, 91),
            DislikePolicyTemplate.fromEntry(entry.copy(blockUntilMs = 7_776_000_001L), nowMs = 0L),
        )
        assertEquals(DislikePolicyTemplate.DEFAULT, DislikePolicyTemplate.fromEntry(entry.copy(permanent = true), 100L))
        assertEquals(
            DislikePolicyTemplate.DEFAULT,
            DislikePolicyTemplate.fromEntry(entry.copy(suppressCount = null, blockUntilMs = null), 100L),
        )
    }
}
