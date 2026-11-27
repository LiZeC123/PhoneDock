package top.lizec.phonedock.core

data class LogEntry(
    val at: Long,
    val method: String,
    val path: String,
    val httpStatus: Int,
    val code: Int,
    val durationMs: Long,
    val ip: String,
)

/**
 * 内存环形日志（DEV.md §3.1：最近 200 条，不落盘）。
 * 新记录覆盖最旧记录，`snapshot()` 返回最新在前，供设置页展示。
 */
class RequestLog(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = ArrayDeque<LogEntry>()

    @Synchronized
    fun record(method: String, path: String, httpStatus: Int, code: Int, durationMs: Long, ip: String) {
        entries.addLast(LogEntry(clock(), method, path, httpStatus, code, durationMs, ip))
        while (entries.size > capacity) {
            entries.removeFirst()
        }
    }

    @Synchronized
    fun snapshot(): List<LogEntry> = entries.toList().asReversed()

    @Synchronized
    fun clear() {
        entries.clear()
    }

    val size: Int
        @Synchronized get() = entries.size

    companion object {
        const val DEFAULT_CAPACITY = 200
    }
}
