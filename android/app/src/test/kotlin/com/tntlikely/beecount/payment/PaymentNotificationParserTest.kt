package com.tntlikely.beecount.payment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentNotificationParserTest {
    private val rules = PaymentPageAnalyzerTestRules.build()

    @Test
    fun wechatPaidNotification_isParsed() {
        val c = PaymentNotificationParser.parse(
            "com.tencent.mm",
            "微信支付",
            "已支付¥16.00 向瑞幸咖啡付款",
            rules,
        )
        assertNotNull(c)
        assertEquals(16.00, c!!.amount, 0.001)
        assertEquals("瑞幸咖啡", c.merchant)
        assertEquals("微信支付", c.matchedMarker.removePrefix("通知："))
    }

    @Test
    fun alipayExpenseNotification_isParsed() {
        val c = PaymentNotificationParser.parse(
            "com.eg.android.AlipayGphone",
            "交易提醒",
            "你有一笔5.29元的支出，点击查看详情",
            rules,
        )
        assertNotNull(c)
        assertEquals(5.29, c!!.amount, 0.001)
    }

    @Test
    fun alipayExpenseNotificationWithMarketingSuffix_isParsed() {
        // 真机日志：淘宝闪购走支付宝收银台，通知正文末尾带「点击领5元流量红包」营销文案。
        val c = PaymentNotificationParser.parse(
            "com.eg.android.AlipayGphone",
            "交易提醒",
            "你有一笔12.90元的支出，点击领5元流量红包。",
            rules,
        )
        assertNotNull(c)
        assertEquals(12.90, c!!.amount, 0.001)
    }

    @Test
    fun balanceAndDiscountAreNotTreatedAsPaidAmount() {
        val c = PaymentNotificationParser.parse(
            "com.eg.android.AlipayGphone",
            "交易提醒",
            "已支付¥3.44，原价¥5.00，已优惠¥1.56，余额¥100.00",
            rules,
        )
        assertNotNull(c)
        assertEquals(3.44, c!!.amount, 0.001)
        assertEquals(5.00, c.originalAmount!!, 0.001)
        assertEquals(1.56, c.discountAmount!!, 0.001)
    }

    @Test
    fun refundPendingFailedMarketing_areRejected() {
        assertNull(PaymentNotificationParser.parse("com.eg.android.AlipayGphone", "退款提醒", "退款¥5.00已到账", rules))
        assertNull(PaymentNotificationParser.parse("com.tencent.mm", "微信支付", "待支付¥5.00", rules))
        assertNull(PaymentNotificationParser.parse("com.tencent.mm", "微信支付", "支付失败¥5.00", rules))
        assertNull(PaymentNotificationParser.parse("com.eg.android.AlipayGphone", "支付成功", "最高可得6.6元红包，立即抢", rules))
    }
}

object PaymentPageAnalyzerTestRules {
    fun build(): PaymentRules = PaymentRules(
        version = 11,
        successMarkers = listOf("支付成功", "付款成功", "交易成功"),
        rejectMarkers = listOf("支付失败", "退款成功"),
        compositeRules = emptyList(),
        strongAmountLabels = setOf("实付", "支付金额", "付款金额"),
        otherAmountLabels = setOf("订单金额", "商品金额"),
        ocrStatusPrefixes = emptyList(),
        noiseAmountWords = listOf("优惠", "原价", "立减", "余额"),
        originalLabels = listOf("原价", "订单金额"),
        discountLabels = listOf("已优惠", "优惠", "立减", "红包"),
        merchantLabels = listOf("商户", "收款方"),
        merchantBlacklist = emptySet(),
        merchantBadSubstrings = listOf("成功"),
        tradeNoLabels = listOf("交易单号"),
        categoryRules = emptyList(),
        timeCategoryRules = emptyList(),
    ).withTestExtras()
}
