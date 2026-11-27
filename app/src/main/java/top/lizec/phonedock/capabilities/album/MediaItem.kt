package top.lizec.phonedock.capabilities.album

import kotlinx.serialization.Serializable

/** 领域模型，字段与 MediaStore 投影一一对应。 */
data class MediaItem(
    val id: Long,
    val kind: MediaKind,
    val displayName: String,
    val mimeType: String,
    val size: Long,
    val dateAdded: Long,
    val dateModified: Long,
    val generationModified: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long?,
)

/** 对外 JSON 结构（DEV.md §6.7）。图片没有时长，序列化为 null。 */
@Serializable
data class MediaItemPayload(
    val id: Long,
    val kind: String,
    val displayName: String,
    val mimeType: String,
    val size: Long,
    val dateAdded: Long,
    val dateModified: Long,
    val generationModified: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long? = null,
)

@Serializable
data class MediaListPayload(
    val total: Int,
    val offset: Int,
    val limit: Int,
    val items: List<MediaItemPayload>,
)

/** `/v1/album/version` 的响应：当前媒体库的 GENERATION_MODIFIED 水位。 */
@Serializable
data class MediaVersionPayload(val version: Long)

/** `/v1/album/media/{id}/hash` 的响应：按需计算的 SHA-256（小写十六进制）。 */
@Serializable
data class MediaHashPayload(
    val id: Long,
    val kind: String,
    val size: Long,
    val sha256: String,
)

fun MediaItem.toPayload(): MediaItemPayload = MediaItemPayload(
    id = id,
    kind = kind.apiValue,
    displayName = displayName,
    mimeType = mimeType,
    size = size,
    dateAdded = dateAdded,
    dateModified = dateModified,
    generationModified = generationModified,
    width = width,
    height = height,
    durationMs = durationMs,
)
