package com.tntlikely.beecount.payment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentOcrGuardTest {
    @Test
    fun realWechatPaymentSuccessPage_passes() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("支付成功", "梁哥（**安）", "¥38.00", "完成")
        )
        assertTrue(result.allowed)
    }

    @Test
    fun realWechatBillDetail_passes() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf(
                "董生", "-6.00", "当前状态 支付成功",
                "收单机构 财付通支付科技有限公司",
                "支付时间 2026年12月29日 09:18:32",
                "交易单号 4500000400202612295791367335",
            )
        )
        assertTrue(result.allowed)
    }

    @Test
    fun chatImageViewerWithPaymentScreenshot_isRejected() {
        val result = PaymentOcrGuard.checkWechatOcr(
            listOf("查看原图", "支付成功", "梁哥", "¥38.00", "完成")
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
            listOf("支付成功", "¥38.00", "梁哥")
        )
        assertFalse(result.allowed)
    }
}