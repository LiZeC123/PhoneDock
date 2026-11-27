package top.lizec.phonedock.core

import kotlinx.serialization.json.Json

/**
 * 全局 JSON 配置。手机端与 PC 端约定：
 * - 字段名使用小驼峰；
 * - `data` 为空时保留 `null`（信封结构稳定，PC 端不必做缺字段兼容）。
 */
val PhoneDockJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}
