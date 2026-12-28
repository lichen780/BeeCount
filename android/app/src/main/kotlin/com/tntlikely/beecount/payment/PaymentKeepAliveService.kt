package com.tntlikely.beecount.payment

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.tntlikely.beecount.LoggerPlugin
import com.tntlikely.beecount.MainActivity
import com.tntlikely.beecount.R
import java.util.Locale

/**
 * 付款页监听的「通知栏保活」常驻前台服务。
 *
 * 目的（参考 jev-chat-jarvis 的 KeepAliveService）：
 * 国产 ROM（MIUI/HyperOS 等）会在切后台后冻结/清理无障碍服务进程，导致付款成功页
 * 不再弹确认卡片。把本进程以低打扰的常驻通知保持在前台重要性，可降低被冻结概率。
 *
 * - 通知渠道 IMPORTANCE_LOW：出现在通知栏但静音、无振动；
 * - 通知常驻（ongoing），点按打开蜜蜂记账，通知上的「停止保活」可直接关闭；
 * - 不能替代电池优化白名单 / 自启动 / 后台锁定，只是多一层保障。
 */
class PaymentKeepAliveService : Service() {

    companion object {
        private const val TAG = "PaymentWatch"
        private const val CHANNEL_ID = "payment_watch_keepalive"
        private const val NOTIFICATION_ID = 2401
        const val ACTION_START = "com.tntlikely.beecount.PAYMENT_KEEPALIVE_START"
        const val ACTION_STOP = "com.tntlikely.beecount.PAYMENT_KEEPALIVE_STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var instance: PaymentKeepAliveService? = null

        /** 账单或当前账本变化后刷新通知栏上的本日/本月支出。 */
        fun refresh(context: Context) {
            val service = instance ?: return
            Handler(Looper.getMainLooper()).post {
                if (instance === service) service.updateNotification()
            }
        }

        fun start(context: Context) {
            val app = context.applicationContext
            try {
                val intent = Intent(app, PaymentKeepAliveService::class.java).apply {
                    action = ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            } catch (e: Exception) {
                // Android 12+ 后台启动前台服务可能被拒；应用回到前台时会再次同步
                LoggerPlugin.warning(TAG, "启动通知栏保活服务失败: ${e.message}")
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            try {
                val intent = Intent(app, PaymentKeepAliveService::class.java).apply {
                    action = ACTION_STOP
                }
                app.stopService(intent)
            } catch (e: Exception) {
                LoggerPlugin.warning(TAG, "停止通知栏保活服务失败: ${e.message}")
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PaymentWatchStore.setKeepAliveNotificationEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isRunning = true
        } catch (e: Exception) {
            isRunning = false
            LoggerPlugin.warning(TAG, "通知栏保活 startForeground 失败: ${e.message}")
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "付款页监听运行中",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "付款页自动记账的后台保活常驻通知（静音、无振动）"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            LoggerPlugin.warning(TAG, "刷新通知栏保活失败: ${e.message}")
        }
    }

    private fun formatExpense(symbol: String, amount: Double): String =
        String.format(Locale.US, "%s%,.2f", symbol, amount)

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            putExtra(MainActivity.EXTRA_PAYMENT_WATCH_OPEN, true)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val contentIntent = PendingIntent.getActivity(this, 2401, openIntent, flags)

        val stopIntent = Intent(this, PaymentKeepAliveService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(this, 2402, stopIntent, flags)

        val summary = PaymentQuickRecordStore.loadExpenseSummary(this)
        val symbol = CurrencySymbols.symbol(summary?.currency)
        val today = summary?.let { formatExpense(symbol, it.todayExpense) } ?: "--"
        val month = summary?.let { formatExpense(symbol, it.monthExpense) } ?: "--"
        val collapsedText = "本日支出 $today · 本月支出 $month"
        val expandedText = "本日支出  $today\n本月支出  $month"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("蜜蜂记账")
            .setContentText(collapsedText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, "停止保活", stopPending)
            .build()
    }
}