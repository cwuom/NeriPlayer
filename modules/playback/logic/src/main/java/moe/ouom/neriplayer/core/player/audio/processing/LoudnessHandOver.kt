package moe.ouom.neriplayer.core.player.audio.processing

/**
 * 一首歌放到一半换了处理环节时，把已经量到的响度交过去
 *
 * 不交的话，接手的从不调音量开始重新量，头半秒会忽然变响或者变轻。只在播放线程上使用
 */
class LoudnessHandOver {
    private var generation = Long.MIN_VALUE
    private var measured: LoudnessMeasurement? = null

    internal fun leave(generation: Long, measured: LoudnessMeasurement?) {
        this.generation = generation
        this.measured = measured
    }

    /** 换了歌，或者还什么都没量到时为空 */
    internal fun of(generation: Long): LoudnessMeasurement? = measured?.takeIf { generation == this.generation }
}
