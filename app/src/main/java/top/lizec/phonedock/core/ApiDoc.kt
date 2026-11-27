package top.lizec.phonedock.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * `/v1/capabilities` 的响应载荷（DEV.md §6.5 的扩展版）。
 *
 * 设计目标：**响应文本本身就可以作为对接文档**。所有字段要么来自运行时常量，
 * 要么由路由定义/序列化器生成，避免文档与实现脱节。
 */
@Serializable
data class ApiDoc(
    val apiVersion: String,
    val appVersion: String,
    val server: ServerInfo,
    val protocol: ProtocolInfo,
    val auth: AuthInfo,
    val envelope: EnvelopeInfo,
    val errors: List<ErrorInfo>,
    val capabilities: List<CapabilityInfo>,
)

@Serializable
data class ServerInfo(
    val port: Int,
    val ip: String,
    val uptimeSeconds: Long,
)

@Serializable
data class ProtocolInfo(
    val basePath: String,
    val transport: String,
    val contentType: String,
    val maxBodyBytes: Int,
    val readTimeoutMs: Int,
    val maxConcurrentRequests: Int,
    val notes: List<String>,
)

@Serializable
data class AuthInfo(
    val header: String,
    val scheme: String,
    val tokenFormat: String,
    val maxFailures: Int,
    val windowSeconds: Long,
    val lockSeconds: Long,
    val notes: List<String>,
)

@Serializable
data class EnvelopeInfo(
    val successCode: Int,
    val fields: List<FieldInfo>,
    val httpStatusNotes: List<String>,
)

@Serializable
data class FieldInfo(
    val name: String,
    val type: String,
    val description: String,
)

@Serializable
data class ErrorInfo(
    val code: Int,
    val httpStatus: Int,
    val name: String,
    val description: String,
)

@Serializable
data class CapabilityInfo(
    val name: String,
    val version: String,
    val description: String,
    val requiredPermissions: List<String>,
    val enabled: Boolean,
    val endpoints: List<EndpointInfo>,
)

@Serializable
data class EndpointInfo(
    val method: String,
    val path: String,
    val summary: String,
    val description: String,
    val auth: Boolean,
    val queryParams: List<ParamInfo>,
    val body: List<FieldInfo>,
    val responseType: String,
    val responseSchema: JsonElement?,
    val mimeTypes: List<String>,
    val errors: List<Int>,
    val notes: List<String>,
)

@Serializable
data class ParamInfo(
    val name: String,
    val type: String,
    val required: Boolean,
    val defaultValue: String?,
    val allowedValues: List<String>,
    val min: Long?,
    val max: Long?,
    val description: String,
)
