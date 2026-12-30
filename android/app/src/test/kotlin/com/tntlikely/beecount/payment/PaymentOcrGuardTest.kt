package com.tntlikely.beecount.payment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentOcrGuardTest {
    @Test
    fun realWechatPaymentSuccessPage_passes() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("支付成功", "示例好友（**安）", "¥38.00", "完成")
        )
        assertTrue(result.allowed)
    }

    @Test
    fun realWechatBillDetail_passes() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf(
                "示例商户", "-6.00", "当前状态 支付成功",
                "收单机构 财付通支付科技有限公司",
                "支付时间 2026年01月01日 12:00:00",
                "交易单号 4500000000202612290000000001",
            )
        )
        assertTrue(result.allowed)
    }

    @Test
    fun wechatWebViewBillDetail_passesStrictGuard() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf(
                "示例商户", "-6.00", "当前状态 支付成功",
                "收单机构 财付通支付科技有限公司",
                "支付时间 2026年01月02日 12:00:00",
                "支付方式 广州农商银行储蓄卡(0000)",
                "交易单号 4500000000202612300000000002",
                "经营单号 10370000002026123000000000000002",
                "小票", "账单服务", "对订单有疑惑", "申请电子凭证",
            ),
            strictBillFields = true,
        )
        assertTrue(result.allowed)
    }

    @Test
    fun wechatWebViewPaymentScreenshotWithoutBillFields_isRejected() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("支付成功", "高表", "¥6.00", "完成"),
            strictBillFields = true,
        )
        assertFalse(result.allowed)
        assertTrue(result.reason.contains("WebView"))
    }

    @Test
    fun chatImageViewerWithPaymentScreenshot_isRejected() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("查看原图", "支付成功", "示例好友", "¥38.00", "完成")
        )
        assertFalse(result.allowed)
    }

    @Test
    fun videoWithTimelineAndPaymentFrame_isRejected() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("支付成功", "¥38.00", "完成", "00:12 / 00:30", "暂停")
        )
        assertFalse(result.allowed)
    }

    @Test
    fun chatInputPageWithPaymentScreenshot_isRejected() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("支付成功", "¥38.00", "完成", "按住说话")
        )
        assertFalse(result.allowed)
    }

    @Test
    fun wechatChatPageWithPaymentScreenshot_isRejected() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf(
                "09:17", "155", "遇见", "23:09:43.680 [去重] 跳过弹窗:",
                "90 秒内已弹过同一笔付款", "昨天 23:35", "android-apk.zip", "36.5 MB",
                "09:16", "支付成功", "高表", "¥6.00", "原价 ¥7.00", "优惠 ¥1.00", "实付 ¥6.00",
                "第一笔，有优惠", "完成", "可按住 转文字"
            )
        )
        assertFalse(result.allowed)
        assertTrue(result.reason.contains("聊天输入区"))
    }

    @Test
    fun paymentScreenshotWithoutPageChrome_isRejected() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("支付成功", "¥38.00", "示例好友")
        )
        assertFalse(result.allowed)
    }
}