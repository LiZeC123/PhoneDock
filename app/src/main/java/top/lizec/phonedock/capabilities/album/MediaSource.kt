package top.lizec.phonedock.capabilities.album

import java.io.InputStream

/**
 * 媒体读取抽象：Android 侧由 MediaStore 实现，测试里用内存假实现。
 * 所有方法都要求调用方已确认权限。
 */
interface MediaSource {

    /**
     * 分页查询。
     *
     * [sinceGenerationModified] 非空时只返回 `GENERATION_MODIFIED` **严格大于**该值的记录，
     * 并按 `generationModified` 升序返回，让调用方用固定水位顺序翻页；为空时按 `dateAdded` 倒序返回全量。
     * `total` 始终是当前过滤条件下（而不是整库）的总数。
     */
    fun page(kind: MediaKind, offset: Int, limit: Int, sinceGenerationModified: Long? = null): MediaPage

    /** 返回 null 表示媒体不存在（或已被删除）→ 业务码 3001。 */
    fun content(kind: MediaKind, id: Long): MediaContent?

    /** 返回 null 表示缩略图不可用 → 业务码 3001。 */
    fun thumbnail(kind: MediaKind, id: Long, size: Int): ByteArray?

    /** 当前水位：image 与 video 两个 collection 中最大的 `GENERATION_MODIFIED`；空库返回 0。 */
    fun currentVersion(): Long

    /**
     * 流式计算 SHA-256。返回 null 表示媒体不存在（或文件已被删除）→ 业务码 3001；
     * 读文件失败抛 [java.io.IOException]，由上层转 5001。
     */
    fun sha256(kind: MediaKind, id: Long): MediaDigest?
}

data class MediaPage(val total: Int, val items: List<MediaItem>)

/** [size] 为原始字节数，直接用于 `Content-Length`；[open] 必须返回可流式读取的输入流。 */
data class MediaContent(
    val mimeType: String,
    val size: Long,
    val open: () -> InputStream,
)

/**
 * [size] 是实际读取并参与哈希的字节数（正常情况下等于元数据里的 size），
 * [sha256] 为 64 位小写十六进制字符串。
 */
data class MediaDigest(val sha256: String, val size: Long)
