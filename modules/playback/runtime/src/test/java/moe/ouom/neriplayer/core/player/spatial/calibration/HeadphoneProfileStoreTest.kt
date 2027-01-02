package moe.ouom.neriplayer.core.player.spatial.calibration

import java.io.File
import moe.ouom.neriplayer.core.player.spatial.tuning.tunedBy
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HeadphoneProfileStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory get() = File(folder.root, "headphones")

    private fun profile(headphones: String, level: Float = 1f, phone: String = "A", measuredAt: Long = 1L) =
        HeadphoneProfile(phone, headphones, measuredAt, List(HEADPHONE_BANDS * HEADPHONE_PARTS) { level })

    /** 改掉音色的是手机，所以还没校准过的那副先用别的耳机最近一次的 */
    @Test
    fun `other headphones lend their newest result`() {
        val store = HeadphoneProfileStore(directory, "A")
        assertNull(store.known.value.borrowedFor("AirPods"))
        val newest = profile("X3", 2f, measuredAt = 5L)
        store.save(newest)
        store.save(profile("old", 3f, measuredAt = 4L))
        store.save(profile("other phone", phone = "B", measuredAt = 9L))
        val known = HeadphoneProfileStore(directory, "A").known.value
        assertEquals(newest, known.borrowedFor("AirPods"))
        assertEquals("the list starts with the newest", listOf("X3", "old"), known.newestFirst.map { it.headphones })
        assertNull("its own result comes first", known.borrowedFor("X3"))
    }

    /** 播放线程拿到的已经带着微调，没换耳机时每次都是同一份 */
    @Test
    fun `playback gets the result together with what was tuned by ear`() {
        val store = HeadphoneProfileStore(directory, "A")
        assertNull(store.known.value.playedOn("X3"))
        val plain = profile("X3")
        store.save(plain)
        assertEquals(plain.ears, store.known.value.playedOn("X3"))
        store.save(plain.copy(tuned = EarTuning(presence = -3f)))
        val known = HeadphoneProfileStore(directory, "A").known.value
        assertEquals(plain.ears.tunedBy(EarTuning(presence = -3f)), known.playedOn("X3"))
        assertSame(known.playedOn("X3"), known.playedOn("X3"))
        assertSame("borrowed headphones too", known.playedOn("X3"), known.playedOn("AirPods"))
    }

    /** 设置页和播放时都靠它认耳机，系统有没有空间音频都一样 */
    @Test
    fun `only headphones have a name of their own`() {
        assertEquals("X3", headphonesOn(AudioEffectsOutput(AudioOutputRoute.BLUETOOTH, "X3")))
        assertEquals("wired", headphonesOn(AudioEffectsOutput(AudioOutputRoute.WIRED)))
        for (route in listOf(AudioOutputRoute.SPEAKER, AudioOutputRoute.HDMI, AudioOutputRoute.OTHER)) assertNull(headphonesOn(AudioEffectsOutput(route, "TV")))
    }

    @Test
    fun `each pair of headphones keeps its own result`() {
        val store = HeadphoneProfileStore(directory, "A")
        assertTrue(store.known.value.profiles.isEmpty())
        val odd = "../耳机/ \uD83C\uDFA7"
        store.save(profile("X3"))
        store.save(profile(odd, 2f))
        store.save(profile("X3", 3f))
        store.remove("nothing")
        for (known in listOf(store.known.value, HeadphoneProfileStore(directory, "A").known.value)) {
            assertEquals(mapOf("X3" to profile("X3", 3f), odd to profile(odd, 2f)), known.profiles)
        }
        // 名字里有什么都不会写到别处去
        assertEquals(listOf("headphones"), folder.root.list()?.toList())
        store.remove("X3")
        assertEquals(setOf(odd), HeadphoneProfileStore(directory, "A").known.value.profiles.keys)
    }

    @Test
    fun `skipped headphones are asked again only after a reset`() {
        val store = HeadphoneProfileStore(directory, "A")
        store.skip("X3")
        assertEquals(setOf("X3"), HeadphoneProfileStore(directory, "A").known.value.skipped)
        store.save(profile("X3"))
        for (known in listOf(store.known.value, HeadphoneProfileStore(directory, "A").known.value)) assertTrue(known.skipped.isEmpty())
    }

    @Test
    fun `damaged files and files of another phone are ignored`() {
        HeadphoneProfileStore(directory, "A").save(profile("X3"))
        assertTrue(HeadphoneProfileStore(directory, "B").known.value.profiles.isEmpty())
        directory.listFiles().orEmpty().single().writeText("{")
        assertTrue(HeadphoneProfileStore(directory, "A").known.value.profiles.isEmpty())
    }
}
