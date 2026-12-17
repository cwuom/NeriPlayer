package moe.ouom.neriplayer.platform.netease.insight

import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 把平台的业务标签分成情绪与场景。
 *
 * 平台把「悲伤」「KTV」「助眠」放在同一组里返回，只有真正描述情绪的才进情绪画像，
 * 其余原样保留为标签；不认识的词同样归入标签，不猜测含义。
 */
internal object NeteaseMoodTags {
    private val moods: Map<String, MusicMood> = buildMap {
        bind(MusicMood.Happy, "欢快", "快乐")
        bind(MusicMood.Energetic, "活力", "动感")
        bind(MusicMood.Euphoric, "狂欢", "兴奋")
        bind(MusicMood.Passionate, "热血励志", "热血", "励志", "激情")
        bind(MusicMood.Confident, "自信")
        bind(MusicMood.Sweet, "甜蜜")
        bind(MusicMood.Romantic, "浪漫")
        bind(MusicMood.Healing, "治愈", "温暖", "感动")
        bind(MusicMood.Relaxed, "放松")
        bind(MusicMood.Calm, "平静", "安静", "冥想")
        bind(MusicMood.Dreamy, "梦幻")
        bind(MusicMood.Longing, "思念", "怀旧")
        bind(MusicMood.Lonely, "孤独")
        bind(MusicMood.Sad, "悲伤", "伤感")
        bind(MusicMood.Heartbroken, "苦情")
        bind(MusicMood.Melancholy, "抑郁")
        bind(MusicMood.Tense, "紧张", "愤怒")
    }

    private fun MutableMap<String, MusicMood>.bind(mood: MusicMood, vararg words: String) {
        for (word in words) put(word, mood)
    }

    /** 平台按相关度排序但不给分数，用逐级递减的权重还原主次。 */
    fun moodsOf(tags: List<String>): List<MoodShare> {
        val found = tags.mapNotNull { moods[it.trim()] }.distinct()
        if (found.isEmpty()) return emptyList()
        val weights = FloatArray(found.size) { index -> 1f / (1f + 0.35f * index) }
        val total = weights.sum()
        return found.mapIndexed { index, mood -> MoodShare(mood, weights[index] / total) }
    }

    fun nonMoodTags(tags: List<String>): List<String> = tags.map(String::trim).filter { it.isNotEmpty() && it !in moods }
}
