package top.lizec.phonedock.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.lizec.phonedock.capabilities.device.DeviceCapability
import top.lizec.phonedock.capabilities.device.DeviceInfo
import top.lizec.phonedock.capabilities.device.DeviceInfoProvider
import top.lizec.phonedock.capabilities.device.TorchController
import top.lizec.phonedock.capabilities.device.TorchException
import top.lizec.phonedock.core.Auth
import top.lizec.phonedock.core.CapabilityRegistry
import top.lizec.phonedock.core.DockHttpServer
import top.lizec.phonedock.core.EndpointDoc
import top.lizec.phonedock.core.ErrorCode
import top.lizec.phonedock.core.HttpMethod
import top.lizec.phonedock.core.PhoneDockJson
import top.lizec.phonedock.core.RequestLog
import top.lizec.phonedock.core.Route
import top.lizec.phonedock.core.Router
import top.lizec.phonedock.core.asResult
import top.lizec.phonedock.core.capabilityRoutes
import top.lizec.phonedock.core.okData
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

@Serializable
private data class EchoPayload(val q: String, val id: String)

/**
 * PC 端端到端验证：不依赖真机、不依赖 Android API，
 * 直接起 [DockHttpServer] 并用真实 HTTP 请求跑完整链路（认证 → 路由 → 信封）。
 */
class DockHttpServerTest {

    private lateinit var server: DockHttpServer
    private lateinit var requestLog: RequestLog
    private lateinit var baseUrl: String

    private val client: HttpClient = HttpClient.newHttpClient()
    private val token = "4321"
    private val fixedNowMillis = 1_700_000_000_000L
    private lateinit var torch: FakeTorch

    @Before
    fun setUp() {
        requestLog = RequestLog()
        val provider = object : DeviceInfoProvider {
            override fun snapshot() = DeviceInfo(
                model = "TestPhone",
                manufacturer = "TestCorp",
                androidVersion = "13",
                appVersion = "1.0",
                batteryLevel = 87,
                batteryCharging = true,
                storageFreeBytes = 12_345_678_901L,
                storageTotalBytes = 128_000_000_000L,
                ip = "192.168.1.23",
                port = 8765,
                uptimeSeconds = 3600L,
            )
        }

        torch = FakeTorch()
        val registry = CapabilityRegistry().apply {
            register(DeviceCapability(provider, torch, clock = { fixedNowMillis }))
        }
        val router = Router().apply {
            addAll(registry.routes())
            addAll(capabilityRoutes(registry, appVersion = "1.0.0"))
            // 测试专用路由：验证 query 解析与路径参数
            add(
                Route(
                    HttpMethod.GET,
                    "/test/echo",
                    EndpointDoc(summary = "测试 query", description = "测试用路由"),
                ) { request, _ ->
                    okData(EchoPayload(q = request.queryParam("q").orEmpty(), id = "")).asResult()
                },
            )
            add(
                Route(
                    HttpMethod.GET,
                    "/test/param/{id}",
                    EndpointDoc(summary = "测试路径参数", description = "测试用路由"),
                ) { _, params ->
                    okData(EchoPayload(q = "", id = params["id"].orEmpty())).asResult()
                },
            )
        }

        server = DockHttpServer(
            port = 0,
            router = router,
            auth = Auth(tokenProvider = { token }),
            requestLog = requestLog,
        )
        server.startServer()
        baseUrl = "http://127.0.0.1:${server.actualPort}/v1"
    }

    @After
    fun tearDown() {
        server.stopServer()
    }

    // ---------- device 能力 ----------

    @Test
    fun `device info returns envelope with device fields`() {
        val response = get("/device/info")

        assertEquals(200, response.statusCode())
        assertTrue(
            response.headers().firstValue("content-type").orElse("")
                .contains("application/json"),
        )

        val root = envelope(response)
        assertEquals(ErrorCode.OK.code, root["code"]!!.jsonPrimitive.int)
        assertEquals("ok", root["message"]!!.jsonPrimitive.content)

        val data = root["data"]!!.jsonObject
        assertEquals("TestPhone", data["model"]!!.jsonPrimitive.content)
        assertEquals("TestCorp", data["manufacturer"]!!.jsonPrimitive.content)
        assertEquals("13", data["androidVersion"]!!.jsonPrimitive.content)
        assertEquals(87, data["batteryLevel"]!!.jsonPrimitive.int)
        assertTrue(data["batteryCharging"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(12_345_678_901L, data["storageFreeBytes"]!!.jsonPrimitive.long)
        assertEquals(128_000_000_000L, data["storageTotalBytes"]!!.jsonPrimitive.long)
        assertEquals("192.168.1.23", data["ip"]!!.jsonPrimitive.content)
        assertEquals(8765, data["port"]!!.jsonPrimitive.int)
        assertEquals(3600L, data["uptimeSeconds"]!!.jsonPrimitive.long)
    }

    @Test
    fun `ping echoes body and returns server time`() {
        val response = post("/device/ping", """{"echo":"hello"}""")

        assertEquals(200, response.statusCode())
        val data = envelope(response)["data"]!!.jsonObject
        assertEquals("hello", data["echo"]!!.jsonPrimitive.content)
        assertEquals(fixedNowMillis / 1000, data["serverTime"]!!.jsonPrimitive.long)
    }

    @Test
    fun `ping rejects non json body`() {
        val response = post("/device/ping", "not-json")

        assertEquals(200, response.statusCode())
        val root = envelope(response)
        assertEquals(ErrorCode.BAD_REQUEST.code, root["code"]!!.jsonPrimitive.int)
        assertTrue(root["message"]!!.jsonPrimitive.content.isNotEmpty())
    }

    @Test
    fun `ping rejects json without echo field`() {
        val response = post("/device/ping", """{"other":1}""")
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(response)["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `ping rejects empty body`() {
        val response = post("/device/ping", "")
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(response)["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `oversized body returns 1001 instead of resetting the connection`() {
        val big = "{\"echo\":\"" + "x".repeat(70_000) + "\"}"

        val response = post("/device/ping", big)

        assertEquals(200, response.statusCode())
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(response)["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `connection stays usable after oversized body`() {
        val big = "{\"echo\":\"" + "x".repeat(70_000) + "\"}"
        post("/device/ping", big)

        assertEquals(200, get("/device/info").statusCode())
    }

    // ---------- 手电筒 ----------

    @Test
    fun `flashlight turns on and off`() {
        val onResponse = post("/device/flashlight", """{"on":true}""")
        assertEquals(200, onResponse.statusCode())
        assertTrue(envelope(onResponse)["data"]!!.jsonObject["on"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(true, torch.last)

        val offResponse = post("/device/flashlight", """{"on":false}""")
        assertTrue(!envelope(offResponse)["data"]!!.jsonObject["on"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(false, torch.last)
    }

    @Test
    fun `flashlight rejects missing or non boolean on`() {
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(post("/device/flashlight", """{}"""))["code"]!!.jsonPrimitive.int)
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(post("/device/flashlight", """{"on":"yes"}"""))["code"]!!.jsonPrimitive.int)
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(post("/device/flashlight", "nope"))["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `flashlight failure becomes 5001 with reason`() {
        torch.failure = "闪光灯不可用（可能被相机占用）"
        val root = envelope(post("/device/flashlight", """{"on":true}"""))
        assertEquals(ErrorCode.INTERNAL.code, root["code"]!!.jsonPrimitive.int)
        assertTrue(root["message"]!!.jsonPrimitive.content.contains("闪光灯"))
    }

    // ---------- 能力发现 ----------

    @Test
    fun `capabilities lists registered device endpoints`() {
        val root = envelope(get("/capabilities"))
        assertEquals(ErrorCode.OK.code, root["code"]!!.jsonPrimitive.int)

        val data = root["data"]!!.jsonObject
        assertEquals("1.0.0", data["appVersion"]!!.jsonPrimitive.content)

        val capabilities = data["capabilities"]!!.jsonArray.map { it.jsonObject }
        assertEquals(1, capabilities.size)

        val device = capabilities.single()
        assertEquals("device", device["name"]!!.jsonPrimitive.content)
        assertEquals("1.0", device["version"]!!.jsonPrimitive.content)
        assertTrue(device["requiredPermissions"]!!.jsonArray.isEmpty())

        val endpoints = device["endpoints"]!!.jsonArray.map {
            val obj = it.jsonObject
            obj["method"]!!.jsonPrimitive.content to obj["path"]!!.jsonPrimitive.content
        }
        assertEquals(
            listOf(
                "GET" to "/v1/device/info",
                "POST" to "/v1/device/ping",
                "POST" to "/v1/device/flashlight",
            ),
            endpoints,
        )
    }

    // ---------- 认证与限流 ----------

    @Test
    fun `missing token returns 401 and 2001`() {
        val response = get("/device/info", token = null)
        assertEquals(401, response.statusCode())
        assertEquals(ErrorCode.MISSING_TOKEN.code, envelope(response)["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `wrong token returns 401 and 2002`() {
        val response = get("/device/info", token = "9999")
        assertEquals(401, response.statusCode())
        assertEquals(ErrorCode.INVALID_TOKEN.code, envelope(response)["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `ten wrong tokens lock the client and return 429`() {
        repeat(9) {
            assertEquals(401, get("/device/info", token = "9999").statusCode())
        }
        val locked = get("/device/info", token = "9999")
        assertEquals(429, locked.statusCode())
        assertEquals(ErrorCode.AUTH_LOCKED.code, envelope(locked)["code"]!!.jsonPrimitive.int)

        // 锁定期间正确 token 也拒绝
        assertEquals(429, get("/device/info").statusCode())
    }

    @Test
    fun `auth is required even for unknown paths`() {
        val response = get("/nope/nothing", token = null)
        assertEquals(401, response.statusCode())
    }

    // ---------- 路径与错误处理 ----------

    @Test
    fun `unknown path returns 404 and 1004`() {
        val response = get("/device/unknown")
        assertEquals(404, response.statusCode())
        assertEquals(ErrorCode.UNKNOWN_PATH.code, envelope(response)["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `requests without v1 prefix return 404`() {
        val response = client.send(
            HttpRequest.newBuilder(URI.create("http://127.0.0.1:${server.actualPort}/device/info"))
                .header("Authorization", "Bearer $token")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(404, response.statusCode())
    }

    @Test
    fun `unsupported method returns 405`() {
        val response = client.send(
            HttpRequest.newBuilder(URI.create("$baseUrl/device/info"))
                .header("Authorization", "Bearer $token")
                .DELETE()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(405, response.statusCode())
    }

    @Test
    fun `handler exception becomes 5001 without leaking stack trace`() {
        val failing = DockHttpServer(
            port = 0,
            router = Router().add(
                Route(
                    HttpMethod.GET,
                    "/boom",
                    EndpointDoc(summary = "抛异常", description = "测试用路由"),
                ) { _, _ -> error("kaboom") },
            ),
            auth = Auth(tokenProvider = { token }),
            requestLog = RequestLog(),
        )
        failing.startServer()
        try {
            val response = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:${failing.actualPort}/v1/boom"))
                    .header("Authorization", "Bearer $token")
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, response.statusCode())
            val root = PhoneDockJson.parseToJsonElement(response.body()).jsonObject
            assertEquals(ErrorCode.INTERNAL.code, root["code"]!!.jsonPrimitive.int)
            assertTrue(root["message"]!!.jsonPrimitive.content.none { it.isDigit() })
            assertTrue(!response.body().contains("kaboom"))
        } finally {
            failing.stopServer()
        }
    }

    // ---------- 请求日志 ----------

    @Test
    fun `request log records each call`() {
        get("/device/info")
        get("/capabilities")

        val entries = requestLog.snapshot()
        assertEquals(2, entries.size)
        assertEquals("/v1/capabilities", entries.first().path)
        assertEquals(200, entries.first().httpStatus)
        assertEquals(0, entries.first().code)
        assertTrue(entries.first().durationMs >= 0)
    }

    // ---------- query 与路径参数 ----------

    @Test
    fun `query string is decoded`() {
        val root = envelope(get("/test/echo?q=hello%20world"))
        assertEquals("hello world", root["data"]!!.jsonObject["q"]!!.jsonPrimitive.content)
    }

    @Test
    fun `path parameter is captured`() {
        val root = envelope(get("/test/param/12345"))
        assertEquals("12345", root["data"]!!.jsonObject["id"]!!.jsonPrimitive.content)
    }

    // ---------- helpers ----------

    private fun envelope(response: HttpResponse<String>) =
        PhoneDockJson.parseToJsonElement(response.body()).jsonObject

    private fun get(path: String, token: String? = this.token): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(baseUrl + path)).GET()
        token?.let { builder.header("Authorization", "Bearer $it") }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private class FakeTorch : TorchController {
        var last: Boolean? = null
        var failure: String? = null

        override fun setTorch(on: Boolean) {
            failure?.let { throw TorchException(it) }
            last = on
        }
    }

    private fun post(
        path: String,
        body: String,
        token: String? = this.token,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        token?.let { builder.header("Authorization", "Bearer $it") }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }
}
