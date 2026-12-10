package ai.antigem.box.mcp.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Foreground service keeping [BoxMcpHttpServer] alive while cloned virtual apps are in foreground.
 */
class BoxMcpService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            BoxMcpHttpServer.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val port = intent?.getIntExtra(EXTRA_PORT, BoxMcpHttpServer.DEFAULT_PORT) ?: BoxMcpHttpServer.DEFAULT_PORT
        val lanMode = intent?.getBooleanExtra(EXTRA_LAN, false) ?: false
        val token = intent?.getStringExtra(EXTRA_TOKEN).orEmpty()

        ensureChannel()
        val bindHost = if (lanMode) "0.0.0.0" else "127.0.0.1"
        val notification = buildNotification("Listening on http://$bindHost:$port/mcp")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val ok = BoxMcpHttpServer.start(port = port, lanMode = lanMode, authToken = token)
        if (!ok) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        BoxMcpHttpServer.stop()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "AntiGem Box MCP Bridge", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("AntiGem Box MCP Server")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()

    companion object {
        private const val CHANNEL_ID = "antigem_box_mcp"
        private const val NOTIF_ID = 8790
        private const val ACTION_START = "ai.antigem.box.mcp.START"
        private const val ACTION_STOP = "ai.antigem.box.mcp.STOP"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_LAN = "lan"
        private const val EXTRA_TOKEN = "token"

        fun start(context: Context, port: Int, lanMode: Boolean, token: String) {
            val intent = Intent(context, BoxMcpService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_LAN, lanMode)
                putExtra(EXTRA_TOKEN, token)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BoxMcpService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }
                .onFailure { BoxMcpHttpServer.stop() }
        }
    }
}
