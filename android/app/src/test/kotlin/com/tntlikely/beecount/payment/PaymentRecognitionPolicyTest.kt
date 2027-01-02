package com.tntlikely.beecount.payment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentRecognitionPolicyTest {
    private val rules = PaymentTestRules.recognitionRules

    @Test
    fun wechatUsesOcrFirst() {
        assertTrue(PaymentRecognitionPolicy.ocrFirst(PaymentRecognitionPolicy.WECHAT_PACKAGE, rules))
    }

    @Test
    fun alipayUsesNodesFirst() {
        assertFalse(PaymentRecognitionPolicy.ocrFirst(PaymentRecognitionPolicy.ALIPAY_PACKAGE, rules))
    }

    @Test
    fun alipayAllowsOcrFallbackOnlyWhenNodesFail() {
        assertTrue(
            PaymentRecognitionPolicy.ocrFallbackOnNodeMiss(
                PaymentRecognitionPolicy.ALIPAY_PACKAGE,
                rules,
            )
        )
        assertFalse(
            PaymentRecognitionPolicy.ocrFallbackOnNodeMiss(
                PaymentRecognitionPolicy.WECHAT_PACKAGE,
                rules,
            )
        )
    }

    @Test
    fun taobaoFallsBackToOcrImmediatelyWhenNodesEmpty() {
        val pkg = PaymentRecognitionPolicy.TAOBAO_PACKAGE
        assertTrue(PaymentRecognitionPolicy.ocrFallbackWhenNodesEmpty(pkg, rules))
        assertTrue(PaymentRecognitionPolicy.ocrImmediatelyWhenNodesEmpty(pkg, rules))
        assertFalse(PaymentRecognitionPolicy.ocrFirst(pkg, rules))
    }
}
