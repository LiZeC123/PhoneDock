package top.lizec.phonedock.capabilities.device

/**
 * 手电筒控制抽象。厂商差异（无闪光灯 / 被相机占用 / ROM 要求 CAMERA 权限）
 * 统一转成 [TorchException]，让能力层只关心成功与失败。
 */
fun interface TorchController {
    fun setTorch(on: Boolean)
}

class TorchException(message: String) : Exception(message)
