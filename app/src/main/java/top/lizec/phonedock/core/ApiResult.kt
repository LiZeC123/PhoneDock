package top.lizec.phonedock.core

import java.io.InputStream

/**
 * 路由处理结果：要么是 JSON 信封，要么是二进制流（原图/缩略图）。
 *
 * 流式接口一律通过 [Stream] 返回，绝不允许把整个文件读进内存（DEV.md §10.1）。
 */
sealed interface ApiResult {

    data class Json(val envelope: Envelope) : ApiResult

    class Stream(
        val mimeType: String,
        val length: Long,
        val input: InputStream,
        val extraHeaders: Map<String, String> = emptyMap(),
    ) : ApiResult
}

fun Envelope.asResult(): ApiResult = ApiResult.Json(this)
