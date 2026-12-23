package moe.ouom.neriplayer.mod.trace

/**
 * 最近的若干条，用到才占内存，满了就挤掉旧的
 *
 * 同一件事接连发生时合并成一条，所以逐字歌词、频谱这种一秒好几次的，听一整晚也只有一条，加的只是次数和用时
 */
internal class TraceList(private val limit: Int, private val victim: (List<TraceEntry>) -> Int = { 0 }) {
    private val entries = ArrayDeque<TraceEntry>()

    fun add(entry: TraceEntry, nextId: () -> Long) {
        for (index in entries.lastIndex downTo maxOf(0, entries.size - LOOK_BACK)) {
            val last = entries[index]
            if (entry.since - last.until <= window(last) && entry.sameAs(last)) {
                entries[index] = last + entry
                return
            }
        }
        if (entries.size >= limit) entries.removeAt(victim(entries))
        // 名字来自脚本发来的消息，每次都是新的一份，留下来的用同一份
        entries.addLast(entry.copy(id = nextId(), name = entry.name.intern()))
    }

    fun toList(): List<TraceEntry> = entries.toList()

    /** 已经连着发生过几次的，中间停久一点也算同一段，例如间奏里没有歌词 */
    private fun window(entry: TraceEntry): Long = if (entry.count >= STREAM_COUNT) STREAM_MILLIS else REPEAT_MILLIS

    companion object {
        private const val LOOK_BACK = 48
        private const val STREAM_COUNT = 5
        private const val REPEAT_MILLIS = 60_000L
        private const val STREAM_MILLIS = 30 * 60_000L

        /** 挤掉最多的那一类里最早的一条。这样反复碰壁或者换着网站连，都冲不掉改过歌单的记录 */
        fun crowded(entries: List<TraceEntry>): Int {
            val most = entries.groupingBy(::sort).eachCount().maxBy { it.value }.key
            return entries.indexOfFirst { sort(it) == most }
        }

        private fun sort(entry: TraceEntry): Any = if (entry.result == TraceResult.Refused) entry.result else entry.kind
    }
}
