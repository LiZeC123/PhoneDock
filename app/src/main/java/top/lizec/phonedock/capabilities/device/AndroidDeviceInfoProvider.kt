package top.lizec.phonedock.capabilities.device

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import top.lizec.phonedock.runtime.NetworkAddress

/**
 * Android 侧取值实现。所有系统调用集中在这里，核心层保持可单测。
 *
 * @param portProvider 当前监听端口（设置页可改，改后重启服务生效）
 * @param startedAtMillis 服务启动时间，用于 uptimeSeconds
 */
class AndroidDeviceInfoProvider(
    private val context: Context,
    private val portProvider: () -> Int,
    private val startedAtMillis: Long,
) : DeviceInfoProvider {

    override fun snapshot(): DeviceInfo {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val statFs = StatFs(Environment.getDataDirectory().absolutePath)
        return DeviceInfo(
            model = Build.MODEL.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            appVersion = appVersion(),
            batteryLevel = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: UNKNOWN,
            batteryCharging = battery?.isCharging ?: false,
            storageFreeBytes = statFs.availableBytes,
            storageTotalBytes = statFs.totalBytes,
            ip = NetworkAddress.localIpv4().orEmpty(),
            port = portProvider(),
            uptimeSeconds = ((System.currentTimeMillis() - startedAtMillis) / 1000L).coerceAtLeast(0L),
        )
    }

    @Suppress("DEPRECATION")
    private fun appVersion(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    } catch (e: Exception) {
        ""
    }

    private companion object {
        const val UNKNOWN = -1
    }
}
