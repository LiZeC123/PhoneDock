package top.lizec.phonedock.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import top.lizec.phonedock.MainActivity
import top.lizec.phonedock.PhoneDockApp
import top.lizec.phonedock.R
import top.lizec.phonedock.runtime.DockRuntime

/**
 * 常驻前台服务（DEV.md §9.1）：持有 HTTP 服务与 WifiLock。
 *
 * - `foregroundServiceType="dataSync"`，targetSdk 34+ 需要 FOREGROUND_SERVICE_DATA_SYNC 权限；
 * - 手动启停，不做开机自启；
 * - 服务销毁时关闭 HTTP 服务并释放 WifiLock。
 */
class DockService : Service() {

    private val runtime: DockRuntime
        get() = (application as PhoneDockApp).runtime

    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        startForegroundCompat(runtime.port)
        acquireWifiLock()
        runtime.start()
        // 被系统（或 ROM 清理）杀掉后请求重启：端口与 token 都在 SharedPreferences 里，可直接恢复
        return START_STICKY
    }

    override fun onDestroy() {
        runtime.stop()
        releaseWifiLock()
        super.onDestroy()
    }

    private fun shutdown() {
        runtime.stop()
        releaseWifiLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundCompat(port: Int) {
        val notification = buildNotification(port)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(port: Int): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("PhoneDock 运行中")
            .setContentText("端口 $port · 点击打开")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "PhoneDock 服务",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "表示局域网服务正在运行"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun acquireWifiLock() {
        val manager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val lock = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WIFI_LOCK_TAG).apply {
            setReferenceCounted(false)
        }
        if (!lock.isHeld) lock.acquire()
        wifiLock = lock
    }

    private fun releaseWifiLock() {
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    companion object {
        const val ACTION_START = "top.lizec.phonedock.action.START"
        const val ACTION_STOP = "top.lizec.phonedock.action.STOP"

        private const val CHANNEL_ID = "phonedock-service"
        private const val NOTIFICATION_ID = 1
        private const val WIFI_LOCK_TAG = "PhoneDock:WifiLock"

        fun start(context: Context) {
            val intent = Intent(context, DockService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DockService::class.java))
        }
    }
}
