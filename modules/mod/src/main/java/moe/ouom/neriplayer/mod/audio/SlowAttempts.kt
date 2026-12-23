package moe.ouom.neriplayer.mod.audio

import java.util.concurrent.ConcurrentHashMap

/**
 * 记住哪些问法总是没有回音
 *
 * 同一种问法连续两次让人干等，之后十分钟排到最后，别的都不行才轮到它。
 * 很快就报错的不算：换下一个只差一次往返，而且多半只是这一首歌没有
 */
internal class SlowAttempts(private val now: () -> Long) {
    private class Record(val times: Int, val at: Long)

    private val records = ConcurrentHashMap<String, Record>()

    fun answered(key: String) {
        records.remove(key)
    }

    fun gaveUp(key: String) {
        records.compute(key) { _, previous -> Record((previous?.times ?: 0) + 1, now()) }
    }

    /** 过了十分钟会再试一次，还是没有回音就马上重新排到最后 */
    fun isSlow(key: String): Boolean {
        val record = records[key] ?: return false
        return record.times >= LIMIT && now() - record.at < REST_MILLIS
    }

    private companion object {
        const val LIMIT = 2
        const val REST_MILLIS = 10L * 60 * 1000
    }
}
