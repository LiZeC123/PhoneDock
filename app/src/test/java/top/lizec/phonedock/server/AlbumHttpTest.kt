package top.lizec.phonedock.server

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import top.lizec.phonedock.core.Auth
import top.lizec.phonedock.core.CapabilityRegistry
import top.lizec.phonedock.core.DockHttpServer
import top.lizec.phonedock.core.ErrorCode
import top.lizec.phonedock.core.PermissionChecker
import top.lizec.phonedock.core.PhoneDockJson
import top.lizec.phonedock.core.RequestLog
import top.lizec.phonedock.core.Router
import top.lizec.phonedock.core.capabilityRoutes
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * album 能力的 HTTP 端到端测试：假 MediaSource + 可切换权限，
 * 覆盖分页/增量参数校验、权限缺失、版本水位、SHA-256、原文件流式下载、缩略图与能力发现。
 */
class AlbumHttpTest {

    private lateinit var server: DockHttpServer
    private lateinit var source: FakeMediaSource
    private lateinit var requestLog: RequestLog
    private lateinit var baseUrl: String

    private val client: HttpClient = HttpClient.newHttpClient()
    private val token = "4321"
    private var permissionsGranted = true
    private var albumEnabled = true

    @Before
    fun setUp() {
        permissionsGranted = true
        source = FakeMediaSource()
        requestLog = RequestLog()
        val permissionChecker = PermissionChecker { permissionsGranted }
        val registry = CapabilityRegistry().apply {
            register(
                AlbumCapability(
                    source = source,
                    permissions = permissionChecker,
                    enabled = { albumEnabled },
                ),
            )
        }
        val router = Router().apply {
            addAll(registry.routes())
            addAll(capabilityRoutes(registry, appVersion = "1.0.0"))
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

    // ---------- 元数据分页 ----------

    @Test
    fun `lists images with total offset limit`() {
        val root = envelope(get("/album/media?kind=image"))
        assertEquals(ErrorCode.OK.code, root["code"]!!.jsonPrimitive.int)

        val data = root["data"]!!.jsonObject
        assertEquals(2, data["total"]!!.jsonPrimitive.int)
        assertEquals(0, data["offset"]!!.jsonPrimitive.int)
        assertEquals(500, data["limit"]!!.jsonPrimitive.int)

        val items = data["items"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(1L, 2L), items.map { it["id"]!!.jsonPrimitive.long })
        assertEquals(listOf("image", "image"), items.map { it["kind"]!!.jsonPrimitive.content })
        assertTrue(items[0]["durationMs"] is kotlinx.serialization.json.JsonNull)
        assertEquals("IMG_1.jpg", items[0]["displayName"]!!.jsonPrimitive.content)
        assertEquals(4032, items[0]["width"]!!.jsonPrimitive.int)
    }

    @Test
    fun `filters by kind`() {
        val images = envelope(get("/album/media?kind=image"))["data"]!!.jsonObject
        assertEquals(2, images["total"]!!.jsonPrimitive.int)

        val videos = envelope(get("/album/media?kind=video"))["data"]!!.jsonObject
        assertEquals(1, videos["total"]!!.jsonPrimitive.int)
        assertEquals(15_000L, videos["items"]!!.jsonArray[0].jsonObject["durationMs"]!!.jsonPrimitive.long)
    }

    @Test
    fun `media list requires explicit concrete kind`() {
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(get("/album/media"))["code"]!!.jsonPrimitive.int)
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(get("/album/media?kind=all"))["code"]!!.jsonPrimitive.int)
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(get("/album/media?kind=audio"))["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `paginates with offset and limit`() {
        val data = envelope(get("/album/media?kind=image&offset=1&limit=1"))["data"]!!.jsonObject
        assertEquals(2, data["total"]!!.jsonPrimitive.int)
        assertEquals(1, data["offset"]!!.jsonPrimitive.int)
        assertEquals(1, data["limit"]!!.jsonPrimitive.int)
        val items = data["items"]!!.jsonArray
        assertEquals(1, items.size)
        assertEquals(2L, items[0].jsonObject["id"]!!.jsonPrimitive.long)
    }

    @Test
    fun `offset beyond total returns empty page`() {
        val data = envelope(get("/album/media?kind=image&offset=99&limit=10"))["data"]!!.jsonObject
        assertEquals(2, data["total"]!!.jsonPrimitive.int)
        assertTrue(data["items"]!!.jsonArray.isEmpty())
    }

    @Test
    fun `items carry generationModified`() {
        val items = envelope(get("/album/media?kind=image"))["data"]!!.jsonObject["items"]!!.jsonArray
        assertEquals(
            listOf(100L, 300L),
            items.map { it.jsonObject["generationModified"]!!.jsonPrimitive.long },
        )
    }

    @Test
    fun `sinceGenerationModified returns only newer items`() {
        val images = envelope(get("/album/media?kind=image&sinceGenerationModified=100"))["data"]!!.jsonObject
        assertEquals(1, images["total"]!!.jsonPrimitive.int)
        val imageItems = images["items"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(2L), imageItems.map { it["id"]!!.jsonPrimitive.long })
        assertEquals(listOf(300L), imageItems.map { it["generationModified"]!!.jsonPrimitive.long })

        val videos = envelope(get("/album/media?kind=video&sinceGenerationModified=100"))["data"]!!.jsonObject
        assertEquals(1, videos["total"]!!.jsonPrimitive.int)
        assertEquals(3L, videos["items"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.long)
    }

    @Test
    fun `sinceGenerationModified at current version returns empty page`() {
        val data = envelope(get("/album/media?kind=image&sinceGenerationModified=300"))["data"]!!.jsonObject
        assertEquals(0, data["total"]!!.jsonPrimitive.int)
        assertTrue(data["items"]!!.jsonArray.isEmpty())
    }

    @Test
    fun `invalid sinceGenerationModified is rejected`() {
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media?kind=image&sinceGenerationModified=abc"))["code"]!!.jsonPrimitive.int,
        )
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media?kind=image&sinceGenerationModified=-1"))["code"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun `invalid paging parameters are rejected`() {
        assertEquals(
            ErrorCode.BAD_PAGINATION.code,
            envelope(get("/album/media?kind=image&limit=1001"))["code"]!!.jsonPrimitive.int,
        )
        assertEquals(
            ErrorCode.BAD_PAGINATION.code,
            envelope(get("/album/media?kind=image&limit=0"))["code"]!!.jsonPrimitive.int,
        )
        assertEquals(
            ErrorCode.BAD_PAGINATION.code,
            envelope(get("/album/media?kind=image&offset=-1"))["code"]!!.jsonPrimitive.int,
        )
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media?kind=image&offset=abc"))["code"]!!.jsonPrimitive.int,
        )
    }

    // ---------- 版本 ----------

    @Test
    fun `version returns current generation watermark`() {
        val root = envelope(get("/album/version"))
        assertEquals(ErrorCode.OK.code, root["code"]!!.jsonPrimitive.int)
        assertEquals(300L, root["data"]!!.jsonObject["version"]!!.jsonPrimitive.long)
    }

    @Test
    fun `version requires both media permissions`() {
        permissionsGranted = false
        val root = envelope(get("/album/version"))
        assertEquals(ErrorCode.PERMISSION_MISSING.code, root["code"]!!.jsonPrimitive.int)
        assertTrue(root["message"]!!.jsonPrimitive.content.contains("READ_MEDIA"))
    }

    // ---------- 权限 ----------

    @Test
    fun `missing media permission returns 3002`() {
        permissionsGranted = false
        val root = envelope(get("/album/media?kind=image"))
        assertEquals(ErrorCode.PERMISSION_MISSING.code, root["code"]!!.jsonPrimitive.int)
        assertTrue(root["message"]!!.jsonPrimitive.content.contains("READ_MEDIA"))
    }

    @Test
    fun `permission is re-checked on every request`() {
        permissionsGranted = false
        assertEquals(
            ErrorCode.PERMISSION_MISSING.code,
            envelope(get("/album/media?kind=image"))["code"]!!.jsonPrimitive.int,
        )

        permissionsGranted = true
        assertEquals(ErrorCode.OK.code, envelope(get("/album/media?kind=image"))["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `disabled capability returns 3003 on every endpoint`() {
        albumEnabled = false
        listOf(
            "/album/media?kind=image",
            "/album/version",
            "/album/media/1/hash?kind=image",
            "/album/media/1/content?kind=image",
            "/album/media/2/thumbnail?kind=image",
        ).forEach { path ->
            assertEquals(
                "path=$path",
                ErrorCode.CAPABILITY_DISABLED.code,
                envelope(get(path))["code"]!!.jsonPrimitive.int,
            )
        }
    }

    // ---------- 哈希 ----------

    @Test
    fun `hash returns sha256 without transferring file content`() {
        val response = get("/album/media/1/hash?kind=image")
        assertEquals(200, response.statusCode())
        assertEquals("application/json; charset=utf-8", response.headers().firstValue("content-type").orElse(""))

        val root = envelope(response)
        assertEquals(ErrorCode.OK.code, root["code"]!!.jsonPrimitive.int)
        val data = root["data"]!!.jsonObject
        assertEquals(1L, data["id"]!!.jsonPrimitive.long)
        assertEquals("image", data["kind"]!!.jsonPrimitive.content)
        assertEquals(3L, data["size"]!!.jsonPrimitive.long)
        assertEquals(SHA256_ABC, data["sha256"]!!.jsonPrimitive.content)
    }

    @Test
    fun `hash for missing media returns 3001`() {
        val root = envelope(get("/album/media/99/hash?kind=image"))
        assertEquals(ErrorCode.MEDIA_NOT_FOUND.code, root["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `hash requires explicit concrete kind`() {
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(get("/album/media/1/hash"))["code"]!!.jsonPrimitive.int)
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media/1/hash?kind=all"))["code"]!!.jsonPrimitive.int,
        )
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media/abc/hash?kind=image"))["code"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun `hash respects permission`() {
        permissionsGranted = false
        assertEquals(
            ErrorCode.PERMISSION_MISSING.code,
            envelope(get("/album/media/1/hash?kind=image"))["code"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun `hash releases the transfer lock after computing`() {
        // 哈希是同步完成的，结束后锁必须已释放，后续 content/thumbnail 不会被卡住
        get("/album/media/1/hash?kind=image")
        assertEquals(200, get("/album/media/1/content?kind=image").statusCode())
        assertEquals(200, get("/album/media/2/thumbnail?kind=image").statusCode())
    }

    // ---------- 原文件 ----------

    @Test
    fun `content streams bytes with correct headers`() {
        val response = get("/album/media/1/content?kind=image")
        assertEquals(200, response.statusCode())
        assertEquals("image/jpeg", response.headers().firstValue("content-type").orElse(""))
        assertEquals("3", response.headers().firstValue("content-length").orElse(""))
        assertEquals("none", response.headers().firstValue("accept-ranges").orElse(""))
        assertEquals("abc", response.body())
    }

    @Test
    fun `content for missing media returns 3001`() {
        val root = envelope(get("/album/media/99/content?kind=image"))
        assertEquals(ErrorCode.MEDIA_NOT_FOUND.code, root["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun `content requires explicit concrete kind`() {
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope(get("/album/media/1/content"))["code"]!!.jsonPrimitive.int)
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media/1/content?kind=all"))["code"]!!.jsonPrimitive.int,
        )
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media/abc/content?kind=image"))["code"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun `content respects permission`() {
        permissionsGranted = false
        assertEquals(
            ErrorCode.PERMISSION_MISSING.code,
            envelope(get("/album/media/1/content?kind=image"))["code"]!!.jsonPrimitive.int,
        )
    }

    // ---------- 缩略图 ----------

    @Test
    fun `thumbnail returns jpeg bytes`() {
        val response = getBytes("/album/media/2/thumbnail?kind=image&size=320")
        assertEquals(200, response.statusCode())
        assertEquals("image/jpeg", response.headers().firstValue("content-type").orElse(""))
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3), response.body())
    }

    @Test
    fun `thumbnail only supports size 320 in v1`() {
        assertEquals(
            ErrorCode.BAD_REQUEST.code,
            envelope(get("/album/media/2/thumbnail?kind=image&size=640"))["code"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun `thumbnail missing returns 3001`() {
        val root = envelope(get("/album/media/1/thumbnail?kind=image"))
        assertEquals(ErrorCode.MEDIA_NOT_FOUND.code, root["code"]!!.jsonPrimitive.int)
    }

    // ---------- 能力发现与日志 ----------

    @Test
    fun `capabilities describes album endpoints and permissions`() {
        val data = envelope(get("/capabilities"))["data"]!!.jsonObject
        val album = data["capabilities"]!!.jsonArray
            .map { it.jsonObject }
            .single { it["name"]!!.jsonPrimitive.content == "album" }

        assertEquals("1.1", album["version"]!!.jsonPrimitive.content)
        assertEquals(
            listOf(
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
            ),
            album["requiredPermissions"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        val endpoints = album["endpoints"]!!.jsonArray.map {
            it.jsonObject["method"]!!.jsonPrimitive.content to it.jsonObject["path"]!!.jsonPrimitive.content
        }
        assertEquals(
            listOf(
                "GET" to "/v1/album/media",
                "GET" to "/v1/album/version",
                "GET" to "/v1/album/media/{id}/hash",
                "GET" to "/v1/album/media/{id}/content",
                "GET" to "/v1/album/media/{id}/thumbnail",
            ),
            endpoints,
        )
    }

    @Test
    fun `stream requests are recorded in request log`() {
        get("/album/media/1/content?kind=image")
        val entry = requestLog.snapshot().first()
        assertEquals("/v1/album/media/1/content", entry.path)
        assertEquals(200, entry.httpStatus)
        assertEquals(0, entry.code)
    }

    @Test
    fun `thumbnail does not consume the transfer lock`() {
        // 连续两次 content 之后仍能拿到缩略图，说明锁在流关闭后已释放
        get("/album/media/1/content?kind=image")
        get("/album/media/1/content?kind=image")
        assertEquals(200, get("/album/media/2/thumbnail?kind=image").statusCode())
    }

    // ---------- helpers ----------

    private fun envelope(response: HttpResponse<String>) =
        PhoneDockJson.parseToJsonElement(response.body()).jsonObject

    private fun getBytes(path: String): HttpResponse<ByteArray> {
        val request = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .header("Authorization", "Bearer $token")
            .GET()
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun get(path: String): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .header("Authorization", "Bearer $token")
            .GET()
            .build()
        return client.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private class FakeMediaSource : MediaSource {

        private val items = listOf(
            MediaItem(1, MediaKind.IMAGE, "IMG_1.jpg", "image/jpeg", 1_000, 300, 300, 100, 4032, 3024, null),
            MediaItem(2, MediaKind.IMAGE, "IMG_2.jpg", "image/jpeg", 2_000, 200, 200, 300, 4032, 3024, null),
            MediaItem(3, MediaKind.VIDEO, "VID_3.mp4", "video/mp4", 3_000, 100, 100, 200, 1920, 1080, 15_000),
        )

        private val contents = mapOf(1L to "abc".toByteArray())

        private val thumbnails = mapOf(2L to byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3))

        override fun page(
            kind: MediaKind,
            offset: Int,
            limit: Int,
            sinceGenerationModified: Long?,
        ): MediaPage {
            val filtered = items
                .filter { it.kind == kind }
                .filter { sinceGenerationModified == null || it.generationModified > sinceGenerationModified }
                .let { list ->
                    if (sinceGenerationModified == null) list else list.sortedBy { it.generationModified }
                }
            return MediaPage(total = filtered.size, items = filtered.drop(offset).take(limit))
        }

        override fun content(kind: MediaKind, id: Long): MediaContent? {
            val bytes = contents[id] ?: return null
            return MediaContent("image/jpeg", bytes.size.toLong()) { ByteArrayInputStream(bytes) }
        }

        override fun thumbnail(kind: MediaKind, id: Long, size: Int): ByteArray? = thumbnails[id]

        override fun currentVersion(): Long = items.maxOf { it.generationModified }

        override fun sha256(kind: MediaKind, id: Long): MediaDigest? {
            val bytes = contents[id] ?: return null
            return MediaDigest(sha256 = SHA256_ABC, size = bytes.size.toLong())
        }
    }

    private companion object {
        /** SHA-256("abc") */
        const val SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
