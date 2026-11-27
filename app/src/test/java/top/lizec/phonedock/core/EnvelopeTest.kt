package top.lizec.phonedock.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@Serializable
private data class Payload(val hello: String, val count: Int)

class EnvelopeTest {

    @Test
    fun `error envelope keeps data null`() {
        val json = PhoneDockJson.encodeToString(
            Envelope.serializer(),
            Envelope.error(ErrorCode.INVALID_TOKEN, "token 错误"),
        )
        val root = PhoneDockJson.parseToJsonElement(json).jsonObject
        assertEquals(ErrorCode.INVALID_TOKEN.code, root["code"]!!.jsonPrimitive.content.toInt())
        assertEquals("token 错误", root["message"]!!.jsonPrimitive.content)
        assertTrue(root["data"] is JsonNull)
    }

    @Test
    fun `okData embeds serialized payload`() {
        val envelope = okData(Payload("world", 2))
        val root = PhoneDockJson.parseToJsonElement(
            PhoneDockJson.encodeToString(Envelope.serializer(), envelope),
        ).jsonObject
        assertEquals(0, root["code"]!!.jsonPrimitive.content.toInt())
        val data = root["data"]!!.jsonObject
        assertEquals("world", data["hello"]!!.jsonPrimitive.content)
        assertEquals(2, data["count"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `badRequest helper uses 1001`() {
        val envelope = badRequest("bad")
        assertEquals(ErrorCode.BAD_REQUEST.code, envelope.code)
        assertEquals("bad", envelope.message)
        assertNull(envelope.data)
    }
}
