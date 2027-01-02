package moe.ouom.neriplayer.data.model.playback.spatial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadphoneProfileTest {
    private val profile = HeadphoneProfile("PLK110", "OPPO Enco X3", 1_767_000_000_000, List(HEADPHONE_BANDS * HEADPHONE_PARTS) { it / 100f })

    @Test
    fun `an exported profile can be read again`() {
        val text = HeadphoneProfileCodec.encode(profile)
        assertTrue(text.contains(HeadphoneProfile.FORMAT))
        assertTrue(text.length < HeadphoneProfileCodec.MOST_BYTES)
        assertEquals(profile, HeadphoneProfileCodec.decode(text))
    }

    /** 以前的校准没有复测过，照样能用 */
    @Test
    fun `files from before the second measurement are still read`() {
        val old = HeadphoneProfileCodec.encode(profile)
        assertFalse(old.contains("checked"))
        assertEquals(emptyList<Float>(), HeadphoneProfileCodec.decode(old)?.checked)
        val checked = profile.copy(checked = List(HEADPHONE_CURVE) { it / 10f })
        assertEquals(checked, HeadphoneProfileCodec.decode(HeadphoneProfileCodec.encode(checked)))
    }

    /** 以前的文件没有微调；写得离谱的不认，不然会刺耳 */
    @Test
    fun `tuning by ear is exported too`() {
        val plain = HeadphoneProfileCodec.encode(profile)
        assertFalse(plain.contains("tuned"))
        assertEquals(EarTuning(), HeadphoneProfileCodec.decode(plain)?.tuned)
        val tuned = profile.copy(tuned = EarTuning(presence = -3f, treble = 1f, bass = 2f))
        assertEquals(tuned, HeadphoneProfileCodec.decode(HeadphoneProfileCodec.encode(tuned)))
        for (wild in listOf(EarTuning(presence = 7f), EarTuning(treble = -7f), EarTuning(bass = 7f))) assertNull(HeadphoneProfileCodec.decode(HeadphoneProfileCodec.encode(profile.copy(tuned = wild))))
    }

    @Test
    fun `other files are refused`() {
        val text = HeadphoneProfileCodec.encode(profile)
        val others = listOf(
            "", "{}", "[]", "hello", text.dropLast(5), text.replace(HeadphoneProfile.FORMAT, "other"), text.replace("\"version\":1", "\"version\":2"),
            text.replace("PLK110", " "), HeadphoneProfileCodec.encode(profile.copy(ears = profile.ears.dropLast(1))),
            HeadphoneProfileCodec.encode(profile.copy(checked = listOf(1f))), text.replaceFirst("0.01", "\"NaN\"")
        )
        for (other in others) assertNull(other.take(60), HeadphoneProfileCodec.decode(other))
    }

    /** 缺一样都不能用，播放时不再检查 */
    @Test
    fun `every part has to be there`() {
        val checked = List(HEADPHONE_CURVE) { 1f }
        for (good in listOf(profile, profile.copy(checked = checked))) assertTrue(good.valid)
        fun List<Float>.broken() = drop(1) + Float.NaN
        val broken = listOf(
            profile.copy(format = "other"), profile.copy(version = 2), profile.copy(phone = " "), profile.copy(headphones = ""), profile.copy(tuned = EarTuning(bass = Float.NaN)),
            profile.copy(ears = emptyList()), profile.copy(ears = profile.ears.broken()), profile.copy(checked = checked.drop(1)), profile.copy(checked = checked.broken())
        )
        for ((index, each) in broken.withIndex()) assertFalse("$index", each.valid)
    }
}
