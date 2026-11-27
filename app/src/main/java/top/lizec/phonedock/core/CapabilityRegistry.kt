package top.lizec.phonedock.core

import kotlinx.serialization.Serializable

@Serializable
data class EndpointDescriptor(val method: String, val path: String)

@Serializable
data class CapabilityDescriptor(
    val name: String,
    val version: String,
    val description: String,
    val requiredPermissions: List<String>,
    val endpoints: List<EndpointDescriptor>,
)

@Serializable
data class CapabilitiesPayload(
    val appVersion: String,
    val capabilities: List<CapabilityDescriptor>,
)

/**
 * 能力注册表：`/v1/capabilities` 的响应完全由它生成，
 * 因此“实现了什么”“声明了什么”“文档写了什么”三者不会漂移。
 */
class CapabilityRegistry {

    private val byName = LinkedHashMap<String, Capability>()

    fun register(capability: Capability) {
        require(!byName.containsKey(capability.name)) { "能力重复注册：${capability.name}" }
        byName[capability.name] = capability
    }

    fun all(): List<Capability> = byName.values.toList()

    fun find(name: String): Capability? = byName[name]

    fun routes(): List<Route> = all().flatMap { it.routes() }

    /**
     * 生成自描述文档。所有内容来自：路由上的 [EndpointDoc]、能力的权限声明、
     * [ErrorCode] 枚举、[AuthPolicy] 与 [DockHttpServer] 的运行参数，以及本次请求的运行时信息。
     */
    fun describe(appVersion: String, authPolicy: AuthPolicy, serverInfo: ServerInfo): ApiDoc = ApiDoc(
        apiVersion = API_VERSION,
        appVersion = appVersion,
        server = serverInfo,
        protocol = ProtocolInfo(
            basePath = API_PREFIX,
            transport = "HTTP/1.1 明文（仅局域网）",
            contentType = DockHttpServer.MIME_JSON,
            maxBodyBytes = DockHttpServer.MAX_BODY_BYTES,
            readTimeoutMs = DockHttpServer.DEFAULT_READ_TIMEOUT_MS,
            maxConcurrentRequests = DockHttpServer.DEFAULT_MAX_THREADS,
            notes = listOf(
                "所有接口都需要认证，包括本接口",
                "HTTP 状态码只表达传输层语义；业务失败一律 HTTP 200 + code != 0",
                "请求体上限 ${DockHttpServer.MAX_BODY_BYTES} 字节，超限返回 ${ErrorCode.BAD_REQUEST.code}",
                "二进制接口不套信封，直接返回原始字节与 Content-Length",
                "v1 不支持 Range/断点续传，Accept-Ranges 固定为 none",
            ),
        ),
        auth = AuthInfo(
            header = authPolicy.headerName,
            scheme = authPolicy.scheme,
            tokenFormat = "${authPolicy.tokenDigits} 位数字（${authPolicy.tokenRange.first}-${authPolicy.tokenRange.last}）",
            maxFailures = authPolicy.maxFailures,
            windowSeconds = authPolicy.windowSeconds,
            lockSeconds = authPolicy.lockSeconds,
            notes = listOf(
                "请求头示例：${authPolicy.headerName}: ${authPolicy.scheme} <token>",
                "同一 IP 在 ${authPolicy.windowSeconds} 秒内失败 ≥${authPolicy.maxFailures} 次会锁定 ${authPolicy.lockSeconds} 秒",
                "锁定期间即使 token 正确也返回 ${ErrorCode.AUTH_LOCKED.code}",
                "token 可在手机设置页重置，重置后立即生效",
            ),
        ),
        envelope = EnvelopeInfo(
            successCode = ErrorCode.OK.code,
            fields = listOf(
                FieldInfo("code", "integer", "业务码，0 表示成功；其余见 errors"),
                FieldInfo("message", "string", "人类可读的说明"),
                FieldInfo("data", "object|null", "业务数据；失败时为 null"),
            ),
            httpStatusNotes = listOf(
                "200：正常（业务失败也在 200 里用 code 区分）",
                "401：缺少或错误 token",
                "404：路径不存在",
                "405：方法不被支持",
                "429：认证失败次数超限",
            ),
        ),
        errors = ErrorCode.entries.map { code ->
            ErrorInfo(
                code = code.code,
                httpStatus = code.httpStatus,
                name = code.name,
                description = code.description,
            )
        },
        capabilities = all().map { capability ->
            CapabilityInfo(
                name = capability.name,
                version = capability.version,
                description = capability.description,
                requiredPermissions = capability.requiredPermissions,
                enabled = capability.isEnabled(),
                endpoints = capability.routes().map { route ->
                    route.doc.toInfo(route.method, route.path)
                },
            )
        },
    )

    companion object {
        const val API_VERSION = "v1"
        const val API_PREFIX = "/$API_VERSION"
    }
}

/**
 * 核心路由：能力发现本身不是能力，不进能力列表。
 * 该接口的文档同样来自代码（[ApiDoc] 的序列化描述符）。
 */
fun capabilityRoutes(
    registry: CapabilityRegistry,
    appVersion: String,
    authPolicy: AuthPolicy = AuthPolicy(),
    serverInfo: () -> ServerInfo = { ServerInfo(port = 0, ip = "", uptimeSeconds = 0) },
): List<Route> {
    val path = "/capabilities"
    val doc = EndpointDoc(
        summary = "能力与协议说明",
        description = "返回服务端版本、协议约定、鉴权策略、错误码目录，以及每个能力的接口清单、" +
            "参数与响应结构。响应文本可直接作为对接文档使用。",
        responseSchema = Schema.of(ApiDoc.serializer().descriptor),
        errors = listOf(ErrorCode.INTERNAL.code),
        notes = listOf(
            "本接口自身也需要认证",
            "capabilities[].enabled 反映手机设置页的能力开关；关闭时对应接口返回 ${ErrorCode.CAPABILITY_DISABLED.code}",
        ),
    )
    return listOf(
        Route(method = HttpMethod.GET, path = path, doc = doc) { _, _ ->
            okData(registry.describe(appVersion, authPolicy, serverInfo())).asResult()
        },
    )
}
