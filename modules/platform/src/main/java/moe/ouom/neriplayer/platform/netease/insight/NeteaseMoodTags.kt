package moe.ouom.neriplayer.platform.netease.insight

import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 把平台的业务标签分成情绪与场景。
 *
 * 平台把「悲伤」「KTV」「助眠」放在同一组里返回，只有真正描述情绪的才进情绪画像，
 * 其余原样保留为标签；不认识的词同样归入标签，不猜测含义。
 */
object NeteaseMoodTags {
    private val moods: Map<String, MusicMood> = buildMap {
        bind(MusicMood.Happy, "欢快", "快乐", "开心", "愉悦", "愉快", "欢乐", "喜悦", "歡快", "快樂", "開心")
        bind(MusicMood.Energetic, "活力", "动感", "动感十足", "活力四射", "元气", "充满活力", "動感", "元氣")
        bind(MusicMood.Euphoric, "狂欢", "兴奋", "亢奋", "狂喜", "狂歡", "興奮", "亢奮")
        bind(MusicMood.Passionate, "热血励志", "热血", "励志", "激情", "激昂", "激励", "振奋", "慷慨激昂", "熱血", "勵志")
        bind(MusicMood.Confident, "自信", "自信满满", "信心满满", "无畏", "自信滿滿", "無畏")
        bind(MusicMood.Sweet, "甜蜜", "甜美", "甜甜", "甜蜜幸福", "甜蜜恋爱", "甜蜜戀愛")
        bind(MusicMood.Romantic, "浪漫", "温馨浪漫", "柔情", "深情", "浪漫甜蜜", "溫馨浪漫")
        bind(MusicMood.Healing, "治愈", "温暖", "感动", "暖心", "温馨", "疗愈", "治癒", "溫暖", "療癒")
        bind(MusicMood.Relaxed, "放松", "轻松", "悠闲", "惬意", "舒心", "慵懒", "放鬆", "輕鬆", "悠閒")
        bind(MusicMood.Calm, "平静", "安静", "冥想", "宁静", "安宁", "静谧", "平和", "平靜", "安靜", "寧靜")
        bind(MusicMood.Dreamy, "梦幻", "空灵", "迷幻梦境", "如梦似幻", "夢幻", "空靈")
        bind(MusicMood.Longing, "思念", "怀旧", "想念", "怀念", "眷恋", "乡愁", "相思", "懷舊", "懷念", "鄉愁")
        bind(MusicMood.Lonely, "孤独", "孤单", "寂寞", "孤寂", "落寞", "孤獨", "孤單")
        bind(MusicMood.Sad, "悲伤", "伤感", "悲情", "伤心", "难过", "哀伤", "悲痛", "悲傷", "傷感", "傷心")
        bind(MusicMood.Heartbroken, "苦情", "心碎", "心痛", "失恋", "撕心裂肺", "失戀")
        bind(MusicMood.Melancholy, "抑郁", "忧郁", "忧伤", "惆怅", "低落", "压抑", "消沉", "憂鬱", "憂傷", "抑鬱")
        bind(MusicMood.Tense, "紧张", "愤怒", "焦虑", "不安", "恐惧", "紧迫", "緊張", "憤怒", "焦慮", "恐懼")
    }

    private fun MutableMap<String, MusicMood>.bind(mood: MusicMood, vararg words: String) {
        for (word in words) put(word, mood)
    }

    fun containsMood(tags: List<String>): Boolean = tags.any { it.trim() in moods }

    /** 平台按相关度排序但不给分数，用逐级递减的权重还原主次。 */
    internal fun moodsOf(tags: List<String>): List<MoodShare> {
        val found = tags.mapNotNull { moods[it.trim()] }.distinct()
        if (found.isEmpty()) return emptyList()
        val weights = FloatArray(found.size) { index -> 1f / (1f + 0.35f * index) }
        val total = weights.sum()
        return found.mapIndexed { index, mood -> MoodShare(mood, weights[index] / total) }
    }

    internal fun nonMoodTags(tags: List<String>): List<String> = tags.map(String::trim).filter { it.isNotEmpty() && it !in moods }
}
