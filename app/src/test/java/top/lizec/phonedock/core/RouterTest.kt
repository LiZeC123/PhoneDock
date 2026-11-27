package top.lizec.phonedock.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class RouterTest {

    private fun route(method: HttpMethod, path: String): Route =
        Route(method, path, testDoc()) { _, _ -> Envelope.ok().asResult() }

    private fun testDoc() = EndpointDoc(summary = "test", description = "test route")

    @Test
    fun `matches literal path`() {
        val router = Router().add(route(HttpMethod.GET, "/device/info"))
        assertNotNull(router.resolve(HttpMethod.GET, "/device/info"))
    }

    @Test
    fun `ignores trailing slash`() {
        val router = Router().add(route(HttpMethod.GET, "/device/info"))
        assertNotNull(router.resolve(HttpMethod.GET, "/device/info/"))
    }

    @Test
    fun `captures path parameter`() {
        val router = Router().add(route(HttpMethod.GET, "/album/media/{id}/content"))
        val resolved = router.resolve(HttpMethod.GET, "/album/media/12345/content")
        assertNotNull(resolved)
        assertEquals("12345", resolved!!.params["id"])
    }

    @Test
    fun `method mismatch does not resolve`() {
        val router = Router().add(route(HttpMethod.POST, "/device/ping"))
        assertNull(router.resolve(HttpMethod.GET, "/device/ping"))
    }

    @Test
    fun `different segment count does not resolve`() {
        val router = Router().add(route(HttpMethod.GET, "/device/info"))
        assertNull(router.resolve(HttpMethod.GET, "/device/info/extra"))
        assertNull(router.resolve(HttpMethod.GET, "/device"))
    }

    @Test
    fun `duplicate route is rejected`() {
        val router = Router().add(route(HttpMethod.GET, "/device/info"))
        try {
            router.add(route(HttpMethod.GET, "/device/info"))
            fail("重复路由应当直接报错，避免静默覆盖")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun `route path must be absolute`() {
        try {
            Router().add(route(HttpMethod.GET, "device/info"))
            fail("路由必须以 / 开头")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }
}
