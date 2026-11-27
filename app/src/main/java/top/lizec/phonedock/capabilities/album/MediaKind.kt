package top.lizec.phonedock.capabilities.album

/**
 * 相册能力的运行时权限名。写成字符串常量，避免核心逻辑依赖 android.Manifest，
 * 也让 JVM 单测可以在没有 Android 运行时的情况下引用。
 */
object MediaPermissions {
    const val IMAGES = "android.permission.READ_MEDIA_IMAGES"
    const val VIDEO = "android.permission.READ_MEDIA_VIDEO"
}

/**
 * 媒体类型。所有 album 接口（元数据、哈希、原文件、缩略图）都必须明确指定
 * image 或 video，不再有 all：图片与视频分别落在两个 MediaStore collection，
 * 合并分页需要额外归并逻辑，v1.1 起由调用方按类型分别同步。
 */
enum class MediaKind(val apiValue: String, val permission: String) {
    IMAGE("image", MediaPermissions.IMAGES),
    VIDEO("video", MediaPermissions.VIDEO),
    ;

    companion object {
        fun fromApiValue(value: String?): MediaKind? =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) }
    }
}
