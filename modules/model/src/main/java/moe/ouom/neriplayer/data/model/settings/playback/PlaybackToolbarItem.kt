package moe.ouom.neriplayer.data.model.settings.playback

/** ID 用于备份和恢复，不能随显示名称或枚举顺序变化。 */
enum class PlaybackToolbarItem(val id: String) {
    QUEUE("queue"),
    TIMER("timer"),
    OUTPUT("volume"),
    KARAOKE("karaoke"),
    ADD("add"),
    SHARE("share"),
    LYRICS("lyrics"),
    SPEED("speed"),
    AUDIO_EFFECTS("audio_effects");

    companion object {
        val defaults = listOf(QUEUE, KARAOKE, OUTPUT, LYRICS, ADD)
        private val byId = entries.associateBy { it.id }

        private const val LEGACY_LISTEN_TOGETHER_ID = "listen_together"

        // 旧版的「恢复默认」会把当时的默认顺序原样存下来，不算用户自己的选择。
        private const val LEGACY_DEFAULTS = "queue,timer,volume,karaoke,add"

        /** 默认顺序存成空串，以后调整默认值时会跟着变；与旧默认相同的自选顺序加逗号区分。 */
        fun encode(items: List<PlaybackToolbarItem>): String {
            if (items == defaults) return ""
            val raw = items.joinToString(",") { it.id }
            return if (raw == LEGACY_DEFAULTS) "$raw," else raw
        }

        fun decode(raw: String): List<PlaybackToolbarItem> {
            if (raw == LEGACY_DEFAULTS) return defaults
            val ids = raw.split(',').map(String::trim)
            // 优先保留已配置的播放设备位置；否则在旧「一起听」的位置显示合并入口。
            val replaceLegacy = OUTPUT.id !in ids
            return ids.asSequence()
                .mapNotNull { id ->
                    if (replaceLegacy && id == LEGACY_LISTEN_TOGETHER_ID) OUTPUT else byId[id]
                }
                .distinct().toList().ifEmpty { defaults }
        }
    }
}
