package com.tntlikely.beecount.payment

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 收银台 / 付款中页面读到的「待支付」上下文。
 *
 * 支付宝、微信等支付结果页有时只写「支付成功」不印金额，或把商户名放在动画节点里；
 * 收银台页反而金额、商户最完整。这里只保存在内存中，按包名隔离，2 分钟过期，
 * 不落库、不上传。
 */
data class PaymentPending(
    val packageName: String,
    val amount: Double,
    val merchant: String? = null,
    val paymentMethod: String? = null,
    val at: Long = System.currentTimeMillis(),
)

/** 收银台待支付上下文的短时缓存：参考同类项目的 PendingPaymentCache / PendingPaymentPolicy。 */
object PaymentPendingCache {
    /** 收银台到支付结果页通常只隔几秒，留 2 分钟覆盖慢网/输密码。 */
    const val TTL_MS = 120_000L
    private const val MAX_ENTRIES = 8

    private val store = ConcurrentHashMap<String, PaymentPending>()

    fun remember(pending: PaymentPending) {
        if (pending.packageName.isBlank() || pending.amount <= 0.0) return
        if (pending.merchant.isNullOrBlank() && pending.paymentMethod.isNullOrBlank()) {
            // 只有金额时也保留，但金额必须有效
        }
        if (store.size > MAX_ENTRIES) {
            store.entries.removeAll { System.currentTimeMillis() - it.value.at > TTL_MS }
        }
        store[pending.packageName] = pending
    }

    fun get(packageName: String, nowMs: Long = System.currentTimeMillis()): PaymentPending? {
        val item = store[packageName] ?: return null
        val age = nowMs - item.at
        if (age < 0 || age > TTL_MS) {
            store.remove(packageName, item)
            return null
        }
        return item
    }

    /**
     * 结果是成功页时取缓存：
     * - 成功页自己读到的金额与缓存不一致时，整条丢弃（缓存可能来自上一笔或促销价）；
     * - 成功页没有金额时用缓存的金额；
     * - 成功页没有商户时补缓存商户。
     */
    fun takeForResult(
        packageName: String,
        observedAmount: Double?,
        nowMs: Long = System.currentTimeMillis(),
    ): PaymentPending? {
        val item = get(packageName, nowMs) ?: return null
        if (observedAmount != null && observedAmount > 0.0 &&
            item.amount > 0.0 && abs(item.amount - observedAmount) > 0.005
        ) {
            store.remove(packageName, item)
            return null
        }
        return item
    }

    fun clear(packageName: String) {
        store.remove(packageName)
    }

    fun clearAll() {
        store.clear()
    }
}