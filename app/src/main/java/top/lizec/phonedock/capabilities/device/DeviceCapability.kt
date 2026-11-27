package top.lizec.phonedock.capabilities.device

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.lizec.phonedock.core.ApiRequest
import top.lizec.phonedock.core.ApiResult
import top.lizec.phonedock.core.Capability
import top.lizec.phonedock.core.EndpointDoc
import top.lizec.phonedock.core.Envelope
import top.lizec.phonedock.core.ErrorCode
import top.lizec.phonedock.core.FieldInfo
import top.lizec.phonedock.core.HttpMethod
import top.lizec.phonedock.core.PhoneDockJson
import top.lizec.phonedock.core.Route
import top.lizec.phonedock.core.Schema
import top.lizec.phonedock.core.asResult
import top.lizec.phonedock.core.badRequest
import top.lizec.phonedock.core.okData

/**
 * `device` 能力（DEV.md §7.1）：设备信息、ping 回显、手电筒。
 * 每条路由自带 [EndpointDoc]，会原样出现在 `/v1/capabilities` 里。
 */
class DeviceCapability(
    private val provider: DeviceInfoProvider,
    private val torch: TorchController,
    private val clock: () -> Long = System::currentTimeMillis,
) : Capability {

    override val name: String = "device"
    override val version: String = "1.0"
    override val description: String = "设备信息与基础命令"
    override val requiredPermissions: List<String> = emptyList()

    override fun routes(): List<Route> = listOf(
        Route(
            method = HttpMethod.GET,
            path = "/device/info",
            doc = EndpointDoc(
                summary = "设备信息",
                description = "返回型号、厂商、系统版本、电量与充电状态、存储空间、局域网地址与端口、服务运行时长。",
                responseSchema = Schema.of(DeviceInfo.serializer()),
                errors = listOf(ErrorCode.INTERNAL.code),
                notes = listOf("uptimeSeconds 是服务启动至今的秒数，不是开机时长"),
            ),
        ) { _, _ -> okData(provider.snapshot()).asResult() },

        Route(
            method = HttpMethod.POST,
            path = "/device/ping",
            doc = EndpointDoc(
                summary = "回显测试",
                description = "把请求体中的 echo 原样返回，并附带服务器时间；用于验证 POST + JSON 解析链路。",
                body = listOf(FieldInfo("echo", "string", "任意字符串，会被原样回显")),
                responseSchema = Schema.of(PingResult.serializer()),
                errors = listOf(ErrorCode.BAD_REQUEST.code),
            ),
        ) { request, _ -> ping(request) },

        Route(
            method = HttpMethod.POST,
            path = "/device/flashlight",
            doc = EndpointDoc(
                summary = "手电筒开关",
                description = "打开或关闭手机闪光灯。设备需有闪光灯，且未被相机占用。",
                body = listOf(FieldInfo("on", "boolean", "true 开灯，false 关灯")),
                responseSchema = Schema.of(FlashlightResult.serializer()),
                errors = listOf(ErrorCode.BAD_REQUEST.code, ErrorCode.INTERNAL.code),
                notes = listOf("失败时 message 说明原因：无闪光灯 / 被相机占用 / 系统限制"),
            ),
        ) { request, _ -> flashlight(request) },
    )

    private fun ping(request: ApiRequest): ApiResult {
        val echo = runCatching {
            PhoneDockJson.parseToJsonElement(request.body).jsonObject["echo"]?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: return badRequest("body 必须是 JSON 对象，且包含字符串字段 echo").asResult()
        return okData(PingResult(echo = echo, serverTime = clock() / 1000)).asResult()
    }

    private fun flashlight(request: ApiRequest): ApiResult {
        val on = runCatching {
            PhoneDockJson.parseToJsonElement(request.body).jsonObject["on"]?.jsonPrimitive?.booleanOrNull
        }.getOrNull() ?: return badRequest("body 必须是 JSON 对象，且包含布尔字段 on").asResult()

        return try {
            torch.setTorch(on)
            okData(FlashlightResult(on)).asResult()
        } catch (e: TorchException) {
            Envelope.error(ErrorCode.INTERNAL, e.message ?: "闪光灯不可用").asResult()
        }
    }
}

@Serializable
data class PingResult(val echo: String, val serverTime: Long)

@Serializable
data class FlashlightResult(val on: Boolean)
