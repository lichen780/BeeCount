package com.tntlikely.beecount.payment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PaymentPageAnalyzerTest {
    private val rules = PaymentRules(
        version = 11,
        successMarkers = listOf("支付成功", "付款成功", "交易成功"),
        rejectMarkers = listOf("支付失败", "付款失败", "退款成功", "待支付"),
        compositeRules = emptyList(),
        strongAmountLabels = setOf("实付", "付款金额", "交易金额", "支付金额", "实际支付"),
        otherAmountLabels = setOf("订单金额", "商品金额", "商品总价", "应付金额"),
        ocrStatusPrefixes = listOf("当前状态", "交易状态", "支付状态", "付款状态", "订单状态", "当前进度", "状态"),
        noiseAmountWords = listOf("优惠", "原价", "立减", "红包", "积分", "余额", "已优惠"),
        originalLabels = listOf("原价", "订单金额", "商品金额", "商品总价"),
        discountLabels = listOf("已优惠", "优惠", "立减", "立减券", "红包", "抵扣", "减免"),
        merchantLabels = listOf("商户", "收款方", "商品", "商户全称"),
        merchantBlacklist = setOf("支付成功", "交易成功", "完成", "回首页", "查看账单"),
        merchantBadSubstrings = listOf("银行", "成功", "付款方式", "优惠", "原价", "立减", "时间", "订单号", "完成", "返回", "能量"),
        tradeNoLabels = listOf("交易单号", "订单号", "交易号"),
        categoryRules = emptyList(),
        timeCategoryRules = emptyList(),
    ).withTestExtras()

    @Test
    fun alipaySuccess_parsesPaidOriginalDiscountAndFiltersBank() {
        val lines = listOf(
            "支", "支付成功", "¥2.27", "获得森林能量", "20g",
            "零食有鸣（广东广州增城区金泽豪庭小区店） ¥2.90",
            "到店支付立减券 -¥0.63",
            "付款方式 广州农村商业银行...",
            "恭喜你获得600葵花籽", "完成"
        )
        val c = PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules)
        assertNotNull(c)
        assertEquals(2.27, c!!.amount, 0.001)
        assertEquals(2.90, c.originalAmount!!, 0.001)
        assertEquals(0.63, c.discountAmount!!, 0.001)
        assertEquals("零食有鸣（广东广州增城区金泽豪庭小区店）", c.merchant)
    }

    @Test
    fun alipaySuccess_refreshedDiscountAmount_winsOverOriginalAmount() {
        // 支付宝成功页会先显示 ¥1.9，0.5~1 秒后刷新为 ¥1.4、优惠0.5；
        // 即使旧金额更靠近“支付成功”，也要选优惠后的实付金额。
        val lines = listOf("支付成功", "¥1.9", "¥1.4", "优惠 0.5", "完成")
        val c = PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules)
        assertNotNull(c)
        assertEquals(1.4, c!!.amount, 0.001)
        assertEquals(1.9, c.originalAmount!!, 0.001)
        assertEquals(0.5, c.discountAmount!!, 0.001)
    }

    @Test
    fun alipaySuccess_inlineDiscountLine_winsOverPreviousAmount() {
        val lines = listOf("支付成功", "¥1.9", "¥1.4 优惠0.5", "完成")
        val c = PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules)
        assertNotNull(c)
        assertEquals(1.4, c!!.amount, 0.001)
        assertEquals(1.9, c.originalAmount!!, 0.001)
        assertEquals(0.5, c.discountAmount!!, 0.001)
    }

    @Test
    fun alipaySuccess_labeledPaidAndDiscountOnSameLine_winsOverOriginal() {
        // 刷新后同一行变成「实付 ¥1.4 优惠 ¥0.5」，不能因为含「优惠」整行丢弃而仍取旧金额 ¥1.9。
        val lines = listOf("支付成功", "¥1.9", "实付 ¥1.4 优惠 ¥0.5", "完成")
        val c = PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules)
        assertNotNull(c)
        assertEquals(1.4, c!!.amount, 0.001)
        assertEquals(1.9, c.originalAmount!!, 0.001)
        assertEquals(0.5, c.discountAmount!!, 0.001)
    }

    @Test
    fun alipaySuccess_originalAndPaidAndDiscountOnSameLine() {
        val lines = listOf("支付成功", "订单金额1.9 实付1.4 优惠0.5", "完成")
        val c = PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules)
        assertNotNull(c)
        assertEquals(1.4, c!!.amount, 0.001)
        assertEquals(1.9, c.originalAmount!!, 0.001)
        assertEquals(0.5, c.discountAmount!!, 0.001)
    }

    @Test
    fun alipayBillDetail_negativePaidWinsOverOrderAmount() {
        val today = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val lines = listOf(
            "账单详情", "零食有鸣（广东广州增城区金泽豪庭小区店）", "-3.44", "交易成功",
            "订单金额", "5.00", "到店支付立减券", "-1.56", "支付时间", today
        )
        val c = PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules)
        assertNotNull(c)
        assertEquals(3.44, c!!.amount, 0.001)
        assertEquals(5.00, c.originalAmount!!, 0.001)
        assertEquals(1.56, c.discountAmount!!, 0.001)
    }


    @Test
    fun wechatBillDetail_balanceValueIsNotPaymentAmountAndTitleIsNotTransfer() {
        val lines = listOf(
            "南京世纪壹零殷兆龙", "12:05", "任网游网吧充值中心", "-0.80",
            "当前状态", "支付成功", "支付时间", "2026年01月03日 12:00:00",
            "商品", "常平骏锦网吧，电子身份认证服务套餐，花费0.8元",
            "商户全称", "深圳市任网游科技发展有限公司",
            "收单机构", "财付通支付科技有限公司", "支付方式", "零钱",
            "交易单号", "4500000000202612250000000003",
            "商户单号", "A202600000000000000001",
            "零钱余额", "0.42", "账单服务", "对订单有疑惑", "申请电子凭证"
        )
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(0.80, c!!.amount, 0.001)
        assertEquals("4500000000202612250000000003", c.tradeNo)
        assertNull(c.discountAmount)
    }

    @Test
    fun wechatBillDetail_lingqianMingxiTitleIsNotInternalTransfer() {
        val lines = listOf(
            "X", "零钱明细", "任网游网吧充值中心", "-0.80",
            "当前状态", "支付成功", "支付时间", "2026年01月03日 12:00:00",
            "交易单号", "4500000000202612250000000003"
        )
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(0.80, c!!.amount, 0.001)
    }

    @Test
    fun wechatMerchantAboveAmount_isFoundAndNoDiscount() {
        val lines = listOf("支付成功", "示例商户", "¥6.00", "摇一摇，有优惠", "完成")
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(6.00, c!!.amount, 0.001)
        assertEquals("示例商户", c.merchant)
        assertNull(c.discountAmount)
    }

    @Test
    fun pendingCashier_fillsResultPageWithoutAmount() {
        PaymentPendingCache.clearAll()
        val cashier = listOf("确认付款", "零食有鸣", "¥6.88", "付款方式", "零钱", "立即付款")
        val pending = PaymentPageAnalyzer.sniffPending("com.eg.android.AlipayGphone", cashier, rules)
        assertNotNull(pending)
        assertEquals(6.88, pending!!.amount, 0.001)
        assertEquals("零食有鸣", pending.merchant)
        PaymentPendingCache.remember(pending)

        val cached = PaymentPendingCache.get("com.eg.android.AlipayGphone")
        assertNotNull(cached)
        val success = PaymentPageAnalyzer.analyze(
            "com.eg.android.AlipayGphone", listOf("支付成功", "完成"), rules, cached
        )
        assertNotNull(success)
        assertEquals(6.88, success!!.amount, 0.001)
        assertEquals("零食有鸣", success.merchant)
    }

    @Test
    fun pendingCache_conflictingAmountIsDiscarded() {
        val pending = PaymentPending("com.tencent.mm", 9.90, "A店", at = 1000L)
        assertNull(PaymentPendingCache.takeForResult("com.tencent.mm", 6.00, 2000L))
    }

    @Test
    fun historicalBillDetail_keepsPageTimeForDatabaseDuplicateCheck() {
        val lines = listOf(
            "账单详情", "零食有鸣", "-3.44", "交易成功", "订单金额", "5.00",
            "到店支付立减券", "-1.56", "支付时间", "2025-01-01 12:00:00"
        )
        val c = PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules)
        assertNotNull(c)
        assertEquals(3.44, c!!.amount, 0.001)
        assertNotNull(c.occurredAtMs)
        assertTrue(PaymentPageAnalyzer.isBeforeToday(c.occurredAtMs!!))
    }

    @Test
    fun internalTransfer_isSkippedForWechatAndAlipay() {
        val lines = listOf("零钱提现", "提现成功", "¥100.00", "到账银行卡", "招商银行(1234)")
        assertNull(PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules))
        assertNull(PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules))
    }

    @Test
    fun statusBarNoise_isNeverParsedAsAmount() {
        PaymentPendingCache.clearAll()
        val noiseOnly = listOf("0.49 KB/s", "20:58", "74", "支付成功", "京东", "完成")
        assertNull(PaymentPageAnalyzer.analyze("com.tencent.mm", noiseOnly, rules))

        val withRealAmount = listOf(
            "0.49 KB/s", "20:58", "74", "支付成功", "京东", "¥17.20", "完成"
        )
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", withRealAmount, rules)
        assertNotNull(c)
        assertEquals(17.20, c!!.amount, 0.001)
        assertNull(c.originalAmount)
        assertNull(c.discountAmount)
    }

    @Test
    fun alipayPaymentMessageList_withMultipleCards_isSkipped() {
        val lines = listOf(
            "服务消息", "支付消息", "12月统计支出", "2026年度总结",
            "零食有鸣（广东广州增城区金泽豪庭小区店）", "18:23", "付款成功", "¥1.47", "查看详情",
            "付款方式 广州农村商业银行储蓄卡(0000)", "抵扣金额 到店支付立减券 0.43",
            "深圳巨能装科技有限公司", "18:20", "付款成功", "¥59.02", "查看详情",
            "付款方式 广州农村商业银行储蓄卡(0000)",
            "零食有鸣（广东广州增城区金泽豪庭小区店）", "14:58", "付款成功", "¥2.27", "查看详情",
            "付款方式 广州农村商业银行储蓄卡(0000)", "抵扣金额 到店支付立减券 0.63"
        )
        assertNull(PaymentPageAnalyzer.analyze("com.eg.android.AlipayGphone", lines, rules))
        assertTrue(
            PaymentPageAnalyzer.diagnose("com.eg.android.AlipayGphone", lines, rules).contains("列表")
        )
    }

    @Test
    fun pendingCache_expiresAfterTtl() {
        val pending = PaymentPending("com.tencent.mm", 5.0, "店", at = 10_000L)
        PaymentPendingCache.remember(pending)
        assertNotNull(PaymentPendingCache.get("com.tencent.mm", 10_000L + PaymentPendingCache.TTL_MS))
        assertNull(PaymentPendingCache.get("com.tencent.mm", 10_000L + PaymentPendingCache.TTL_MS + 1))
    }
    @Test
    fun wechatBillDetail_tradeDetailTab_isNotMerchant() {
        val lines = listOf(
            "示例商户", "主页", "交易详情", "-6.00", "示例商户", "当前状态", "支付成功",
            "支付时间", "2026年01月01日 12:00:00", "交易单号", "4500000000202612290000000001"
        )
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(6.00, c!!.amount, 0.001)
        assertEquals("示例商户", c.merchant)
    }

    @Test
    fun wechatBillDetail_mergedCollectingInstitutionLine_isNotMerchant() {
        val lines = listOf(
            "23:38", "示例商户", "留言", "主页", "交易详情", "-6.00", "示例商户",
            "当前状态 支付成功",
            "收单机构 财付通支付科技有限公司",
            "支付时间 2026年01月01日 12:00:00",
            "交易单号 4500000000202612290000000001"
        )
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(6.00, c!!.amount, 0.001)
        assertEquals("示例商户", c.merchant)
        assertEquals("4500000000202612290000000001", c.tradeNo)
    }

    @Test
    fun wechatBillDetail_genericProductLabel_isNotUsedAsMerchant() {
        // 账单详情「商品 商品」是占位值，不能把标签「商品」当商户，应取后面的商户全称值。
        val lines = listOf(
            "-12.00", "当前状态", "支付成功", "支付时间", "2026年12月31日 00:05:09",
            "商品", "商品", "商户全称", "示例商贸有限公司",
            "收单机构", "财付通支付科技有限公司", "支付方式", "零钱",
            "交易单号", "4500000000202612310000000001"
        )
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(12.00, c!!.amount, 0.001)
        assertEquals("示例商贸有限公司", c.merchant)
    }

    @Test
    fun wechatBillDetail_fieldLabelOnly_isNeverTreatedAsMerchant() {
        // 商户值被截断/遮挡、OCR 只剩标签「商户全称」时，不能把标签当成商户名写进备注。
        val lines = listOf(
            "-12.00", "当前状态", "支付成功", "支付时间", "2026年12月31日 00:05:09",
            "商品", "商品", "商户全称", "收单机构", "财付通支付科技有限公司"
        )
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(12.00, c!!.amount, 0.001)
        assertTrue(c.merchant != "商户全称")
        assertTrue(c.merchant != "商品")
    }

    @Test
    fun wechatTransferPendingConfirm_extractsRecipientNickname() {
        // 微信转账付款成功页：支付成功 / 待[昵称]确认收款 / ¥1.00 / 完成。
        val lines = listOf("支付成功", "待示例好友确认收款", "¥1.00", "完成")
        val c = PaymentPageAnalyzer.analyze("com.tencent.mm", lines, rules)
        assertNotNull(c)
        assertEquals(1.00, c!!.amount, 0.001)
        assertEquals("示例好友", c.merchant)
    }
}
