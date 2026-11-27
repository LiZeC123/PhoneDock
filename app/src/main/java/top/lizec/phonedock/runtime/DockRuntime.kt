package top.lizec.phonedock.runtime

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import top.lizec.phonedock.capabilities.album.AlbumCapability
import top.lizec.phonedock.capabilities.album.MediaPermissions
import top.lizec.phonedock.capabilities.album.MediaStoreMediaSource
import top.lizec.phonedock.capabilities.device.AndroidDeviceInfoProvider
import top.lizec.phonedock.capabilities.device.CameraTorchController
import top.lizec.phonedock.capabilities.device.DeviceCapability
import top.lizec.phonedock.core.Auth
import top.lizec.phonedock.core.AuthPolicy
import top.lizec.phonedock.core.ServerInfo
import top.lizec.phonedock.core.CapabilityRegistry
import top.lizec.phonedock.core.DockHttpServer
import top.lizec.phonedock.core.LogEntry
import top.lizec.phonedock.core.PermissionChecker
import top.lizec.phonedock.core.RequestLog
import top.lizec.phonedock.core.Router
import top.lizec.phonedock.core.capabilityRoutes

data class DockStatus(
    val running: Boolean,
    val token: String,
    val port: Int,
    val ip: String,
    val requestCount: Int,
    val albumPermissionGranted: Boolean,
    val lastError: String?,
) {
    val address: String get() = "http://$ip:$port"
}

/**
 * 运行时装配：设置 → 能力注册表 → 路由 → HTTP 服务。
 *
 * M1 由 Activity 手动启停（进程活着服务就在）；M5 会挪进 Foreground Service +
 * WifiLock，届时 [start]/[stop] 的职责下沉到 Service，本类保留装配逻辑。
 */
class DockRuntime(context: Context) {

    private val appContext = context.applicationContext
    private val settings = DockSettings(appContext)
    private val requestLog = RequestLog()
    private val startedAtMillis = System.currentTimeMillis()
    private val appVersion: String = resolveVersionName()

    private val permissionChecker = PermissionChecker { permission ->
        isGranted(permission)
    }

    private var server: DockHttpServer? = null

    @Volatile
    private var lastError: String? = null

    /** 相册能力需要的运行时权限（Android 13+）。 */
    val albumPermissions: List<String> = listOf(
        MediaPermissions.IMAGES,
        MediaPermissions.VIDEO,
    )

    fun hasAlbumPermissions(): Boolean = albumPermissions.all { permissionChecker.isGranted(it) }

    /**
     * Android 14+ 的“仅选中的照片”是部分授权：用户只勾了部分媒体也会拿到
     * READ_MEDIA_VISUAL_USER_SELECTED。这里把它视作已授予，接口只返回可见子集。
     */
    private fun isGranted(permission: String): Boolean {
        if (appContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return appContext.checkSelfPermission(PERMISSION_VISUAL_USER_SELECTED) ==
                PackageManager.PERMISSION_GRANTED
        }
        return false
    }

    @Synchronized
    fun start(): Boolean {
        if (server != null) return true
        lastError = null

        val port = settings.port
        val deviceProvider = AndroidDeviceInfoProvider(
            context = appContext,
            portProvider = { settings.port },
            startedAtMillis = startedAtMillis,
        )
        val registry = CapabilityRegistry().apply {
            register(DeviceCapability(deviceProvider, CameraTorchController(appContext)))
            register(
                AlbumCapability(
                    source = MediaStoreMediaSource(appContext),
                    permissions = permissionChecker,
                    enabled = { settings.albumEnabled },
                ),
            )
        }
        val authPolicy = AuthPolicy()
        val router = Router().apply {
            addAll(registry.routes())
            addAll(
                capabilityRoutes(registry, appVersion, authPolicy) {
                    ServerInfo(
                        port = settings.port,
                        ip = NetworkAddress.localIpv4().orEmpty(),
                        uptimeSeconds = (System.currentTimeMillis() - startedAtMillis) / 1000L,
                    )
                },
            )
        }
        val httpServer = DockHttpServer(
            port = port,
            router = router,
            auth = Auth(tokenProvider = { settings.token }, policy = authPolicy),
            requestLog = requestLog,
        )

        return try {
            httpServer.startServer()
            server = httpServer
            true
        } catch (e: Exception) {
            lastError = "端口 $port 启动失败：${e.message ?: e.javaClass.simpleName}"
            false
        }
    }

    @Synchronized
    fun stop() {
        server?.stopServer()
        server = null
    }

    var albumEnabled: Boolean
        get() = settings.albumEnabled
        set(value) {
            settings.albumEnabled = value
        }

    var port: Int
        get() = settings.port
        set(value) {
            settings.port = value
        }

    val recentRequests: List<LogEntry>
        get() = requestLog.snapshot()

    fun clearRequests() {
        requestLog.clear()
    }

    fun resetToken(): String {
        val token = settings.resetToken()
        lastError = null
        return token
    }

    fun status(): DockStatus = DockStatus(
        running = server?.isRunning == true,
        token = settings.token,
        port = settings.port,
        ip = NetworkAddress.localIpv4().orEmpty(),
        requestCount = requestLog.size,
        albumPermissionGranted = hasAlbumPermissions(),
        lastError = lastError,
    )

    companion object {
        val PORT_RANGE = DockSettings.MIN_PORT..DockSettings.MAX_PORT

        private const val PERMISSION_VISUAL_USER_SELECTED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
    }

    @Suppress("DEPRECATION")
    private fun resolveVersionName(): String = try {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName.orEmpty()
    } catch (e: Exception) {
        ""
    }
}
