package top.lizec.phonedock.core

/**
 * 业务错误码。**单一事实来源**：`/v1/capabilities` 的错误目录直接由本枚举生成，
 * 因此文档与代码不会漂移。
 *
 * @param code 信封里的 `code` 字段
 * @param httpStatus 该错误对应的 HTTP 传输层状态码
 * @param defaultMessage 未显式提供 message 时的默认文案
 * @param description 面向接入方的说明
 */
enum class ErrorCode(
    val code: Int,
    val httpStatus: Int,
    val defaultMessage: String,
    val description: String,
) {
    OK(0, 200, "ok", "成功"),
    BAD_REQUEST(1001, 200, "参数错误", "缺参、类型错误、取值不在允许范围"),
    BAD_PAGINATION(1002, 200, "分页参数越界", "offset 为负，或 limit 不在 1..1000"),
    UNKNOWN_PATH(1004, 404, "路径不存在", "接口不存在或方法不被支持（405 同样返回本码）"),
    MISSING_TOKEN(2001, 401, "缺少 token", "未携带 Authorization: Bearer <token>"),
    INVALID_TOKEN(2002, 401, "token 错误", "token 与手机端不一致"),
    AUTH_LOCKED(2003, 429, "认证失败次数超限", "同一 IP 1 分钟内失败 ≥10 次，锁定 60 秒"),
    MEDIA_NOT_FOUND(3001, 200, "媒体不存在", "媒体或缩略图不可用，可能已被删除"),
    PERMISSION_MISSING(3002, 200, "所需权限未授予", "能力需要的运行时权限未授予"),
    CAPABILITY_DISABLED(3003, 200, "能力未启用", "该能力已在手机设置页关闭"),
    INTERNAL(5001, 200, "内部错误", "服务端异常（含 IO 异常），message 会带异常类名"),
    ;
}
