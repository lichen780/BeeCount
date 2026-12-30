package com.tntlikely.beecount.payment

import org.junit.Assert.assertEquals
import org.junit.Test

class PaymentWatchAppsTest {
    @Test
    fun wechatPaymentUsesPaymentChannelNameForNote() {
        assertEquals(
            "微信支付",
            PaymentWatchApps.paymentDisplayName("com.tencent.mm", "微信"),
        )
    }

    @Test
    fun otherAppsKeepAppLabelForNote() {
        assertEquals(
            "支付宝",
            PaymentWatchApps.paymentDisplayName("com.eg.android.AlipayGphone", "支付宝"),
        )
    }
}
