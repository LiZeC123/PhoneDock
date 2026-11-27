package top.lizec.phonedock.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestLogTest {

    @Test
    fun `keeps newest first and drops oldest beyond capacity`() {
        val log = RequestLog(capacity = 3, clock = { 0L })
        log.record("GET", "/a", 200, 0, 1, "1.1.1.1")
        log.record("GET", "/b", 200, 0, 1, "1.1.1.1")
        log.record("GET", "/c", 200, 0, 1, "1.1.1.1")
        log.record("GET", "/d", 200, 0, 1, "1.1.1.1")

        assertEquals(3, log.size)
        val snapshot = log.snapshot()
        assertEquals(listOf("/d", "/c", "/b"), snapshot.map { it.path })
    }

    @Test
    fun `records status code and duration`() {
        val log = RequestLog(capacity = 5, clock = { 42L })
        log.record("POST", "/v1/device/ping", 200, 0, 7, "10.0.0.2")
        val entry = log.snapshot().single()
        assertEquals(42L, entry.at)
        assertEquals("POST", entry.method)
        assertEquals(200, entry.httpStatus)
        assertEquals(0, entry.code)
        assertEquals(7L, entry.durationMs)
        assertEquals("10.0.0.2", entry.ip)
    }

    @Test
    fun `default capacity is 200`() {
        assertEquals(200, RequestLog.DEFAULT_CAPACITY)
        val log = RequestLog()
        repeat(250) { log.record("GET", "/x", 200, 0, 1, "ip") }
        assertTrue(log.size == 200)
    }

    @Test
    fun `clear empties the log`() {
        val log = RequestLog(capacity = 5)
        log.record("GET", "/a", 200, 0, 1, "ip")
        log.clear()
        assertEquals(0, log.size)
        assertTrue(log.snapshot().isEmpty())
    }
}
