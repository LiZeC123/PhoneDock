package top.lizec.phonedock.capabilities.album

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.roundToInt

/**
 * MediaStore 实现。所有 Android / SQL 细节都限制在本文件内。
 *
 * 真机约束（Xiaomi Android 13 实测）：
 * 1. `images`/`video` 查询**不能投影 `media_type`**，否则 MediaProvider 抛
 *    `IllegalArgumentException: Invalid column media_type`。因此 `kind` 不再从游标推断，
 *    直接由调用方指定的 collection 决定。
 * 2. 分页**不依赖 provider 的 LIMIT**：该 ROM 会在 sortOrder 里拒绝 `LIMIT` token
 *    （`IllegalArgumentException: Invalid token LIMIT`），因此排序只给 ORDER BY，
 *    offset/limit 通过游标 `moveToPosition` + 计数在本地完成。
 *
 * 增量同步依赖 `GENERATION_MODIFIED`（API 30+，全卷单调递增，可安全比较）。
 * 个别 ROM 可能拒绝该列，此时通过一次性探测降级为 `DATE_MODIFIED`：
 * 语义仍是“只返回比水位新/改过的记录”，但同一秒内的多次修改可能漏检。
 *
 * 游标读取全部做防御式处理，列缺失时降级为默认值而不是崩溃。
 */
class MediaStoreMediaSource(private val context: Context) : MediaSource {

    /** null = 尚未探测；false = 该 ROM 不支持 generation_modified，全程降级。 */
    @Volatile
    private var generationColumnSupported: Boolean? = null

    override fun page(
        kind: MediaKind,
        offset: Int,
        limit: Int,
        sinceGenerationModified: Long?,
    ): MediaPage {
        val target = targetOf(kind)
        val supported = generationSupported()
        val generationColumn = generationColumn(supported)
        val selection = sinceGenerationModified?.let { "$generationColumn > ?" }
        val selectionArgs = sinceGenerationModified?.let { arrayOf(it.toString()) }
        val sortOrder = if (sinceGenerationModified == null) {
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
        } else {
            // 增量模式按 generation 升序：翻页期间新写入的记录只会追加在末尾，不会挤动已读页
            "$generationColumn ASC, ${MediaStore.MediaColumns._ID} ASC"
        }
        return MediaPage(
            total = count(target, selection, selectionArgs),
            items = queryPage(target, kind, offset, limit, selection, selectionArgs, sortOrder, supported),
        )
    }

    override fun content(kind: MediaKind, id: Long): MediaContent? {
        val metadata = metadataOf(kind, id) ?: return null
        val resolver = context.contentResolver
        val uri = contentUri(kind, id)
        return MediaContent(
            mimeType = metadata.mimeType,
            size = metadata.size,
            open = { resolver.openInputStream(uri) ?: throw IOException("openInputStream 返回 null") },
        )
    }

    override fun thumbnail(kind: MediaKind, id: Long, size: Int): ByteArray? = try {
        val raw = context.contentResolver
            .loadThumbnail(contentUri(kind, id), Size(size, size), null)
        // 部分 ROM 返回的缩略图会比请求尺寸大（实测 320 → 428x571），统一再缩一次
        val bitmap = scaleToFit(raw, size)
        ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, output)
            output.toByteArray()
        }
    } catch (e: Exception) {
        // 文件被删除 / 缩略图损坏 / 权限被撤销，统一按“不可用”处理
        null
    }

    override fun currentVersion(): Long {
        val column = generationColumn(generationSupported())
        return maxOf(
            maxGeneration(targetOf(MediaKind.IMAGE), column),
            maxGeneration(targetOf(MediaKind.VIDEO), column),
        )
    }

    override fun sha256(kind: MediaKind, id: Long): MediaDigest? {
        // 先确认媒体行存在，避免把“文件已被删除”误报成 5001
        metadataOf(kind, id) ?: return null
        val input = try {
            context.contentResolver.openInputStream(contentUri(kind, id))
                ?: throw IOException("openInputStream 返回 null")
        } catch (e: FileNotFoundException) {
            // 查询到元数据之后、打开文件之前被删除
            return null
        }
        return Sha256.of(input)
    }

    private fun scaleToFit(bitmap: Bitmap, maxSize: Int): Bitmap {
        val longestSide = maxOf(bitmap.width, bitmap.height)
        if (longestSide <= maxSize || longestSide == 0) return bitmap
        val scale = maxSize.toFloat() / longestSide
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    private fun queryPage(
        target: Target,
        requestedKind: MediaKind,
        offset: Int,
        limit: Int,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String,
        generationSupported: Boolean,
    ): List<MediaItem> {
        // 注意：sortOrder 里不能出现 LIMIT/OFFSET，否则 MediaProvider 抛 Invalid token
        val items = mutableListOf<MediaItem>()
        context.contentResolver.query(
            target.uri,
            projection(target.includeDuration, generationSupported),
            selection,
            selectionArgs,
            sortOrder,
        )?.use { cursor ->
            if (offset >= cursor.count || !cursor.moveToPosition(offset)) return emptyList()
            val columns = Columns.of(cursor)
            do {
                items += readItem(cursor, columns, requestedKind)
            } while (items.size < limit && cursor.moveToNext())
        }
        return items
    }

    private fun count(target: Target, selection: String?, selectionArgs: Array<String>?): Int =
        context.contentResolver.query(
            target.uri,
            arrayOf(MediaStore.MediaColumns._ID),
            selection,
            selectionArgs,
            null,
        )?.use { it.count } ?: 0

    /** 某个 collection 当前最大的 generation；空表或列缺失返回 0。 */
    private fun maxGeneration(target: Target, column: String): Long =
        context.contentResolver.query(
            target.uri,
            arrayOf(column),
            null,
            null,
            "$column DESC",
        )?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) 0L else cursor.getLong(0)
        } ?: 0L

    private fun readItem(cursor: Cursor, columns: Columns, requestedKind: MediaKind): MediaItem {
        val dateModified = cursor.longAt(columns.dateModified)
        val generationModified = if (columns.generationModified >= 0) {
            cursor.longAt(columns.generationModified)
        } else {
            dateModified
        }
        val duration = if (requestedKind == MediaKind.VIDEO && columns.duration >= 0 && !cursor.isNull(columns.duration)) {
            cursor.longAt(columns.duration)
        } else {
            null
        }
        return MediaItem(
            id = cursor.longAt(columns.id),
            kind = requestedKind,
            displayName = cursor.stringAt(columns.displayName),
            mimeType = cursor.stringAt(columns.mimeType),
            size = cursor.longAt(columns.size),
            dateAdded = cursor.longAt(columns.dateAdded),
            dateModified = dateModified,
            generationModified = generationModified,
            width = cursor.intAt(columns.width),
            height = cursor.intAt(columns.height),
            durationMs = duration?.takeIf { it > 0 },
        )
    }

    private fun metadataOf(kind: MediaKind, id: Long): Metadata? {
        val target = targetOf(kind)
        val selection = "${MediaStore.MediaColumns._ID} = ?"
        context.contentResolver.query(
            target.uri,
            arrayOf(MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE),
            selection,
            arrayOf(id.toString()),
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            return Metadata(
                mimeType = cursor.getString(0).orEmpty().ifEmpty { FALLBACK_MIME },
                size = cursor.getLong(1),
            )
        }
        return null
    }

    /**
     * 探测该 ROM 是否支持 `generation_modified` 列（只探测一次）。
     * 不支持时把增量语义降级到 `date_modified`，保证接口仍可用。
     */
    private fun generationSupported(): Boolean =
        generationColumnSupported ?: probeGenerationColumn().also { generationColumnSupported = it }

    private fun probeGenerationColumn(): Boolean = try {
        context.contentResolver.query(
            targetOf(MediaKind.IMAGE).uri,
            arrayOf(GENERATION_MODIFIED_COLUMN),
            null,
            null,
            null,
        )?.use { cursor ->
            cursor.getColumnIndex(GENERATION_MODIFIED_COLUMN) >= 0
        } ?: false
    } catch (e: IllegalArgumentException) {
        false
    }

    private fun generationColumn(supported: Boolean): String =
        if (supported) GENERATION_MODIFIED_COLUMN else MediaStore.MediaColumns.DATE_MODIFIED

    private fun targetOf(kind: MediaKind): Target = when (kind) {
        MediaKind.IMAGE -> Target(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, includeDuration = false)
        MediaKind.VIDEO -> Target(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, includeDuration = true)
    }

    private fun contentUri(kind: MediaKind, id: Long): Uri {
        val base = when (kind) {
            MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            MediaKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        return ContentUris.withAppendedId(base, id)
    }

    private fun Cursor.longAt(index: Int): Long = if (index >= 0) getLong(index) else 0L

    private fun Cursor.intAt(index: Int): Int = if (index >= 0) getInt(index) else 0

    private fun Cursor.stringAt(index: Int): String =
        if (index >= 0 && !isNull(index)) getString(index).orEmpty() else ""

    private fun projection(includeDuration: Boolean, includeGeneration: Boolean): Array<String> = buildList {
        add(MediaStore.MediaColumns._ID)
        add(MediaStore.MediaColumns.DISPLAY_NAME)
        add(MediaStore.MediaColumns.MIME_TYPE)
        add(MediaStore.MediaColumns.SIZE)
        add(MediaStore.MediaColumns.DATE_ADDED)
        add(MediaStore.MediaColumns.DATE_MODIFIED)
        // 不支持该列的 ROM 不能投影它，否则 MediaProvider 直接抛 IllegalArgumentException
        if (includeGeneration) add(GENERATION_MODIFIED_COLUMN)
        add(MediaStore.MediaColumns.WIDTH)
        add(MediaStore.MediaColumns.HEIGHT)
        if (includeDuration) add(DURATION_COLUMN)
    }.toTypedArray()

    private class Target(val uri: Uri, val includeDuration: Boolean)

    private data class Metadata(val mimeType: String, val size: Long)

    private class Columns(
        val id: Int,
        val displayName: Int,
        val mimeType: Int,
        val size: Int,
        val dateAdded: Int,
        val dateModified: Int,
        val generationModified: Int,
        val width: Int,
        val height: Int,
        val duration: Int,
    ) {
        companion object {
            fun of(cursor: Cursor) = Columns(
                id = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID),
                displayName = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME),
                mimeType = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE),
                size = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE),
                dateAdded = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED),
                dateModified = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED),
                generationModified = cursor.getColumnIndex(GENERATION_MODIFIED_COLUMN),
                width = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH),
                height = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT),
                duration = cursor.getColumnIndex(DURATION_COLUMN),
            )
        }
    }

    private companion object {
        const val DURATION_COLUMN = "duration"
        const val GENERATION_MODIFIED_COLUMN = "generation_modified"
        const val THUMBNAIL_QUALITY = 85
        const val FALLBACK_MIME = "application/octet-stream"
    }
}
