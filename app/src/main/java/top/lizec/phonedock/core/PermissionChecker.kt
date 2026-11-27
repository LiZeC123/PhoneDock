package top.lizec.phonedock.core

/**
 * 权限检查抽象。Android 侧用 `Context.checkSelfPermission` 实现，
 * 测试里用可切换的假实现，避免把 Android API 带进核心逻辑。
 */
fun interface PermissionChecker {
    fun isGranted(permission: String): Boolean
}
