package com.dostup.app.xray

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import com.dostup.app.R
import com.dostup.app.ui.MainActivity
import go.Seq
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.concurrent.Executors

/**
 * The Xray tab's VPN. Runs in its own process (":xray") so its Go runtime never shares a process
 * with the WARP tunnel's. The two sides talk only by package-private broadcasts.
 */
class XrayVpnService : VpnService() {
    private val worker = Executors.newSingleThreadExecutor()
    private var core: CoreController? = null
    private var tun: ParcelFileDescriptor? = null
    private var status = OFF
    private var detail = ""

    private val commands = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_STOP) shutdown() else worker.execute { publish(status, detail) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Seq.setContext(applicationContext)
        Libv2ray.initCoreEnv(filesDir.absolutePath, "")
        val filter = IntentFilter(ACTION_STOP).apply { addAction(ACTION_QUERY) }
        ContextCompat.registerReceiver(this, commands, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val config = intent?.takeIf { it.action == ACTION_START }?.getStringExtra(EXTRA_CONFIG)
        if (config == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification())
        worker.execute { start(config) }
        return START_NOT_STICKY
    }

    private fun start(config: String) {
        close()
        publish(CONNECTING)
        try {
            val builder = Builder().setSession("Xray").setMtu(1500)
                .addAddress("10.20.30.1", 30).addRoute("0.0.0.0", 0)
                .addAddress("fd00:20:30::1", 126).addRoute("::", 0)
                .addDnsServer("1.1.1.1").addDnsServer("8.8.8.8")
                // The core's own sockets must stay outside the tunnel.
                .addDisallowedApplication(packageName)
            val fd = builder.establish() ?: error("VPN permission is missing")
            tun = fd
            val controller = Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup() = 0L
                override fun shutdown() = 0L
                override fun onEmitStatus(code: Long, message: String?) = 0L
            })
            core = controller
            controller.startLoop(config, fd.fd)
            // A started core says nothing about the server, so ask it for a real page.
            val delay = runCatching { controller.measureDelay("https://www.gstatic.com/generate_204") }
            delay.onSuccess { publish(CONNECTED, "$it ms") }.onFailure { publish(NO_REPLY, it.message.orEmpty()) }
        } catch (e: Exception) {
            Log.w(TAG, "start failed", e)
            close()
            publish(FAILED, e.message.orEmpty())
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun close() {
        runCatching { core?.stopLoop() }.onFailure { Log.w(TAG, "stop failed", it) }
        runCatching { tun?.close() }
        core = null
        tun = null
    }

    private fun shutdown() = worker.execute {
        close()
        publish(OFF)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        shutdown()
    }

    override fun onDestroy() {
        unregisterReceiver(commands)
        worker.execute { close() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun publish(newStatus: String, newDetail: String = "") {
        status = newStatus
        detail = newDetail
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, status).putExtra(EXTRA_DETAIL, detail))
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Xray", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("Xray").setContentIntent(open).setOngoing(true).build()
    }

    companion object {
        private const val TAG = "Dostup/Xray"
        private const val CHANNEL = "xray"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "com.dostup.app.xray.START"
        private const val ACTION_STOP = "com.dostup.app.xray.STOP"
        private const val ACTION_QUERY = "com.dostup.app.xray.QUERY"
        const val ACTION_STATUS = "com.dostup.app.xray.STATUS"
        const val EXTRA_STATUS = "status"
        const val EXTRA_DETAIL = "detail"
        private const val EXTRA_CONFIG = "config"
        const val OFF = "off"
        const val CONNECTING = "connecting"
        const val CONNECTED = "connected"
        const val NO_REPLY = "noReply"
        const val FAILED = "failed"

        fun start(context: Context, config: String) {
            ContextCompat.startForegroundService(context,
                Intent(context, XrayVpnService::class.java).setAction(ACTION_START).putExtra(EXTRA_CONFIG, config))
        }

        // Broadcasts, so nothing is started just to be told to stop.
        fun stop(context: Context) = context.sendBroadcast(Intent(ACTION_STOP).setPackage(context.packageName))
        fun query(context: Context) = context.sendBroadcast(Intent(ACTION_QUERY).setPackage(context.packageName))
    }
}
