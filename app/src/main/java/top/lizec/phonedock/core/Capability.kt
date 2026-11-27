package top.lizec.phonedock.core

/**
 * 能力插件接口（DEV.md §5.2）。新增能力 = 新增 package + 注册一行，核心层零改动。
 */
interface Capability {
    val name: String
    val version: String
    val description: String
    val requiredPermissions: List<String>

    fun routes(): List<Route>

    /** 设置页的能力开关状态；关闭时接口返回 3003。默认常开。 */
    fun isEnabled(): Boolean = true
}
