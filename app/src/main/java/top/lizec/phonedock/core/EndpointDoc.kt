package top.lizec.phonedock.core

import kotlinx.serialization.json.JsonElement

/**
 * 路由自带的接口说明。和 [Route] 放在一起，新增接口必须同时写清楚契约，
 * `/v1/capabilities` 会原样输出。
 */
data class EndpointDoc(
    val summary: String,
    val description: String,
    val queryParams: List<ParamInfo> = emptyList(),
    val body: List<FieldInfo> = emptyList(),
    val responseType: String = "json",
    val responseSchema: JsonElement? = null,
    val mimeTypes: List<String> = emptyList(),
    val errors: List<Int> = emptyList(),
    val notes: List<String> = emptyList(),
) {
    init {
        require(summary.isNotBlank()) { "summary 不能为空" }
        require(description.isNotBlank()) { "description 不能为空" }
    }
}

/**
 * 查询参数声明。**同时用于参数校验与文档生成**，改默认值/范围时文档自动同步。
 */
data class QueryParamSpec(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = false,
    val defaultValue: String? = null,
    val allowedValues: List<String> = emptyList(),
    val min: Long? = null,
    val max: Long? = null,
) {
    fun toInfo(): ParamInfo = ParamInfo(
        name = name,
        type = type,
        required = required,
        defaultValue = defaultValue,
        allowedValues = allowedValues,
        min = min,
        max = max,
        description = description,
    )

    fun defaultInt(): Int = defaultValue?.toIntOrNull() ?: 0

    fun allowedText(): String = allowedValues.joinToString(" / ")
}

/** 路由说明 → 对外文档，路径统一补上 /v1 前缀。 */
fun EndpointDoc.toInfo(method: HttpMethod, path: String): EndpointInfo = EndpointInfo(
    method = method.name,
    path = "${CapabilityRegistry.API_PREFIX}$path",
    summary = summary,
    description = description,
    auth = true,
    queryParams = queryParams,
    body = body,
    responseType = responseType,
    responseSchema = responseSchema,
    mimeTypes = mimeTypes,
    errors = errors,
    notes = notes,
)
