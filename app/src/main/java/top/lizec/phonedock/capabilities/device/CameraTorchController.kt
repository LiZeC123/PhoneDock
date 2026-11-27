package top.lizec.phonedock.capabilities.device

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/**
 * CameraManager 实现（DEV.md §7.1）。
 *
 * `setTorchMode` 本身不需要 CAMERA 权限，但相机被占用时抛 `CameraAccessException`；
 * 少数 ROM 会额外要求 CAMERA 权限，此时抛 `SecurityException`，统一转成可读错误。
 */
class CameraTorchController(context: Context) : TorchController {

    private val cameraManager = context.applicationContext
        .getSystemService(Context.CAMERA_SERVICE) as CameraManager

    @Volatile
    private var cachedCameraId: String? = null

    override fun setTorch(on: Boolean) {
        val cameraId = cachedCameraId ?: findFlashCameraId()?.also { cachedCameraId = it }
            ?: throw TorchException("设备没有可用的闪光灯")

        try {
            cameraManager.setTorchMode(cameraId, on)
        } catch (e: Exception) {
            throw TorchException(
                when (e) {
                    is SecurityException -> "缺少相机权限或系统不允许控制闪光灯"
                    else -> "闪光灯不可用（可能被相机占用）"
                },
            )
        }
    }

    private fun findFlashCameraId(): String? = cameraManager.cameraIdList.firstOrNull { id ->
        val characteristics = cameraManager.getCameraCharacteristics(id)
        characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    }
}
