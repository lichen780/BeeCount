package com.tntlikely.beecount.payment

import org.junit.Assert.assertEquals
import org.junit.Test

class PaymentPageGateTest {
    private val gate = PaymentTestRules.gateRules

    private fun eval(pkg: String, structure: PaymentPageStructure) =
        PaymentPageGate.evaluate(pkg, structure, gate)

    private fun evalWeChat(structure: PaymentPageStructure) =
        PaymentPageGate.evaluateWeChat(structure, gate)

    @Test
    fun wechatFullScreenImageViewer_isBlocked() {
        val decision = eval(
            PaymentRecognitionPolicy.WECHAT_PACKAGE,
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                nodeCount = 20,
                fullScreenMedia = true,
            ),
        )
        assertEquals(PaymentPageGateDecision.SKIP_MEDIA, decision)
    }

    @Test
    fun wechatVideoSurfaceView_isBlocked() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                nodeCount = 10,
                classNames = setOf("android.view.SurfaceView"),
            ),
        )
        assertEquals(PaymentPageGateDecision.SKIP_MEDIA, decision)
    }

    @Test
    fun wechatChatInput_isBlocked() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                nodeCount = 15,
                hasChatInput = true,
            ),
        )
        assertEquals(PaymentPageGateDecision.SKIP_CHAT, decision)
    }

    @Test
    fun wechatChattingActivityClass_isBlocked() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                eventClassName = "com.tencent.mm.ui.chatting.ChattingUI",
                nodeCount = 0,
            ),
        )
        assertEquals(PaymentPageGateDecision.SKIP_CHAT, decision)
    }

    @Test
    fun wechatWalletBillWebView_isAllowedWithStrictGuard() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                eventClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
                nodeCount = 1,
                rootClassName = null,
            ),
        )
        assertEquals(PaymentPageGateDecision.ALLOW_WEBVIEW, decision)
    }

    @Test
    fun wechatMiniProgramTradeDetail_isAllowedWithStrictGuard() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                eventClassName = "com.tencent.mm.plugin.appbrand.ui.AppBrandPluginUI",
                nodeCount = 20,
                classNames = setOf("android.webkit.WebView"),
            ),
        )
        assertEquals(PaymentPageGateDecision.ALLOW_WEBVIEW, decision)
    }

    @Test
    fun wechatWalletPage_isAllowed() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                eventClassName = "com.tencent.mm.plugin.wallet.pay.ui.WalletPayResultUI",
                nodeCount = 30,
                viewIds = setOf("com.tencent.mm:id/wallet_pay_result"),
            ),
        )
        assertEquals(PaymentPageGateDecision.ALLOW_PAYMENT, decision)
    }

    @Test
    fun wechatEmptyNodesWithGenericFrameLayoutEvent_doesNotOcr() {
        // 真机日志：nodes=1 root=null classes=[-] ids=[-] event=android.widget.FrameLayout
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                eventClassName = "android.widget.FrameLayout",
                nodeCount = 1,
                rootClassName = null,
            ),
        )
        assertEquals(PaymentPageGateDecision.CONTINUE_UNKNOWN, decision)
        org.junit.Assert.assertFalse(decision.allowOcr)
    }

    @Test
    fun wechatUnknownPage_doesNotAutoOcrOrPopup() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                nodeCount = 0,
            ),
        )
        assertEquals(PaymentPageGateDecision.CONTINUE_UNKNOWN, decision)
        org.junit.Assert.assertFalse(decision.allowOcr)
    }

    @Test
    fun alipayIsNotAffectedByWechatGate() {
        val decision = eval(
            PaymentRecognitionPolicy.ALIPAY_PACKAGE,
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.ALIPAY_PACKAGE,
                hasChatInput = true,
            ),
        )
        assertEquals(PaymentPageGateDecision.ALLOW_PAYMENT, decision)
    }

    @Test
    fun wechatRemittanceResultPage_isAllowed() {
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                eventClassName = "com.tencent.mm.plugin.remittance.ui.RemittanceResultUI",
                nodeCount = 1,
            ),
        )
        assertEquals(PaymentPageGateDecision.ALLOW_PAYMENT, decision)
    }

    @Test
    fun wechatTransferSuccessContainer_isAllowed() {
        // 真机日志：微信转账付款成功后结果页窗口类为 com.tencent.mm.framework.app.UIPageFragmentActivity。
        val decision = evalWeChat(
            PaymentPageStructure(
                packageName = PaymentRecognitionPolicy.WECHAT_PACKAGE,
                eventClassName = "com.tencent.mm.framework.app.UIPageFragmentActivity",
                nodeCount = 1,
            ),
        )
        assertEquals(PaymentPageGateDecision.ALLOW_PAYMENT, decision)
    }
}
