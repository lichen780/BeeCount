package com.tntlikely.beecount.payment

/**
 * 支付页识别来源策略。
 *
 * 策略按包名全部由云端 `payment_rules.json` 的 `recognitionPolicy` 配置：
 * OCR 优先（微信）、节点优先并在节点为空/未命中时 OCR 兜底（支付宝）、空节点立即 OCR（淘宝等纯图片容器页）。
 * 包名常量只作为系统页面门禁的锚点，不在代码里写死任何 App 的识别策略。
 */
internal object PaymentRecognitionPolicy {
    const val WECHAT_PACKAGE = "com.tencent.mm"
    const val ALIPAY_PACKAGE = "com.eg.android.AlipayGphone"
    const val TAOBAO_PACKAGE = "com.taobao.taobao"

    fun ocrFirst(packageName: String, rules: PaymentRecognitionRules): Boolean =
        packageName in rules.ocrFirstPackages

    fun ocrFallbackWhenNodesEmpty(packageName: String, rules: PaymentRecognitionRules): Boolean =
        packageName in rules.ocrFallbackWhenNodesEmptyPackages

    fun ocrFallbackOnNodeMiss(packageName: String, rules: PaymentRecognitionRules): Boolean =
        packageName in rules.ocrFallbackOnNodeMissPackages

    fun ocrImmediatelyWhenNodesEmpty(packageName: String, rules: PaymentRecognitionRules): Boolean =
        packageName in rules.ocrImmediatelyWhenNodesEmptyPackages
}
