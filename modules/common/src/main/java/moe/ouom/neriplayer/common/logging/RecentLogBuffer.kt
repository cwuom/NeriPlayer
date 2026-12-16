package moe.ouom.neriplayer.common.logging

/** 始终在内存里保留最近的日志，没开文件日志时崩溃报告也能带上崩溃前发生了什么 */
internal class RecentLogBuffer(private val capacity: Int) {
    private val entries = ArrayDeque<LogEntry>(capacity)

    @Synchronized
    fun add(entry: LogEntry) {
        if (entries.size >= capacity) entries.removeFirst()
        entries.addLast(entry.compact())
    }

    @Synchronized
    fun snapshot(): List<LogEntry> = entries.toList()

    @Synchronized
    fun clear() = entries.clear()

    fun render(): String = buildString {
        snapshot().forEach { append(LogRedactor.redact(it.render())) }
    }
}
