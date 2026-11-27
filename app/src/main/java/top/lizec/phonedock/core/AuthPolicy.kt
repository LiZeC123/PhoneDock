package top.lizec.phonedock.core

/**
 * 鉴权策略。Auth 的运行时行为与 `/v1/capabilities` 里的 auth 文档都从这里取，
 * 改一处即同时生效。
 */
data class AuthPolicy(
    val headerName: String = "Authorization",
    val scheme: String = "Bearer",
    /** token 位数；实际取值范围为 10^(n-1) .. 10^n - 1 */
    val tokenDigits: Int = 4,
    val maxFailures: Int = 10,
    val windowSeconds: Long = 60,
    val lockSeconds: Long = 60,
) {
    val tokenRange: IntRange
        get() {
            var min = 1
            repeat(tokenDigits - 1) { min *= 10 }
            return min..(min * 10 - 1)
        }
}
