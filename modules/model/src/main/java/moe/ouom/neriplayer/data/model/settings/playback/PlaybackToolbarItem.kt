package moe.ouom.neriplayer.data.model.settings.playback

/** ID 用于备份和恢复，不能随显示名称或枚举顺序变化。 */
enum class PlaybackToolbarItem(val id: String) {
    QUEUE("queue"),
    TIMER("timer"),
    OUTPUT("volume"),
    KARAOKE("karaoke"),
    ADD("add"),
    SHARE("share"),
    LISTEN_TOGETHER("listen_together");

    companion object {
        const val MAX_VISIBLE = 6
        val defaults = listOf(QUEUE, TIMER, OUTPUT, KARAOKE, ADD)
        private val byId = entries.associateBy { it.id }

        fun decode(raw: String): List<PlaybackToolbarItem> =
            raw.splitToSequence(',').mapNotNull { byId[it.trim()] }
                .distinct().take(MAX_VISIBLE).toList().ifEmpty { defaults }
    }
}
