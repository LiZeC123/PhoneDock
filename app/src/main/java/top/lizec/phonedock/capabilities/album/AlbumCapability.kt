package top.lizec.phonedock.capabilities.album

import top.lizec.phonedock.core.ApiRequest
import top.lizec.phonedock.core.ApiResult
import top.lizec.phonedock.core.Capability
import top.lizec.phonedock.core.EndpointDoc
import top.lizec.phonedock.core.Envelope
import top.lizec.phonedock.core.ErrorCode
import top.lizec.phonedock.core.HttpMethod
import top.lizec.phonedock.core.PermissionChecker
import top.lizec.phonedock.core.QueryParamSpec
import top.lizec.phonedock.core.Route
import top.lizec.phonedock.core.Schema
import top.lizec.phonedock.core.asResult
import top.lizec.phonedock.core.badRequest
import top.lizec.phonedock.core.okData
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `album` 能力（DEV.md §7.2、§23）。
 *
 * 五个接口：元数据分页（全量/增量）、媒体库版本、按需 SHA-256、原文件流式下载、缩略图。
 * 参数声明用 [QueryParamSpec]，同一份对象既做校验又生成文档，改默认值/范围时文档自动同步。
 */
class AlbumCapability(
    private val source: MediaSource,
    private val permissions: PermissionChecker,
    private val transferLock: Semaphore = Semaphore(1),
    /** 设置页的能力开关；关闭后所有 album 接口返回 3003（DEV.md §8）。 */
    private val enabled: () -> Boolean = { true },
) : Capability {

    override val name: String = "album"
    override val version: String = "1.1"
    override val description: String = "图片与视频元数据（全量/增量）、按需 SHA-256、原文件、缩略图"
    override val requiredPermissions: List<String> = listOf(
        MediaPermissions.IMAGES,
        MediaPermissions.VIDEO,
    )

    /** 所有 album 接口都要求明确指定媒体类型；v1.1 起不再支持 all。 */
    private val kindParam = QueryParamSpec(
        name = "kind",
        type = "string",
        description = "媒体类型，必须明确指定 image 或 video；本能力不支持 all",
        required = true,
        allowedValues = MediaKind.entries.map { it.apiValue },
    )

    private val sinceParam = QueryParamSpec(
        name = "sinceGenerationModified",
        type = "integer",
        description = "只返回 GENERATION_MODIFIED 严格大于该值的新增/变更媒体；通常传上一轮保存的 checkpoint（首次同步省略以拉全量）",
        min = 0,
    )

    private val offsetParam = QueryParamSpec(
        name = "offset",
        type = "integer",
        description = "分页偏移，从 0 开始；超出 total 时返回空数组",
        defaultValue = "0",
        min = 0,
    )

    private val limitParam = QueryParamSpec(
        name = "limit",
        type = "integer",
        description = "单页数量",
        defaultValue = DEFAULT_LIMIT.toString(),
        min = 1,
        max = MAX_LIMIT.toLong(),
    )

    private val sizeParam = QueryParamSpec(
        name = "size",
        type = "integer",
        description = "缩略图最长边像素；v1 只接受 320，返回的实际最长边不超过该值",
        defaultValue = DEFAULT_THUMBNAIL_SIZE.toString(),
        min = DEFAULT_THUMBNAIL_SIZE.toLong(),
        max = DEFAULT_THUMBNAIL_SIZE.toLong(),
    )

    override fun isEnabled(): Boolean = enabled()

    override fun routes(): List<Route> = listOf(
        Route(
            method = HttpMethod.GET,
            path = "/album/media",
            doc = EndpointDoc(
                summary = "媒体元数据分页（支持增量）",
                description = "按 kind 过滤并按 dateAdded 倒序分页返回图片/视频元数据。" +
                    "携带 sinceGenerationModified 时只返回 GENERATION_MODIFIED 更大的新增/变更记录，" +
                    "并按 generationModified 升序返回。不返回文件路径。",
                queryParams = listOf(
                    kindParam.toInfo(),
                    sinceParam.toInfo(),
                    offsetParam.toInfo(),
                    limitParam.toInfo(),
                ),
                responseSchema = Schema.of(MediaListPayload.serializer()),
                errors = listOf(
                    ErrorCode.BAD_REQUEST.code,
                    ErrorCode.BAD_PAGINATION.code,
                    ErrorCode.PERMISSION_MISSING.code,
                    ErrorCode.CAPABILITY_DISABLED.code,
                    ErrorCode.INTERNAL.code,
                ),
                notes = listOf(
                    "kind 必须是 image 或 video：图片与视频分别落在两个 collection，本接口不支持 all",
                    "sinceGenerationModified 非空时只返回 GENERATION_MODIFIED 严格大于该值的记录，total 为过滤后的数量",
                    "增量模式的 sortOrder 为 generationModified 升序，翻页期间新写入的记录只会追加在末尾",
                    "推荐流程：首次同步不带 sinceGenerationModified 拉全量；之后每轮先 GET /v1/album/version 取本轮水位 V，" +
                        "带上一轮保存的 checkpoint 翻页，整轮成功后再令 checkpoint = V，扫描期间的新记录会在下一轮再取一次，不会漏",
                    "不要直接把某条 items[].generationModified 当作下一轮的 since（同一 generation 可能对应多条记录）",
                    "items[].durationMs 仅视频有值，图片为 null",
                ),
            ),
        ) { request, _ -> listMedia(request) },

        Route(
            method = HttpMethod.GET,
            path = "/album/version",
            doc = EndpointDoc(
                summary = "媒体库版本（GENERATION_MODIFIED 水位）",
                description = "返回图片与视频两个 collection 中最大的 GENERATION_MODIFIED，作为 sinceGenerationModified 的水位；" +
                    "空库返回 0。版本只增不减，可用于快速判断媒体库是否有新增/修改。",
                responseSchema = Schema.of(MediaVersionPayload.serializer()),
                errors = listOf(
                    ErrorCode.PERMISSION_MISSING.code,
                    ErrorCode.CAPABILITY_DISABLED.code,
                    ErrorCode.INTERNAL.code,
                ),
                notes = listOf(
                    "该接口需要同时具备图片与视频的读取权限",
                    "版本只覆盖新增与修改；删除不会产生 generation，删除对账仍需全量列表比对",
                    "推荐每轮同步开始时取一次水位，扫描结束后再把同一水位用于下一轮",
                ),
            ),
        ) { _, _ -> version() },

        Route(
            method = HttpMethod.GET,
            path = "/album/media/{id}/hash",
            doc = EndpointDoc(
                summary = "媒体 SHA-256",
                description = "流式读取指定媒体文件并返回 SHA-256（小写十六进制），不返回文件内容；" +
                    "用于业务方按需校验少量大体积资源，避免整份传输。",
                queryParams = listOf(kindParam.toInfo()),
                responseSchema = Schema.of(MediaHashPayload.serializer()),
                errors = listOf(
                    ErrorCode.BAD_REQUEST.code,
                    ErrorCode.MEDIA_NOT_FOUND.code,
                    ErrorCode.PERMISSION_MISSING.code,
                    ErrorCode.CAPABILITY_DISABLED.code,
                    ErrorCode.INTERNAL.code,
                ),
                notes = listOf(
                    "sha256 固定为 64 位小写十六进制字符串",
                    "size 是实际读取并参与哈希的字节数，正常情况下等于元数据里的 size",
                    "哈希会完整读取文件，耗时与文件大小成正比；客户端应放宽该请求的读超时",
                    "哈希读取与原文件下载共用传输锁，同一时刻只进行一个全文件读取；等待超过 30 秒返回 5001",
                ),
            ),
        ) { request, params -> mediaHash(request, params) },

        Route(
            method = HttpMethod.GET,
            path = "/album/media/{id}/content",
            doc = EndpointDoc(
                summary = "原文件下载",
                description = "按 MediaStore id 流式返回原始文件字节；不经过信封，直接是文件内容。",
                queryParams = listOf(kindParam.toInfo()),
                responseType = "binary",
                mimeTypes = emptyList(),
                errors = listOf(
                    ErrorCode.BAD_REQUEST.code,
                    ErrorCode.MEDIA_NOT_FOUND.code,
                    ErrorCode.PERMISSION_MISSING.code,
                    ErrorCode.CAPABILITY_DISABLED.code,
                    ErrorCode.INTERNAL.code,
                ),
                notes = listOf(
                    "Content-Type 为媒体原始 MIME（如 image/jpeg、video/mp4），Content-Length 为文件字节数",
                    "不支持 Range，Accept-Ranges: none；中断后需整份重传",
                    "并发传输会被串行化：同一时刻只有一个全文件读取（content 或 hash）",
                ),
            ),
        ) { request, params -> content(request, params) },

        Route(
            method = HttpMethod.GET,
            path = "/album/media/{id}/thumbnail",
            doc = EndpointDoc(
                summary = "缩略图",
                description = "返回 JPEG 缩略图，图片与视频共用；实际最长边不超过 size。",
                queryParams = listOf(kindParam.toInfo(), sizeParam.toInfo()),
                responseType = "binary",
                mimeTypes = listOf("image/jpeg"),
                errors = listOf(
                    ErrorCode.BAD_REQUEST.code,
                    ErrorCode.MEDIA_NOT_FOUND.code,
                    ErrorCode.PERMISSION_MISSING.code,
                    ErrorCode.CAPABILITY_DISABLED.code,
                    ErrorCode.INTERNAL.code,
                ),
                notes = listOf("缩略图不占用原文件传输锁", "缩略图不落盘缓存，依赖系统缩略图缓存"),
            ),
        ) { request, params -> thumbnail(request, params) },
    )

    private fun listMedia(request: ApiRequest): ApiResult {
        disabledResult()?.let { return it }

        val kind = resolveKind(request)
            ?: return badRequest("${kindParam.name} 必须是 ${kindParam.allowedText()}").asResult()

        val offset = when (val raw = request.queryParam(offsetParam.name)) {
            null -> offsetParam.defaultInt()
            else -> raw.toIntOrNull()
                ?: return badRequest("${offsetParam.name} 必须是整数").asResult()
        }
        val limit = when (val raw = request.queryParam(limitParam.name)) {
            null -> limitParam.defaultInt()
            else -> raw.toIntOrNull()
                ?: return badRequest("${limitParam.name} 必须是整数").asResult()
        }
        val since = when (val raw = request.queryParam(sinceParam.name)) {
            null -> null
            else -> raw.toLongOrNull()
                ?: return badRequest("${sinceParam.name} 必须是整数").asResult()
        }

        val offsetMin = offsetParam.min ?: 0
        if (offset < offsetMin) {
            return Envelope.error(ErrorCode.BAD_PAGINATION, "${offsetParam.name} 不能小于 $offsetMin").asResult()
        }
        val limitMin = limitParam.min ?: 1
        val limitMax = limitParam.max ?: MAX_LIMIT.toLong()
        if (limit < limitMin || limit > limitMax) {
            return Envelope.error(
                ErrorCode.BAD_PAGINATION,
                "${limitParam.name} 必须在 $limitMin..$limitMax 之间",
            ).asResult()
        }
        val sinceMin = sinceParam.min ?: 0
        if (since != null && since < sinceMin) {
            return badRequest("${sinceParam.name} 不能小于 $sinceMin").asResult()
        }

        missingPermission(kind)?.let { missing ->
            return Envelope.error(ErrorCode.PERMISSION_MISSING, "缺少权限：$missing").asResult()
        }

        val page = source.page(kind, offset, limit, since)
        return okData(
            MediaListPayload(
                total = page.total,
                offset = offset,
                limit = limit,
                items = page.items.map { it.toPayload() },
            ),
        ).asResult()
    }

    /** 版本是跨 image/video 的水位，因此两个读权限都必须具备。 */
    private fun version(): ApiResult {
        disabledResult()?.let { return it }

        missingAnyPermission()?.let { missing ->
            return Envelope.error(ErrorCode.PERMISSION_MISSING, "缺少权限：$missing").asResult()
        }

        return okData(MediaVersionPayload(version = source.currentVersion())).asResult()
    }

    private fun mediaHash(request: ApiRequest, params: Map<String, String>): ApiResult {
        disabledResult()?.let { return it }

        val id = params["id"]?.toLongOrNull() ?: return badRequest("媒体 id 非法").asResult()
        val kind = resolveKind(request)
            ?: return badRequest("${kindParam.name} 必须是 ${kindParam.allowedText()}").asResult()

        missingPermission(kind)?.let { missing ->
            return Envelope.error(ErrorCode.PERMISSION_MISSING, "缺少权限：$missing").asResult()
        }

        if (!transferLock.tryAcquire(TRANSFER_WAIT_SECONDS, TimeUnit.SECONDS)) {
            return Envelope.error(ErrorCode.INTERNAL, "文件传输繁忙，请稍后重试").asResult()
        }

        val digest = try {
            source.sha256(kind, id)
        } catch (e: IOException) {
            return Envelope.error(ErrorCode.INTERNAL, "读取文件失败").asResult()
        } finally {
            transferLock.release()
        }

        val media = digest ?: return Envelope.error(ErrorCode.MEDIA_NOT_FOUND, "媒体不存在或已被删除").asResult()
        return okData(
            MediaHashPayload(
                id = id,
                kind = kind.apiValue,
                size = media.size,
                sha256 = media.sha256,
            ),
        ).asResult()
    }

    private fun content(request: ApiRequest, params: Map<String, String>): ApiResult {
        disabledResult()?.let { return it }

        val id = params["id"]?.toLongOrNull() ?: return badRequest("媒体 id 非法").asResult()
        val kind = resolveKind(request)
            ?: return badRequest("${kindParam.name} 必须是 ${kindParam.allowedText()}").asResult()

        missingPermission(kind)?.let { missing ->
            return Envelope.error(ErrorCode.PERMISSION_MISSING, "缺少权限：$missing").asResult()
        }

        if (!transferLock.tryAcquire(TRANSFER_WAIT_SECONDS, TimeUnit.SECONDS)) {
            return Envelope.error(ErrorCode.INTERNAL, "文件传输繁忙，请稍后重试").asResult()
        }

        val media = source.content(kind, id)
        if (media == null) {
            transferLock.release()
            return Envelope.error(ErrorCode.MEDIA_NOT_FOUND, "媒体不存在或已被删除").asResult()
        }

        val input = try {
            media.open()
        } catch (e: IOException) {
            transferLock.release()
            return Envelope.error(ErrorCode.INTERNAL, "打开文件失败").asResult()
        }

        return ApiResult.Stream(
            mimeType = media.mimeType,
            length = media.size,
            input = ReleaseOnClose(input, transferLock),
            extraHeaders = mapOf("Accept-Ranges" to "none"),
        )
    }

    private fun thumbnail(request: ApiRequest, params: Map<String, String>): ApiResult {
        disabledResult()?.let { return it }

        val id = params["id"]?.toLongOrNull() ?: return badRequest("媒体 id 非法").asResult()
        val kind = resolveKind(request)
            ?: return badRequest("${kindParam.name} 必须是 ${kindParam.allowedText()}").asResult()

        val size = when (val raw = request.queryParam(sizeParam.name)) {
            null -> sizeParam.defaultInt()
            else -> raw.toIntOrNull()
                ?: return badRequest("${sizeParam.name} 必须是整数").asResult()
        }
        if (size !in (sizeParam.min ?: 0)..(sizeParam.max ?: Long.MAX_VALUE)) {
            return badRequest(
                "${sizeParam.name} 只支持 ${sizeParam.allowedValues.joinToString(" / ")}",
            ).asResult()
        }

        missingPermission(kind)?.let { missing ->
            return Envelope.error(ErrorCode.PERMISSION_MISSING, "缺少权限：$missing").asResult()
        }

        val bytes = source.thumbnail(kind, id, size)
            ?: return Envelope.error(ErrorCode.MEDIA_NOT_FOUND, "缩略图不可用").asResult()

        return ApiResult.Stream(
            mimeType = "image/jpeg",
            length = bytes.size.toLong(),
            input = ByteArrayInputStream(bytes),
        )
    }

    private fun disabledResult(): ApiResult? =
        if (enabled()) null else Envelope.error(ErrorCode.CAPABILITY_DISABLED, "album 能力已关闭").asResult()

    /** 所有接口都必须明确 image 或 video；缺省、all 或其他值都返回 1001。 */
    private fun resolveKind(request: ApiRequest): MediaKind? =
        MediaKind.fromApiValue(request.queryParam(kindParam.name))

    private fun missingPermission(kind: MediaKind): String? =
        kind.permission.takeUnless { permissions.isGranted(it) }

    private fun missingAnyPermission(): String? =
        MediaKind.entries.firstNotNullOfOrNull { kind ->
            kind.permission.takeUnless { permissions.isGranted(it) }
        }

    /** 流关闭时释放传输锁；无论正常读完还是异常断开都只释放一次。 */
    private class ReleaseOnClose(
        input: InputStream,
        private val lock: Semaphore,
    ) : FilterInputStream(input) {

        private val released = AtomicBoolean(false)

        override fun close() {
            try {
                super.close()
            } finally {
                if (released.compareAndSet(false, true)) {
                    lock.release()
                }
            }
        }
    }

    companion object {
        const val DEFAULT_LIMIT = 500
        const val MAX_LIMIT = 1000
        const val DEFAULT_THUMBNAIL_SIZE = 320

        /** 等待其他传输结束的最长时间，超时返回 5001。 */
        private const val TRANSFER_WAIT_SECONDS = 30L
    }
}
