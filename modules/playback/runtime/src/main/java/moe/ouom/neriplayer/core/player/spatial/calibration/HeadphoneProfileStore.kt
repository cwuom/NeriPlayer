package moe.ouom.neriplayer.core.player.spatial.calibration

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.spatial.tuning.tunedBy
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfileCodec

/** 每副耳机一份校准结果，和说过先不校准的那些耳机 */
internal data class KnownHeadphones(val profiles: Map<String, HeadphoneProfile> = emptyMap(), val skipped: Set<String> = emptySet()) {
    /** 最近量的排在前面 */
    val newestFirst: List<HeadphoneProfile> get() = profiles.values.sortedByDescending(HeadphoneProfile::measuredAt)

    /**
     * 这副没校准过时，先用别的耳机最近一次的。耳机自己的音色在算的时候已经除掉了，剩下的是手机的空间音频改的，换一副也差不多
     */
    fun borrowedFor(headphones: String): HeadphoneProfile? =
        if (headphones in profiles) null else profiles.values.maxByOrNull(HeadphoneProfile::measuredAt)

    /** 连同微调一起，播放时用的。播放线程问得很勤，所以先算好 */
    private val played = profiles.mapValues { (_, profile) -> profile.ears.tunedBy(profile.tuned) }

    fun playedOn(headphones: String): List<Float>? = played[headphones] ?: borrowedFor(headphones)?.let { played[it.headphones] }
}

/** 校准结果各存一个文件，按耳机名字找；[phone] 不一样的是从别的手机搬来的，不能用 */
internal class HeadphoneProfileStore(private val directory: File, private val phone: String) {
    private val mutableKnown by lazy { MutableStateFlow(read()) }
    val known: StateFlow<KnownHeadphones> get() = mutableKnown

    @Synchronized
    @Throws(IOException::class)
    fun save(profile: HeadphoneProfile) {
        write(fileOf(profile.headphones, PROFILE), HeadphoneProfileCodec.encode(profile))
        fileOf(profile.headphones, SKIPPED).delete()
        mutableKnown.value = known.value.let { KnownHeadphones(it.profiles + (profile.headphones to profile), it.skipped - profile.headphones) }
    }

    @Synchronized
    fun remove(headphones: String) {
        fileOf(headphones, PROFILE).delete()
        mutableKnown.value = known.value.let { it.copy(profiles = it.profiles - headphones) }
    }

    /** 这副先不校准，以后不再问；存不下也只是下次再问一遍 */
    @Synchronized
    fun skip(headphones: String) {
        try {
            write(fileOf(headphones, SKIPPED), headphones)
        } catch (error: IOException) {
            NPLogger.w(TAG, "skipped headphones are not remembered", error)
        }
        mutableKnown.value = known.value.let { it.copy(skipped = it.skipped + headphones) }
    }

    private fun write(file: File, text: String) {
        Files.createDirectories(directory.toPath())
        val temporary = File(directory, file.name + ".tmp")
        try {
            temporary.writeText(text)
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }

    private fun read(): KnownHeadphones {
        val files = directory.listFiles().orEmpty()
        val profiles = files.filter { it.name.endsWith(PROFILE) }.mapNotNull(::profileIn).associateBy(HeadphoneProfile::headphones)
        val skipped = files.filter { it.name.endsWith(SKIPPED) }.mapNotNull(::textOf).toSet()
        return KnownHeadphones(profiles, skipped)
    }

    private fun profileIn(file: File): HeadphoneProfile? = textOf(file)?.let(HeadphoneProfileCodec::decode)?.takeIf { it.phone == phone }

    private fun textOf(file: File): String? = try {
        file.readText()
    } catch (error: IOException) {
        NPLogger.w(TAG, "headphone profile is unreadable", error)
        null
    }

    /** 耳机名字里什么字符都可能有，不直接当文件名 */
    private fun fileOf(headphones: String, extension: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(headphones.toByteArray())
        return File(directory, digest.take(NAME_BYTES).joinToString("") { "%02x".format(it) } + extension)
    }

    private companion object {
        const val TAG = "HeadphoneCalibration"
        const val PROFILE = ".json"
        const val SKIPPED = ".skipped"
        const val NAME_BYTES = 16
    }
}
