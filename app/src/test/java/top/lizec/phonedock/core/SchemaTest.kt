package top.lizec.phonedock.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@Serializable
private enum class SampleKind { ALPHA, BETA }

@Serializable
private data class SamplePayload(
    val id: Long,
    val name: String?,
    val tags: List<String>,
    val count: Int,
    val ratio: Double,
    val flag: Boolean = true,
    val kind: SampleKind = SampleKind.ALPHA,
)

class SchemaTest {

    private val schema: JsonObject =
        Schema.of(SamplePayload.serializer()).jsonObject

    private fun field(name: String): JsonObject =
        schema["fields"]!!.jsonObject[name]!!.jsonObject

    @Test
    fun `object schema lists every field`() {
        assertEquals("object", schema["type"]!!.jsonPrimitive.content)
        assertEquals(
            setOf("id", "name", "tags", "count", "ratio", "flag", "kind"),
            schema["fields"]!!.jsonObject.keys,
        )
    }

    @Test
    fun `primitive types are mapped`() {
        assertEquals("integer", field("id")["type"]!!.jsonPrimitive.content)
        assertEquals("int64", field("id")["format"]!!.jsonPrimitive.content)
        assertEquals("integer", field("count")["type"]!!.jsonPrimitive.content)
        assertEquals("number", field("ratio")["type"]!!.jsonPrimitive.content)
        assertEquals("boolean", field("flag")["type"]!!.jsonPrimitive.content)
        assertEquals("string", field("name")["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `nullability and defaults are exposed`() {
        assertTrue(field("name")["nullable"]?.jsonPrimitive?.content?.toBoolean() == true)
        assertTrue(field("flag")["optional"]?.jsonPrimitive?.content?.toBoolean() == true)
    }

    @Test
    fun `lists and enums are described`() {
        val tags = field("tags")
        assertEquals("array", tags["type"]!!.jsonPrimitive.content)
        assertEquals("string", tags["items"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        val kind = field("kind")
        assertEquals("string", kind["type"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("ALPHA", "BETA"),
            kind["enum"]!!.let { it as kotlinx.serialization.json.JsonArray }.map { it.jsonPrimitive.content },
        )
    }
}
