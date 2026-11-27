package top.lizec.phonedock.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement

/**
 * 统一响应信封（DEV.md §6.2）：
 *
 * ```json
 * { "code": 0, "message": "ok", "data": { } }
 * ```
 */
@Serializable
data class Envelope(
    val code: Int,
    val message: String,
    val data: JsonElement? = null,
) {
    companion object {
        fun ok(data: JsonElement? = null): Envelope = Envelope(ErrorCode.OK.code, "ok", data)

        fun error(code: ErrorCode, message: String = code.defaultMessage): Envelope =
            Envelope(code.code, message, null)

        fun error(code: Int, message: String): Envelope = Envelope(code, message, null)
    }
}

/** 成功响应，`data` 由具体载荷序列化而来。 */
inline fun <reified T> okData(value: T): Envelope =
    Envelope(ErrorCode.OK.code, "ok", PhoneDockJson.encodeToJsonElement(value))

fun badRequest(message: String): Envelope = Envelope.error(ErrorCode.BAD_REQUEST, message)
