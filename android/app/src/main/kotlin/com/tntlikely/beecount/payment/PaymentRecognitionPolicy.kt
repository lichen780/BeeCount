package com.tntlikely.beecount.payment

/**
 * 支付页识别来源优先级。
 *
 * 微信 8.0.81+ 会清空无障碍节点，所以微信窗口直接截屏 OCR；
 * 支付宝可以正常读取无障碍节点，必须节点优先，只在节点为空或节点未命中成功页时用 OCR 兜底。
 */
internal object PaymentRecognitionPolicy {
    const val WECHAT_PACKAGE = "com.tencent.mm"
    const val ALIPAY_PACKAGE = "com.eg.android.AlipayGphone"

    fun ocrFirst(packageName: String): Boolean = packageName == WECHAT_PACKAGE

    fun ocrFallbackWhenNodesEmpty(packageName: String): Boolean =
        packageName == WECHAT_PACKAGE || packageName == ALIPAY_PACKAGE

    fun ocrFallbackOnNodeMiss(packageName: String): Boolean =
        packageName == ALIPAY_PACKAGE
}