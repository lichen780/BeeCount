package com.tntlikely.beecount.payment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentPageDismissTrackerTest {
    private val pkg = PaymentRecognitionPolicy.WECHAT_PACKAGE

    private fun candidate(amount: Double, tradeNo: String?, merchant: String): PaymentCandidate =
        PaymentCandidate(
            packageName = pkg,
            appLabel = "微信",
            amount = amount,
            merchant = merchant,
            tradeNo = tradeNo,
            occurredAtMs = null,
            matchedMarker = "支付成功",
            rawText = "支付成功¥$amount$merchant",
        )

    @Test
    fun samePageSamePayment_isDismissed() {
        val tracker = PaymentPageDismissTracker()
        val key = PaymentPageDismissTracker.keyFor(candidate(6.0, "T123", "示例商户"))
        tracker.onPageChanged(pkg)
        tracker.markDismissed(pkg, key)
        assertTrue(tracker.isDismissedOnCurrentPage(pkg, key))
    }

    @Test
    fun pageChange_allowsSamePaymentAgain() {
        val tracker = PaymentPageDismissTracker()
        val key = PaymentPageDismissTracker.keyFor(candidate(6.0, "T123", "示例商户"))
        tracker.onPageChanged(pkg, "com.tencent.mm.plugin.wallet.WalletUI", 1_000L)
        tracker.markDismissed(pkg, key, "com.tencent.mm.plugin.wallet.WalletUI", 2_000L)
        tracker.onPageChanged(pkg, "com.tencent.mm.plugin.bill.BillDetailUI", 3_000L)
        assertFalse(tracker.isDismissedOnCurrentPage(pkg, key))
    }

    @Test
    fun overlayClose_sameWindowFocusEventDoesNotClearDismissal() {
        val tracker = PaymentPageDismissTracker()
        val key = PaymentPageDismissTracker.keyFor(candidate(0.8, "T456", "任网游"))
        tracker.onPageChanged(pkg, "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI", 1_000L)
        tracker.markDismissed(
            pkg,
            key,
            "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            2_000L,
        )
        tracker.onPageChanged(
            pkg,
            "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            3_000L,
        )
        assertTrue(tracker.isDismissedOnCurrentPage(pkg, key))
    }

    @Test
    fun sameWindowEventAfterGraceAllowsReShow() {
        val tracker = PaymentPageDismissTracker()
        val key = PaymentPageDismissTracker.keyFor(candidate(0.8, "T456", "任网游"))
        tracker.onPageChanged(pkg, "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI", 1_000L)
        tracker.markDismissed(
            pkg,
            key,
            "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            2_000L,
        )
        tracker.onPageChanged(
            pkg,
            "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            20_000L,
        )
        assertFalse(tracker.isDismissedOnCurrentPage(pkg, key))
    }

    @Test
    fun differentPaymentOnSamePage_isNotBlocked() {
        val tracker = PaymentPageDismissTracker()
        val first = PaymentPageDismissTracker.keyFor(candidate(6.0, "T123", "示例商户"))
        val second = PaymentPageDismissTracker.keyFor(candidate(8.0, "T456", "示例商户"))
        tracker.onPageChanged(pkg)
        tracker.markDismissed(pkg, first)
        assertFalse(tracker.isDismissedOnCurrentPage(pkg, second))
    }

    @Test
    fun noTradeNo_usesAmountMerchantDateKey() {
        val a = PaymentPageDismissTracker.keyFor(candidate(38.0, null, "示例好友"))
        val b = PaymentPageDismissTracker.keyFor(candidate(38.0, null, "示例好友"))
        val c = PaymentPageDismissTracker.keyFor(candidate(39.0, null, "示例好友"))
        assertTrue(a == b)
        assertFalse(a == c)
    }

    @Test
    fun discountRefreshAfterDismiss_isSamePaymentAndDoesNotPopAgain() {
        val tracker = PaymentPageDismissTracker()
        val pkg = "com.eg.android.AlipayGphone"
        val before = PaymentCandidate(
            packageName = pkg,
            appLabel = "支付宝",
            amount = 1.9,
            merchant = "示例商户",
            tradeNo = null,
            matchedMarker = "支付成功",
            rawText = "支付成功 ¥1.9",
        )
        val after = before.copy(
            amount = 1.4,
            originalAmount = 1.9,
            discountAmount = 0.5,
            rawText = "实付 ¥1.4 优惠 ¥0.5",
        )
        val keyBefore = PaymentPageDismissTracker.keyFor(before)
        val keyAfter = PaymentPageDismissTracker.keyFor(after)
        assertEquals(keyBefore, keyAfter)
        tracker.onPageChanged(pkg, "AlipayPayResultActivity", 1_000L)
        tracker.markDismissed(pkg, keyBefore, "AlipayPayResultActivity", 2_000L)
        assertTrue(tracker.isDismissedOnCurrentPage(pkg, keyAfter))
    }
}
