package top.lizec.phonedock.core

class ResolvedRoute(val route: Route, val params: Map<String, String>)

/**
 * 极简路由表：按 method + 路径段精确匹配，支持 `{name}` 占位符。
 * 不做正则、不做通配符——接口清单由能力注册表静态决定。
 */
class Router {

    private class Compiled(val route: Route, val segments: List<String>)

    private val compiled = mutableListOf<Compiled>()

    fun add(route: Route): Router {
        require(route.path.startsWith("/")) { "路由必须以 / 开头：${route.path}" }
        require(compiled.none { it.route.method == route.method && it.route.path == route.path }) {
            "路由重复：${route.method} ${route.path}"
        }
        compiled += Compiled(route, split(route.path))
        return this
    }

    fun addAll(routes: Iterable<Route>): Router {
        routes.forEach { add(it) }
        return this
    }

    fun resolve(method: HttpMethod, path: String): ResolvedRoute? {
        val requestSegments = split(path)
        for (candidate in compiled) {
            if (candidate.route.method != method) continue
            if (candidate.segments.size != requestSegments.size) continue

            val params = LinkedHashMap<String, String>()
            var matched = true
            for (index in candidate.segments.indices) {
                val pattern = candidate.segments[index]
                val actual = requestSegments[index]
                if (pattern.length > 2 && pattern.startsWith("{") && pattern.endsWith("}")) {
                    params[pattern.substring(1, pattern.length - 1)] = actual
                } else if (pattern != actual) {
                    matched = false
                    break
                }
            }
            if (matched) return ResolvedRoute(candidate.route, params)
        }
        return null
    }

    val size: Int get() = compiled.size

    private fun split(path: String): List<String> =
        path.trim('/').split('/').filter { it.isNotEmpty() }
}
