package top.lizec.phonedock.runtime

import android.content.Context
import java.security.SecureRandom

/**
 * 极简持久化（DEV.md §4：只存 token 与端口，不存媒体状态）。
 */
class DockSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val random = SecureRandom()

    /** 首次读取时生成并落盘，之后重启不变。 */
    val token: String
        get() = prefs.getString(KEY_TOKEN, null) ?: resetToken()

    fun resetToken(): String {
        val value = (MIN_TOKEN + random.nextInt(TOKEN_RANGE)).toString()
        prefs.edit().putString(KEY_TOKEN, value).apply()
        return value
    }

    /** 相册能力开关（DEV.md §8 设置页“能力开关”）。 */
    var albumEnabled: Boolean
        get() = prefs.getBoolean(KEY_ALBUM_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ALBUM_ENABLED, value).apply()
        }

    var port: Int
        get() = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        set(value) {
            prefs.edit().putInt(KEY_PORT, value.coerceIn(MIN_PORT, MAX_PORT)).apply()
        }

    companion object {
        const val DEFAULT_PORT = 8765
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535

        private const val PREFS = "phonedock"
        private const val KEY_TOKEN = "phonedock.token"
        private const val KEY_PORT = "phonedock.port"
        private const val KEY_ALBUM_ENABLED = "phonedock.album_enabled"

        /** 4 位数字 token：1000..9999（DEV.md §6.4）。 */
        private const val MIN_TOKEN = 1000
        private const val TOKEN_RANGE = 9000
    }
}
