package top.lizec.phonedock.server

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import top.lizec.phonedock.capabilities.album.AlbumCapability
import top.lizec.phonedock.capabilities.album.MediaContent
import top.lizec.phonedock.capabilities.album.MediaDigest
import top.lizec.phonedock.capabilities.album.MediaItem
import top.lizec.phonedock.capabilities.album.MediaKind
import top.lizec.phonedock.capabilities.album.MediaPage
import top.lizec.phonedock.capabilities.album.MediaSource
import top.lizec.phonedock.capabilities.device.DeviceCapability
import top.lizec.phonedock.capabilities.device.DeviceInfo
import top.lizec.phonedock.capabilities.device.DeviceInfoProvider
import top.lizec.phonedock.capabilities.device.TorchController
import top.lizec.phonedock.core.Auth
import top.lizec.phonedock.core.CapabilityRegistry
import top.lizec.phonedock.core.DockHttpServer
import top.lizec.phonedock.core.ErrorCode
import top.lizec.phonedock.core.PermissionChecker
import top.lizec.phonedock.core.PhoneDockJson
import top.lizec.phonedock.core.RequestLog
import top.lizec.phonedock.core.Router
import top.lizec.phonedock.core.ServerInfo
import top.lizec.phonedock.core.capabilityRoutes
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * `/v1/capabilities` 的自描述能力验收：
 * 文档必须覆盖全部错误码、全部端点，且响应结构说明要与真实返回字段一致。
 */
class CapabilitiesDocTest {

    private lateinit var server: DockHttpServer
    private lateinit var baseUrl: String
    private var albumEnabled = true
    private val token = "4321"
    private val client: HttpClient = HttpClient.newHttpClient()

    @Before
    fun setUp() {
        val deviceProvider = object : DeviceInfoProvider {
            override fun snapshot() = DeviceInfo(
                model = "TestPhone",
                manufacturer = "TestCorp",
                androidVersion = "13",
                appVersion = "1.0",
                batteryLevel = 87,
                batteryCharging = true,
                storageFreeBytes = 1_000,
                storageTotalBytes = 2_000,
                ip = "192.168.1.23",
                port = 8765,
                uptimeSeconds = 42,
            )
        }
        val mediaSource = object : MediaSource {
            override fun page(
                kind: MediaKind,
                offset: Int,
                limit: Int,
                sinceGenerationModified: Long?,
            ): MediaPage = MediaPage(total = 1, items = listOf(
                MediaItem(1, MediaKind.IMAGE, "a.jpg", "image/jpeg", 10, 20, 20, 30, 100, 100, null),
            ))

            override fun content(kind: MediaKind, id: Long): MediaContent? = null

            override fun thumbnail(kind: MediaKind, id: Long, size: Int): ByteArray? = null

            override fun currentVersion(): Long = 30

            override fun sha256(kind: MediaKind, id: Long): MediaDigest? =
                MediaDigest(sha256 = "0".repeat(64), size = 10)
        }
        val registry = CapabilityRegistry().apply {
            register(DeviceCapability(deviceProvider, TorchController { }))
            register(
                AlbumCapability(
                    source = mediaSource,
                    permissions = PermissionChecker { true },
                    enabled = { albumEnabled },
                ),
            )
        }
        val router = Router().apply {
            addAll(registry.routes())
            addAll(
                capabilityRoutes(registry, appVersion = "1.0.0") {
                    ServerInfo(port = 8765, ip = "192.168.1.23", uptimeSeconds = 42)
                },
            )
        }
        server = DockHttpServer(
            port = 0,
            router = router,
            auth = Auth(tokenProvider = { token }),
            requestLog = RequestLog(),
        )
        server.startServer()
        baseUrl = "http://127.0.0.1:${server.actualPort}/v1"
    }

    @After
    fun tearDown() {
        server.stopServer()
    }

    @Test
    fun `document describes protocol auth and runtime info`() {
        val data = doc()["data"]!!.jsonObject

        assertEquals("v1", data["apiVersion"]!!.jsonPrimitive.content)
        assertEquals("1.0.0", data["appVersion"]!!.jsonPrimitive.content)

        val serverInfo = data["server"]!!.jsonObject
        assertEquals(8765, serverInfo["port"]!!.jsonPrimitive.int)
        assertEquals(42, serverInfo["uptimeSeconds"]!!.jsonPrimitive.int)

        val protocol = data["protocol"]!!.jsonObject
        assertEquals("/v1", protocol["basePath"]!!.jsonPrimitive.content)
        assertEquals(DockHttpServer.MAX_BODY_BYTES, protocol["maxBodyBytes"]!!.jsonPrimitive.int)
        assertEquals(DockHttpServer.DEFAULT_MAX_THREADS, protocol["maxConcurrentRequests"]!!.jsonPrimitive.int)

        val auth = data["auth"]!!.jsonObject
        assertEquals("Authorization", auth["header"]!!.jsonPrimitive.content)
        assertEquals("Bearer", auth["scheme"]!!.jsonPrimitive.content)
        assertEquals(10, auth["maxFailures"]!!.jsonPrimitive.int)
        assertEquals("0", data["envelope"]!!.jsonObject["successCode"]!!.jsonPrimitive.content)
    }

    @Test
    fun `error catalog covers every error code`() {
        val catalog = doc()["data"]!!.jsonObject["errors"]!!.jsonArray
            .map { it.jsonObject["code"]!!.jsonPrimitive.int }
            .toSet()

        assertEquals(ErrorCode.entries.map { it.code }.toSet(), catalog)
    }

    @Test
    fun `every endpoint is documented with path summary and description`() {
        val capabilities = doc()["data"]!!.jsonObject["capabilities"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("device", "album"), capabilities.map { it["name"]!!.jsonPrimitive.content })

        val endpoints = capabilities.flatMap { it["endpoints"]!!.jsonArray.map { e -> e.jsonObject } }
        assertEquals(8, endpoints.size)

        endpoints.forEach { endpoint ->
            assertTrue(endpoint["path"]!!.jsonPrimitive.content.startsWith("/v1"))
            assertTrue(endpoint["summary"]!!.jsonPrimitive.content.isNotBlank())
            assertTrue(endpoint["description"]!!.jsonPrimitive.content.isNotBlank())
            assertTrue(endpoint["errors"]!!.jsonArray.isNotEmpty())
        }

        val paths = endpoints.map { it["path"]!!.jsonPrimitive.content }
        assertEquals(
            listOf(
                "/v1/device/info",
                "/v1/device/ping",
                "/v1/device/flashlight",
                "/v1/album/media",
                "/v1/album/version",
                "/v1/album/media/{id}/hash",
                "/v1/album/media/{id}/content",
                "/v1/album/media/{id}/thumbnail",
            ),
            paths,
        )
    }

    @Test
    fun `query parameters document defaults bounds and allowed values`() {
        val media = endpoint("/v1/album/media")
        val params = media["queryParams"]!!.jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("kind", "sinceGenerationModified", "offset", "limit"),
            params.map { it["name"]!!.jsonPrimitive.content },
        )

        val limit = params.single { it["name"]!!.jsonPrimitive.content == "limit" }
        assertEquals("500", limit["defaultValue"]!!.jsonPrimitive.content)
        assertEquals("1000", limit["max"]!!.jsonPrimitive.content)

        val kind = params.single { it["name"]!!.jsonPrimitive.content == "kind" }
        assertEquals("true", kind["required"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("image", "video"),
            kind["allowedValues"]!!.jsonArray.map { it.jsonPrimitive.content },
        )

        val since = params.single { it["name"]!!.jsonPrimitive.content == "sinceGenerationModified" }
        assertEquals("false", since["required"]!!.jsonPrimitive.content)
        assertEquals("0", since["min"]!!.jsonPrimitive.content)

        val thumbnail = endpoint("/v1/album/media/{id}/thumbnail")
        val size = thumbnail["queryParams"]!!.jsonArray.map { it.jsonObject }
            .single { it["name"]!!.jsonPrimitive.content == "size" }
        assertEquals("320", size["defaultValue"]!!.jsonPrimitive.content)
    }

    @Test
    fun `response schema matches actual payload fields`() {
        val infoSchema = endpoint("/v1/device/info")["responseSchema"]!!.jsonObject
        val infoFields = infoSchema["fields"]!!.jsonObject.keys
        val infoActual = doc()["data"]!!.jsonObject // 占位，避免误用
        assertTrue(infoActual.isNotEmpty())
        val realInfo = envelope(get("/device/info"))["data"]!!.jsonObject.keys
        assertEquals(infoFields, realInfo)

        val listSchema = endpoint("/v1/album/media")["responseSchema"]!!.jsonObject
        val listFields = listSchema["fields"]!!.jsonObject.keys
        val realList = envelope(get("/album/media?kind=image&limit=1"))["data"]!!.jsonObject
        assertEquals(listFields, realList.keys)

        val itemFields = listSchema["fields"]!!.jsonObject["items"]!!.jsonObject["items"]!!.jsonObject["fields"]!!
            .jsonObject.keys
        val realItem = realList["items"]!!.jsonArray.first().jsonObject.keys
        assertEquals(itemFields, realItem)

        val versionFields = endpoint("/v1/album/version")["responseSchema"]!!.jsonObject["fields"]!!.jsonObject.keys
        val realVersion = envelope(get("/album/version"))["data"]!!.jsonObject.keys
        assertEquals(versionFields, realVersion)

        val hashFields = endpoint("/v1/album/media/{id}/hash")["responseSchema"]!!.jsonObject["fields"]!!
            .jsonObject.keys
        val realHash = envelope(get("/album/media/1/hash?kind=image"))["data"]!!.jsonObject.keys
        assertEquals(hashFields, realHash)
    }

    @Test
    fun `document keeps a flat contract without self referential sections`() {
        assertEquals(
            setOf(
                "apiVersion", "appVersion", "server", "protocol",
                "auth", "envelope", "errors", "capabilities",
            ),
            doc()["data"]!!.jsonObject.keys,
        )
    }

    @Test
    fun `capability switch is reflected in document`() {
        albumEnabled = false

        val album = doc()["data"]!!.jsonObject["capabilities"]!!.jsonArray
            .map { it.jsonObject }
            .single { it["name"]!!.jsonPrimitive.content == "album" }

        assertEquals("false", album["enabled"]!!.jsonPrimitive.content)
    }

    @Test
    fun `capabilities endpoint documents itself`() {
        val registry = CapabilityRegistry()
        val route = capabilityRoutes(registry, "1.0.0").single()
        assertTrue(route.doc.description.contains("对接文档"))
        assertTrue(route.doc.responseSchema != null)
    }

    private fun endpoint(path: String): kotlinx.serialization.json.JsonObject =
        doc()["data"]!!.jsonObject["capabilities"]!!.jsonArray
            .flatMap { it.jsonObject["endpoints"]!!.jsonArray.toList() }
            .map { it.jsonObject }
            .single { it["path"]!!.jsonPrimitive.content == path }

    private fun doc() = envelope(get("/capabilities"))

    private fun envelope(response: HttpResponse<String>) =
        PhoneDockJson.parseToJsonElement(response.body()).jsonObject

    private fun get(path: String): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .header("Authorization", "Bearer $token")
            .GET()
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }
}
