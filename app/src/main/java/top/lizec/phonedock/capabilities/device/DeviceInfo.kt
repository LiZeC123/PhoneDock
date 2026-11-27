package top.lizec.phonedock.capabilities.device

import kotlinx.serialization.Serializable

/**
 * `GET /v1/device/info` 的载荷，字段与 DEV.md §6.6 一致。
 * 全部为纯数据，Android 相关的取值放在 [DeviceInfoProvider] 实现里。
 */
@Serializable
data class DeviceInfo(
    val model: String,
    val manufacturer: String,
    val androidVersion: String,
    val appVersion: String,
    val batteryLevel: Int,
    val batteryCharging: Boolean,
    val storageFreeBytes: Long,
    val storageTotalBytes: Long,
    val ip: String,
    val port: Int,
    val uptimeSeconds: Long,
)

interface DeviceInfoProvider {
    fun snapshot(): DeviceInfo
}
