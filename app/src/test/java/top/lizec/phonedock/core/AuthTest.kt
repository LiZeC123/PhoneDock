package top.lizec.phonedock.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AuthTest {

    private var now: Long = 1_000_000L
    private lateinit var auth: Auth

    @Before
    fun setUp() {
        now = 1_000_000L
        auth = Auth(tokenProvider = { "1234" }, clock = { now })
    }

    @Test
    fun `valid bearer token passes`() {
        assertEquals(Auth.Verdict.OK, auth.verify("10.0.0.2", "Bearer 1234"))
    }

    @Test
    fun `bearer scheme is case insensitive`() {
        assertEquals(Auth.Verdict.OK, auth.verify("10.0.0.2", "bearer 1234"))
    }

    @Test
    fun `missing header is missing`() {
        assertEquals(Auth.Verdict.MISSING, auth.verify("10.0.0.2", null))
        assertEquals(Auth.Verdict.MISSING, auth.verify("10.0.0.2", "  "))
    }

    @Test
    fun `wrong token is invalid and counted`() {
        assertEquals(Auth.Verdict.INVALID, auth.verify("10.0.0.2", "Bearer 9999"))
        assertEquals(1, auth.failureCount("10.0.0.2"))
    }

    @Test
    fun `missing token is not counted`() {
        repeat(20) { assertEquals(Auth.Verdict.MISSING, auth.verify("10.0.0.2", null)) }
        assertEquals(0, auth.failureCount("10.0.0.2"))
        assertEquals(Auth.Verdict.OK, auth.verify("10.0.0.2", "Bearer 1234"))
    }

    @Test
    fun `ten failures lock the ip for sixty seconds`() {
        repeat(9) { assertEquals(Auth.Verdict.INVALID, auth.verify("10.0.0.2", "Bearer 9999")) }
        assertEquals(Auth.Verdict.LOCKED, auth.verify("10.0.0.2", "Bearer 9999"))
        assertTrue(auth.isLocked("10.0.0.2"))

        // 锁定期间即使 token 正确也拒绝
        assertEquals(Auth.Verdict.LOCKED, auth.verify("10.0.0.2", "Bearer 1234"))

        // 59 秒后仍锁定
        now += 59_000
        assertEquals(Auth.Verdict.LOCKED, auth.verify("10.0.0.2", "Bearer 1234"))

        // 61 秒后恢复
        now += 2_000
        assertFalse(auth.isLocked("10.0.0.2"))
        assertEquals(Auth.Verdict.OK, auth.verify("10.0.0.2", "Bearer 1234"))
    }

    @Test
    fun `lock is per ip`() {
        repeat(10) { auth.verify("10.0.0.2", "Bearer 9999") }
        assertTrue(auth.isLocked("10.0.0.2"))
        assertEquals(Auth.Verdict.OK, auth.verify("10.0.0.3", "Bearer 1234"))
    }

    @Test
    fun `failures outside window do not accumulate`() {
        repeat(9) { auth.verify("10.0.0.2", "Bearer 9999") }
        now += 61_000
        assertEquals(Auth.Verdict.INVALID, auth.verify("10.0.0.2", "Bearer 9999"))
        assertEquals(1, auth.failureCount("10.0.0.2"))
        assertFalse(auth.isLocked("10.0.0.2"))
    }

    @Test
    fun `successful auth clears failure window`() {
        repeat(5) { auth.verify("10.0.0.2", "Bearer 9999") }
        assertEquals(Auth.Verdict.OK, auth.verify("10.0.0.2", "Bearer 1234"))
        assertEquals(0, auth.failureCount("10.0.0.2"))
    }

    @Test
    fun `reset clears lock and counters`() {
        repeat(10) { auth.verify("10.0.0.2", "Bearer 9999") }
        auth.reset()
        assertFalse(auth.isLocked("10.0.0.2"))
        assertEquals(Auth.Verdict.OK, auth.verify("10.0.0.2", "Bearer 1234"))
    }

    @Test
    fun `token provider is read on every check`() {
        var current = "1111"
        val dynamic = Auth(tokenProvider = { current }, clock = { now })
        assertEquals(Auth.Verdict.OK, dynamic.verify("10.0.0.2", "Bearer 1111"))
        current = "2222"
        assertEquals(Auth.Verdict.INVALID, dynamic.verify("10.0.0.2", "Bearer 1111"))
        assertEquals(Auth.Verdict.OK, dynamic.verify("10.0.0.2", "Bearer 2222"))
    }
}
