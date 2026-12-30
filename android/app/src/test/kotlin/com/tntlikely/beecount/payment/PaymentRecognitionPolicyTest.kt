package com.tntlikely.beecount.payment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentRecognitionPolicyTest {
    @Test
    fun wechatUsesOcrFirst() {
        assertTrue(PaymentRecognitionPolicy.ocrFirst(PaymentRecognitionPolicy.WECHAT_PACKAGE))
    }

    @Test
    fun alipayUsesNodesFirst() {
        assertFalse(PaymentRecognitionPolicy.ocrFirst(PaymentRecognitionPolicy.ALIPAY_PACKAGE))
    }

    @Test
    fun alipayAllowsOcrFallbackOnlyWhenNodesFail() {
        assertTrue(
            PaymentRecognitionPolicy.ocrFallbackOnNodeMiss(
                PaymentRecognitionPolicy.ALIPAY_PACKAGE,
            )
        )
        assertFalse(
            PaymentRecognitionPolicy.ocrFallbackOnNodeMiss(
                PaymentRecognitionPolicy.WECHAT_PACKAGE,
            )
        )
    }
}