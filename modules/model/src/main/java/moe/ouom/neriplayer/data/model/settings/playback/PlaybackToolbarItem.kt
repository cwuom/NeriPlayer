package moe.ouom.neriplayer.data.model.settings.playback

/** ID 用于备份和恢复，不能随显示名称或枚举顺序变化。 */
enum class PlaybackToolbarItem(val id: String) {
    QUEUE("queue"),
    TIMER("timer"),
    OUTPUT("volume"),
    KARAOKE("karaoke"),
    ADD("add"),
    SHARE("share");

    companion object {
        const val MAX_VISIBLE = 6
        val defaults = listOf(QUEUE, TIMER, OUTPUT, KARAOKE, ADD)
        private val byId = entries.associateBy { it.id }

        private const val LEGACY_LISTEN_TOGETHER_ID = "listen_together"

        fun decode(raw: String): List<PlaybackToolbarItem> {
            val ids = raw.split(',').map(String::trim)
            // 优先保留已配置的播放设备位置；否则在旧「一起听」的位置显示合并入口。
            val replaceLegacy = OUTPUT.id !in ids
            return ids.asSequence()
                .mapNotNull { id ->
                    if (replaceLegacy && id == LEGACY_LISTEN_TOGETHER_ID) OUTPUT else byId[id]
                }
                .distinct().take(MAX_VISIBLE).toList().ifEmpty { defaults }
        }
    }
}
