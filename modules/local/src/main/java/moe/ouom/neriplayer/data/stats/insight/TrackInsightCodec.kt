package moe.ouom.neriplayer.data.stats.insight

import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus

/**
 * 高潮与情绪在数据库里的紧凑文本格式。
 *
 * 无法识别的片段逐个跳过，旧版本读到新情绪、或数据被外部改坏时都不会整行作废。
 */
internal object TrackInsightCodec {
    private const val RECORD = ';'
    private const val FIELD = ','
    private const val TAG = '\n'
    private const val PERMILLE = 1_000f

    fun encodeChorus(chorus: TrackChorus?): String =
        chorus?.let { (listOf(it.main) + it.others).joinToString(RECORD.toString(), transform = ::encodeSpan) }.orEmpty()

    fun decodeChorus(text: String, source: InsightSource): TrackChorus? {
        val spans = text.split(RECORD).mapNotNull(::decodeSpan)
        val main = spans.firstOrNull() ?: return null
        return TrackChorus(main = main, others = spans.drop(1), source = source)
    }

    private fun encodeSpan(span: ChorusSpan): String = listOf(
        span.startMs, span.endMs, span.peakMs ?: -1L, (span.confidence * PERMILLE).roundToInt()
    ).joinToString(FIELD.toString())

    private fun decodeSpan(text: String): ChorusSpan? {
        val fields = text.split(FIELD).map(String::toLongOrNull)
        if (fields.size != 4 || fields.any { it == null }) return null
        val (start, end, peak, confidence) = fields.filterNotNull()
        if (start < 0L || end <= start) return null
        return ChorusSpan(start, end, peak.takeIf { it in start..end }, (confidence / PERMILLE).coerceIn(0f, 1f))
    }

    fun encodeMoods(moods: List<MoodShare>): String = moods.joinToString(RECORD.toString()) {
        "${it.mood.storageKey}$FIELD${(it.weight * PERMILLE).roundToInt()}"
    }

    /** 跳过不认识的情绪后重新归一，占比之和始终为 1。 */
    fun decodeMoods(text: String): List<MoodShare> {
        val shares = text.split(RECORD).mapNotNull { record ->
            val mood = MusicMood.fromStorageKey(record.substringBefore(FIELD)) ?: return@mapNotNull null
            val weight = record.substringAfter(FIELD, "").toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            MoodShare(mood, weight / PERMILLE)
        }
        val total = shares.sumOf { it.weight.toDouble() }.toFloat()
        return if (total <= 0f) emptyList() else shares.map { it.copy(weight = it.weight / total) }
    }

    fun encodeTags(tags: List<String>): String =
        tags.map { it.replace(TAG, ' ').trim() }.filter(String::isNotEmpty).distinct().joinToString(TAG.toString())

    fun decodeTags(text: String): List<String> = text.split(TAG).filter(String::isNotBlank)
}
