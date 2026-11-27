package top.lizec.phonedock.core

enum class HttpMethod { GET, POST }

/**
 * 一次已认证的请求。`path` 已去掉 `/v1` 前缀，形如 `/device/info`。
 */
data class ApiRequest(
    val method: HttpMethod,
    val path: String,
    val query: Map<String, List<String>>,
    val headers: Map<String, String>,
    val body: String,
    val remoteIp: String,
) {
    fun queryParam(name: String): String? = query[name]?.firstOrNull()

    fun header(name: String): String? = headers[name.lowercase()]
}

/**
 * 一个路由。`path` 支持 `{name}` 占位符（如 `/album/media/{id}/content`），
 * 捕获到的参数通过 handler 的第二个参数传回。
 */
data class Route(
    val method: HttpMethod,
    val path: String,
    val doc: EndpointDoc,
    val handler: suspend (ApiRequest, Map<String, String>) -> ApiResult,
)
