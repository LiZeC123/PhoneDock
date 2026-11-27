package top.lizec.phonedock.core

import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * 从 kotlinx.serialization 的描述符生成响应结构说明。
 *
 * 这是“文档与代码一致”的关键：schema 直接由**实际用于编码的序列化器**推导，
 * 改了 data class 字段，`/v1/capabilities` 里的结构说明会跟着变。
 *
 * 生成的是 PhoneDock 自定义的轻量结构（type/fields/items/enum/nullable/optional），
 * 不是标准 JSON Schema。
 */
object Schema {

    fun of(descriptor: SerialDescriptor): JsonElement = element(descriptor)

    fun of(serializer: KSerializer<*>): JsonElement = element(serializer.descriptor)

    private fun element(descriptor: SerialDescriptor): JsonElement = when (descriptor.kind) {
        StructureKind.CLASS, StructureKind.OBJECT -> objectSchema(descriptor)

        StructureKind.LIST -> buildJsonObject {
            put("type", JsonPrimitive("array"))
            put("items", element(descriptor.getElementDescriptor(0)))
        }

        StructureKind.MAP -> buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("additionalValues", element(descriptor.getElementDescriptor(1)))
        }

        else -> primitiveSchema(descriptor)
    }

    private fun objectSchema(descriptor: SerialDescriptor): JsonObject {
        // 信封/载荷里的 JsonElement 字段（如 Envelope.data）无法进一步推导，标为 any
        if (descriptor.serialName == JSON_ELEMENT_SERIAL_NAME) {
            return buildJsonObject { put("type", JsonPrimitive("any")) }
        }
        val fields = LinkedHashMap<String, JsonElement>()
        for (index in 0 until descriptor.elementsCount) {
            val name = descriptor.getElementName(index)
            val child = descriptor.getElementDescriptor(index)
            val childSchema = element(child) as? JsonObject ?: JsonObject(emptyMap())
            val extras = buildJsonObject {
                if (child.isNullable) put("nullable", JsonPrimitive(true))
                if (descriptor.isElementOptional(index)) put("optional", JsonPrimitive(true))
            }
            fields[name] = JsonObject(childSchema + extras)
        }
        return buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("fields", JsonObject(fields))
        }
    }

    private fun primitiveSchema(descriptor: SerialDescriptor): JsonElement = when (descriptor.kind) {
        PrimitiveKind.INT -> typed("integer")
        PrimitiveKind.LONG -> buildJsonObject {
            put("type", JsonPrimitive("integer"))
            put("format", JsonPrimitive("int64"))
        }

        PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> typed("number")
        PrimitiveKind.BOOLEAN -> typed("boolean")
        PrimitiveKind.STRING, PrimitiveKind.CHAR -> typed("string")

        SerialKind.ENUM -> buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("enum", JsonArray(descriptor.elementNames.map { JsonPrimitive(it) }))
        }

        else -> typed("any")
    }

    private fun typed(type: String): JsonObject = buildJsonObject { put("type", JsonPrimitive(type)) }

    private const val JSON_ELEMENT_SERIAL_NAME = "kotlinx.serialization.json.JsonElement"
}
