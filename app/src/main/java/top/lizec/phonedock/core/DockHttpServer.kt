package top.lizec.phonedock.core

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.AsyncRunner
import fi.iki.elonen.NanoHTTPD.ClientHandler
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * NanoHTTPD 封装：认证 → 路由 → 信封，纯 JVM 实现（不依赖 Android API），
 * 因此可以在 PC 上用单测直接起服务、发真实 HTTP 请求验证整条链路。
 */
class DockHttpServer(
    port: Int,
    private val router: Router,
    private val auth: Auth,
    private val requestLog: RequestLog,
    private val clock: () -> Long = System::currentTimeMillis,
    maxThreads: Int = DEFAULT_MAX_THREADS,
) : NanoHTTPD(port) {

    @Volatile
    private var running = false

    init {
        setAsyncRunner(BoundedAsyncRunner(maxThreads))
    }

    fun startServer(readTimeoutMillis: Int = DEFAULT_READ_TIMEOUT_MS) {
        start(readTimeoutMillis, true)
        running = true
    }

    fun stopServer() {
        running = false
        stop()
    }

    val isRunning: Boolean
        get() = running && isAlive

    /** 实际监听端口；构造时传 0 可由系统分配，测试用。 */
    val actualPort: Int
        get() = listeningPort

    override fun serve(session: IHTTPSession): Response {
        val startedAt = clock()
        val remoteIp = session.remoteIpAddress ?: UNKNOWN_IP
        val rawUri = session.uri ?: "/"

        val method = when (session.method) {
            Method.GET -> HttpMethod.GET
            Method.POST -> HttpMethod.POST
            else -> return respondError(
                session, Status.METHOD_NOT_ALLOWED, ErrorCode.UNKNOWN_PATH,
                "只支持 GET 与 POST", startedAt, remoteIp, rawUri,
            )
        }

        // 认证先于路径解析：未授权的一律不暴露接口是否存在
        when (auth.verify(remoteIp, headerOf(session, "authorization"))) {
            Auth.Verdict.MISSING -> return respondError(
                session, Status.UNAUTHORIZED, ErrorCode.MISSING_TOKEN,
                "缺少 Authorization: Bearer <token>", startedAt, remoteIp, rawUri,
            )
            Auth.Verdict.INVALID -> return respondError(
                session, Status.UNAUTHORIZED, ErrorCode.INVALID_TOKEN,
                "token 错误", startedAt, remoteIp, rawUri,
            )
            Auth.Verdict.LOCKED -> return respondError(
                session, TooManyRequests, ErrorCode.AUTH_LOCKED,
                "认证失败次数过多，请稍后再试", startedAt, remoteIp, rawUri,
            )
            Auth.Verdict.OK -> Unit
        }

        val apiPath = extractApiPath(rawUri)
        val resolved = apiPath?.let { router.resolve(method, it) }
            ?: return respondError(
                session, Status.NOT_FOUND, ErrorCode.UNKNOWN_PATH,
                "接口不存在：$rawUri", startedAt, remoteIp, rawUri,
            )

        val body = when (val read = if (method == HttpMethod.POST) readBody(session) else BodyRead.Ok("")) {
            is BodyRead.Ok -> read.value
            is BodyRead.TooLarge -> return respondError(
                session, Status.OK, ErrorCode.BAD_REQUEST,
                "请求体超过 $MAX_BODY_BYTES 字节", startedAt, remoteIp, rawUri,
                closeConnection = read.closeConnection,
            )
            BodyRead.Failed -> return respondError(
                session, Status.OK, ErrorCode.BAD_REQUEST,
                "请求体读取失败", startedAt, remoteIp, rawUri,
            )
        }

        val request = ApiRequest(
            method = method,
            path = apiPath,
            query = parseQuery(session.queryParameterString),
            headers = session.headers,
            body = body,
            remoteIp = remoteIp,
        )

        val result = try {
            runBlocking { resolved.route.handler(request, resolved.params) }
        } catch (t: Throwable) {
            // 不向外泄露堆栈（完整栈只进手机本地日志），但带上异常类名便于定位
            t.printStackTrace()
            ApiResult.Json(Envelope.error(ErrorCode.INTERNAL, "内部错误（${t.javaClass.simpleName}）"))
        }

        return when (result) {
            is ApiResult.Json -> write(session, Status.OK, result.envelope, startedAt, remoteIp, rawUri)
            is ApiResult.Stream -> writeStream(session, result, startedAt, remoteIp, rawUri)
        }
    }

    private fun respondError(
        session: IHTTPSession,
        status: Response.IStatus,
        code: ErrorCode,
        message: String,
        startedAt: Long,
        remoteIp: String,
        rawUri: String,
        closeConnection: Boolean = false,
    ): Response =
        write(session, status, Envelope.error(code, message), startedAt, remoteIp, rawUri, closeConnection)

    private fun write(
        session: IHTTPSession,
        status: Response.IStatus,
        envelope: Envelope,
        startedAt: Long,
        remoteIp: String,
        rawUri: String,
        closeConnection: Boolean = false,
    ): Response {
        requestLog.record(
            method = session.method?.name ?: "-",
            path = rawUri,
            httpStatus = status.requestStatus,
            code = envelope.code,
            durationMs = clock() - startedAt,
            ip = remoteIp,
        )
        val payload = PhoneDockJson.encodeToString(Envelope.serializer(), envelope)
        val response = NanoHTTPD.newFixedLengthResponse(status, MIME_JSON, payload)
        response.addHeader("Cache-Control", "no-store")
        if (closeConnection) response.closeConnection(true)
        return response
    }

    /** 二进制流：由 NanoHTTPD 边读边写，响应结束后自动关闭 [ApiResult.Stream.input]。 */
    private fun writeStream(
        session: IHTTPSession,
        stream: ApiResult.Stream,
        startedAt: Long,
        remoteIp: String,
        rawUri: String,
    ): Response {
        requestLog.record(
            method = session.method?.name ?: "-",
            path = rawUri,
            httpStatus = Status.OK.requestStatus,
            code = ErrorCode.OK.code,
            durationMs = clock() - startedAt,
            ip = remoteIp,
        )
        val response = try {
            NanoHTTPD.newFixedLengthResponse(Status.OK, stream.mimeType, stream.input, stream.length)
        } catch (t: Throwable) {
            stream.input.close()
            throw t
        }
        stream.extraHeaders.forEach { (name, value) -> response.addHeader(name, value) }
        response.addHeader("Cache-Control", "no-store")
        return response
    }

    /** `/v1/device/info` → `/device/info`；不带 `/v1` 前缀返回 null。 */
    private fun extractApiPath(rawUri: String): String? {
        val withoutTrailingSlash = rawUri.trimEnd('/')
        return when {
            withoutTrailingSlash == PREFIX -> "/"
            withoutTrailingSlash.startsWith("$PREFIX/") -> withoutTrailingSlash.removePrefix(PREFIX)
            else -> null
        }
    }

    private fun parseQuery(rawQuery: String?): Map<String, List<String>> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val result = LinkedHashMap<String, MutableList<String>>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val rawKey = pair.substringBefore('=')
            val rawValue = pair.substringAfter('=', "")
            val key = decode(rawKey) ?: continue
            result.getOrPut(key) { mutableListOf() }.add(decode(rawValue) ?: "")
        }
        return result
    }

    private fun decode(value: String): String? = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (e: IllegalArgumentException) {
        null
    }

    private sealed interface BodyRead {
        data class Ok(val value: String) : BodyRead

        /** [closeConnection] 为 true 时 body 没有被读完，必须断开连接。 */
        data class TooLarge(val closeConnection: Boolean) : BodyRead

        data object Failed : BodyRead
    }

    private fun readBody(session: IHTTPSession): BodyRead {
        val length = headerOf(session, "content-length")?.toIntOrNull() ?: return BodyRead.Ok("")
        if (length <= 0) return BodyRead.Ok("")

        if (length > MAX_BODY_BYTES) {
            // 必须先把 body 读掉再回响应：否则 NanoHTTPD 会把残留字节当成下一个请求，
            // 客户端会收到 connection reset，而不是我们的 1001 信封（真机 curl 实测踩到过）。
            val drained = drain(session, length)
            return BodyRead.TooLarge(closeConnection = !drained)
        }

        val buffer = ByteArray(length)
        return try {
            var offset = 0
            val input = session.inputStream
            while (offset < length) {
                val read = input.read(buffer, offset, length - offset)
                if (read < 0) break
                offset += read
            }
            BodyRead.Ok(String(buffer, 0, offset, Charsets.UTF_8))
        } catch (e: IOException) {
            BodyRead.Failed
        }
    }

    /** 丢弃请求体，返回 true 表示已全部读掉，连接可以继续复用。 */
    private fun drain(session: IHTTPSession, declaredLength: Int): Boolean {
        if (declaredLength > MAX_DRAIN_BYTES) return false
        return try {
            val input = session.inputStream
            var remaining = declaredLength
            val sink = ByteArray(DRAIN_CHUNK_BYTES)
            while (remaining > 0) {
                val read = input.read(sink, 0, minOf(remaining, sink.size))
                if (read < 0) return false
                remaining -= read
            }
            true
        } catch (e: IOException) {
            false
        }
    }

    private fun headerOf(session: IHTTPSession, name: String): String? {
        val headers = session.headers
        headers[name]?.let { return it }
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    /** 429 不在 NanoHTTPD 的 Status 枚举里，自定义一个。 */
    private object TooManyRequests : Response.IStatus {
        override fun getRequestStatus(): Int = 429
        override fun getDescription(): String = "429 Too Many Requests"
    }

    /** NanoHTTPD 默认无界线程池；这里限制上限，避免并发把手机拖垮。 */
    private class BoundedAsyncRunner(maxThreads: Int) : AsyncRunner {

        private val pool: ExecutorService = Executors.newFixedThreadPool(maxThreads) { runnable ->
            Thread(runnable, "phonedock-http").apply { isDaemon = true }
        }

        private val inFlight: MutableSet<ClientHandler> =
            Collections.newSetFromMap(ConcurrentHashMap<ClientHandler, Boolean>())

        override fun exec(clientHandler: ClientHandler) {
            inFlight.add(clientHandler)
            try {
                pool.execute(clientHandler)
            } catch (e: RejectedExecutionException) {
                inFlight.remove(clientHandler)
            }
        }

        override fun closed(clientHandler: ClientHandler) {
            inFlight.remove(clientHandler)
        }

        override fun closeAll() {
            inFlight.clear()
            pool.shutdownNow()
        }
    }

    companion object {
        const val DEFAULT_MAX_THREADS = 8
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val MAX_BODY_BYTES = 64 * 1024

        /** 超限请求体最多丢弃这么多字节；更大的直接断开连接，避免被慢速上传拖住。 */
        const val MAX_DRAIN_BYTES = 1024 * 1024
        const val MIME_JSON = "application/json; charset=utf-8"

        private const val DRAIN_CHUNK_BYTES = 8 * 1024
        private const val PREFIX = "/v1"
        private const val UNKNOWN_IP = "unknown"
    }
}
