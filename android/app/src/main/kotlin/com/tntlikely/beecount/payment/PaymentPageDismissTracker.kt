package com.tntlikely.beecount.payment

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 记录「用户已关闭/忽略当前页面弹窗」的状态。
 *
 * 同一个页面内（没有新的窗口切换事件）重复识别到同一笔付款时不再弹窗；
 * 只有页面切换（新的 TYPE_WINDOW_STATE_CHANGED）或识别到另一笔付款时才允许再次弹窗。
 */
class PaymentPageDismissTracker {
    private data class DismissedPage(
        val generation: Long,
        val key: String,
        val eventClass: String?,
        val dismissedAtMs: Long,
    )

    private val generations = HashMap<String, Long>()
    private val dismissed = HashMap<String, DismissedPage>()
    private val lastEventClasses = HashMap<String, String>()

    /**
     * 关闭系统悬浮面板时，微信窗口可能立刻产生一次同 Activity 的 WINDOW_STATE_CHANGED。
     * 这不是用户切换页面；短时间内的同类名事件不能清除“已关闭”状态。
     */
    private val OVERLAY_DISMISS_EVENT_GRACE_MS = 10_000L

    /** 页面切换/重新显示：递增页面代号并清掉上一页的关闭状态。 */
    fun onPageChanged(
        packageName: String,
        eventClassName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val normalizedClass = eventClassName?.takeIf { it.isNotBlank() }
        val current = dismissed[packageName]
        if (current != null &&
            normalizedClass != null &&
            normalizedClass == current.eventClass &&
            nowMs - current.dismissedAtMs <= OVERLAY_DISMISS_EVENT_GRACE_MS
        ) {
            // 面板关闭引发的同窗口焦点事件：保持当前页面代号和关闭记录。
            lastEventClasses[packageName] = normalizedClass
            return
        }
        generations[packageName] = (generations[packageName] ?: 0L) + 1L
        dismissed.remove(packageName)
        if (normalizedClass != null) lastEventClasses[packageName] = normalizedClass
    }

    /** 用户关闭或忽略当前弹窗：记住当前页面代号、事件类名和这笔付款的特征。 */
    fun markDismissed(
        packageName: String,
        key: String,
        eventClassName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        dismissed[packageName] = DismissedPage(
            generation = generations[packageName] ?: 0L,
            key = key,
            eventClass = eventClassName?.takeIf { it.isNotBlank() }
                ?: lastEventClasses[packageName],
            dismissedAtMs = nowMs,
        )
    }

    /** 当前页面未切换，且仍是刚被关闭/忽略的那笔付款。 */
    fun isDismissedOnCurrentPage(packageName: String, key: String): Boolean {
        val item = dismissed[packageName] ?: return false
        return item.generation == (generations[packageName] ?: 0L) && item.key == key
    }

    fun clear(packageName: String) {
        dismissed.remove(packageName)
    }

    /** 当前页面是否仍处于关闭面板后的抑制窗口（用于日志/调试）。 */
    fun isDismissedOnCurrentPage(packageName: String): Boolean {
        val item = dismissed[packageName] ?: return false
        return item.generation == (generations[packageName] ?: 0L)
    }

    companion object {
        /**
         * 同一笔付款的稳定特征：优先交易单号；没有单号时用金额 + 商户 + 日期。
         * 金额取优惠/原价前的口径（有更大的原价时用原价），这样页面从「¥1.9」刷新为
         * 「实付 ¥1.4 优惠 ¥0.5」后仍视为同一笔，用户叉掉后不会再次弹出。
         */
        fun keyFor(candidate: PaymentCandidate): String {
            val canonicalAmount = candidate.originalAmount
                ?.takeIf { it > candidate.amount + 0.005 }
                ?: candidate.amount
            val amount = String.format(Locale.US, "%.2f", canonicalAmount)
            val tradeNo = candidate.tradeNo?.trim().orEmpty()
            if (tradeNo.isNotEmpty()) {
                return "${candidate.packageName}|$amount|$tradeNo"
            }
            val merchant = candidate.merchant?.trim().orEmpty()
            val date = candidate.occurredAtMs
                ?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it)) }
                .orEmpty()
            return "${candidate.packageName}|$amount|$merchant|$date"
        }
    }
}
