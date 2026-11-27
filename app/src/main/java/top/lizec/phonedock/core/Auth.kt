package top.lizec.phonedock.core

/**
 * Bearer token 校验 + 按客户端 IP 的失败限流（DEV.md §6.4）。
 *
 * 规则：
 * - 未携带 token → MISSING（不计入失败，无法用于穷举）；
 * - token 不匹配 → INVALID，并计入该 IP 的滑动窗口；
 * - 窗口 [windowMillis] 内失败达到 [maxFailures] 次 → 锁定该 IP [lockMillis]；
 * - 锁定期间的请求一律 LOCKED，即使 token 正确。
 *
 * 时间源可注入，便于单测。
 */
class Auth(
    private val tokenProvider: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val policy: AuthPolicy = AuthPolicy(),
) {

    private val maxFailures: Int = policy.maxFailures
    private val windowMillis: Long = policy.windowSeconds * 1000L
    private val lockMillis: Long = policy.lockSeconds * 1000L
    private val bearerPrefix: String = "${policy.scheme} "

    enum class Verdict { OK, MISSING, INVALID, LOCKED }

    private val failures = HashMap<String, ArrayDeque<Long>>()
    private val lockedUntil = HashMap<String, Long>()

    @Synchronized
    fun verify(remoteIp: String, authorization: String?): Verdict {
        val now = clock()
        prune(now)

        val until = lockedUntil[remoteIp]
        if (until != null && now < until) return Verdict.LOCKED

        if (authorization.isNullOrBlank()) return Verdict.MISSING

        val presented = extractBearerToken(authorization) ?: return Verdict.MISSING
        if (presented == tokenProvider()) {
            failures.remove(remoteIp)
            lockedUntil.remove(remoteIp)
            return Verdict.OK
        }

        return if (registerFailure(remoteIp, now)) Verdict.LOCKED else Verdict.INVALID
    }

    @Synchronized
    fun isLocked(remoteIp: String): Boolean {
        val until = lockedUntil[remoteIp] ?: return false
        return clock() < until
    }

    @Synchronized
    fun failureCount(remoteIp: String): Int {
        prune(clock())
        return failures[remoteIp]?.size ?: 0
    }

    /** token 重置后清空限流状态，避免旧计数器影响新 token。 */
    @Synchronized
    fun reset() {
        failures.clear()
        lockedUntil.clear()
    }

    /** 返回 true 表示本次失败已经触发锁定。 */
    private fun registerFailure(remoteIp: String, now: Long): Boolean {
        val window = failures.getOrPut(remoteIp) { ArrayDeque() }
        window.addLast(now)
        while (window.isNotEmpty() && now - window.first() > windowMillis) {
            window.removeFirst()
        }
        if (window.size >= maxFailures) {
            window.clear()
            lockedUntil[remoteIp] = now + lockMillis
            return true
        }
        return false
    }

    private fun prune(now: Long) {
        val failureIterator = failures.entries.iterator()
        while (failureIterator.hasNext()) {
            val entry = failureIterator.next()
            val window = entry.value
            while (window.isNotEmpty() && now - window.first() > windowMillis) {
                window.removeFirst()
            }
            if (window.isEmpty()) failureIterator.remove()
        }

        val lockIterator = lockedUntil.entries.iterator()
        while (lockIterator.hasNext()) {
            if (now >= lockIterator.next().value) lockIterator.remove()
        }
    }

    private fun extractBearerToken(authorization: String): String? {
        val trimmed = authorization.trim()
        if (!trimmed.startsWith(bearerPrefix, ignoreCase = true)) return null
        return trimmed.substring(bearerPrefix.length).trim().takeIf { it.isNotEmpty() }
    }
}
