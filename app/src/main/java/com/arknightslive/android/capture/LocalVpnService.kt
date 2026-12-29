package com.arknightslive.android.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.arknightslive.android.model.GamePackages
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class LocalVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    private var forwarder: TunForwarder? = null
    private var readerThread: Thread? = null
    private val running = AtomicBoolean(false)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startForegroundCompat()
                startCapture()
                return START_STICKY
            }
        }
    }

    private fun startForegroundCompat() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "卫戍协议实时监听",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("卫戍实时助手运行中")
            .setContentText("仅本地旁路监听明日方舟官服/B服对局流量")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun startCapture() {
        if (!running.compareAndSet(false, true)) return

        val builder = Builder()
            .setSession("ArknightsLiveLocalCapture")
            .setMtu(1500)
            .addAddress("10.88.0.2", 32)
            .addRoute("0.0.0.0", 0)

        val sysDns = resolveActiveIpv4Dns()
        if (sysDns.isNotEmpty()) {
            sysDns.forEach { builder.addDnsServer(it) }
        } else {
            builder.addDnsServer("223.5.5.5")
            builder.addDnsServer("119.29.29.29")
        }

        var addedCount = 0
        for (pkg in GamePackages.ALL) {
            try {
                builder.addAllowedApplication(pkg)
                addedCount++
            } catch (_: PackageManager.NameNotFoundException) {
                // Client variant not installed; skip gracefully
            }
        }

        if (addedCount == 0) {
            running.set(false)
            statusListeners.forEach { it("未检测到官服或 B 服客户端，VPN 未启用（可用预览模式）") }
            stopSelf()
            return
        }

        val pfd = builder.establish()
        if (pfd == null) {
            running.set(false)
            statusListeners.forEach { it("VPN 授权未完成") }
            stopSelf()
            return
        }

        tunInterface = pfd
        isRunning = true
        statusListeners.forEach { it("实时监听已开启（已接管 $addedCount 个客户端）") }

        val tunIn = FileInputStream(pfd.fileDescriptor)
        val tunOut = FileOutputStream(pfd.fileDescriptor)
        val fwd = TunForwarder(this, tunOut) { frame ->
            frameListeners.forEach { it(frame) }
        }
        forwarder = fwd

        readerThread = Thread({
            val buf = ByteArray(32767)
            try {
                while (running.get()) {
                    val len = tunIn.read(buf)
                    if (len > 0) {
                        fwd.handlePacket(buf, len)
                    } else if (len < 0) {
                        break
                    }
                }
            } catch (_: Throwable) {
                // Closed on shutdown
            }
        }, "ak-vpn-tun-reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun resolveActiveIpv4Dns(): List<String> {
        return runCatching {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val net = cm.activeNetwork ?: return emptyList()
            val lp = cm.getLinkProperties(net) ?: return emptyList()
            lp.dnsServers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.distinct().take(2)
        }.getOrDefault(emptyList())
    }

    private fun stopCapture() {
        running.set(false)
        isRunning = false
        forwarder?.shutdown()
        forwarder = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        readerThread?.interrupt()
        readerThread = null
        statusListeners.forEach { it("已停止监听") }
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    override fun onRevoke() {
        stopCapture()
        stopSelf()
        super.onRevoke()
    }

    companion object {
        const val ACTION_START = "com.arknightslive.android.VPN_START"
        const val ACTION_STOP = "com.arknightslive.android.VPN_STOP"
        private const val CHANNEL_ID = "arknights_live_vpn"
        private const val NOTIF_ID = 1001

        @Volatile var isRunning: Boolean = false
            private set

        val frameListeners = CopyOnWriteArrayList<(CapturedFrame) -> Unit>()
        val statusListeners = CopyOnWriteArrayList<(String) -> Unit>()
    }
}
