package com.tntlikely.beecount.payment

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

/**
 * 支付通知监听（无障碍识屏的补充通道，不读取 SMS）。
 *
 * 监听已授权且用户勾选的支付 App 通知；只在通知正文明确是「已完成消费支出」时
 * 交给 [PaymentWatchService] 复用心跳去重与原地快记面板。通知到达时如果当前就在
 * 对应 App 页面，会优先触发一次无障碍截图 OCR，拿到更完整的商户/优惠信息。
 */
class PaymentNotificationListenerService : NotificationListenerService() {

    private val recentCallbacks = HashMap<String, String>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        PaymentWatchDebug.log(this, "通知", "通知读取服务已连接（仅支付类 App，不读取短信）")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            val safe = sbn ?: return
            val pkg = safe.packageName ?: return
            if (PaymentWatchApps.find(pkg) == null) return
            if (!PaymentWatchStore.isAppWatched(this, pkg)) return
            val notification = safe.notification ?: return
            val flags = notification.flags
            if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            if (flags and Notification.FLAG_ONGOING_EVENT != 0) return
            val payload = extractText(notification)
            val title = payload.first
            val text = payload.second
            if (title.isBlank() && text.isBlank()) return
            val key = safe.key ?: "$pkg:${safe.id}"
            val signature = "$title|$text"
            if (recentCallbacks[key] == signature) return
            recentCallbacks[key] = signature
            if (recentCallbacks.size > 64) {
                val iterator = recentCallbacks.keys.iterator()
                while (iterator.hasNext() && recentCallbacks.size > 48) {
                    iterator.next()
                    iterator.remove()
                }
            }
            PaymentWatchService.handleNotification(this, pkg, title, text)
        } catch (e: Exception) {
            PaymentWatchDebug.log(this, "异常", "处理支付通知失败: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        val key = sbn?.key
        if (key != null) recentCallbacks.remove(key)
    }

    private fun extractText(notification: Notification): Pair<String, String> {
        val extras = notification.extras ?: return "" to ""
        val title = firstNonBlank(
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString(),
        )
        val body = ArrayList<String>()
        fun add(raw: String?) {
            val v = raw?.trim().orEmpty()
            if (v.isEmpty()) return
            if (title.isNotEmpty() && v == title) return
            if (!body.contains(v)) body.add(v)
        }
        add(extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString())
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { add(it?.toString()) }
        add(extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        add(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString())
        add(extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString())
        return title to body.joinToString(" ")
    }

    private fun firstNonBlank(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    companion object {
        /** 当前 App 是否已取得系统「通知使用权」。 */
        fun isEnabled(context: Context): Boolean = try {
            NotificationManagerCompat.getEnabledListenerPackages(context)
                .contains(context.packageName)
        } catch (_: Exception) {
            false
        }
    }
}