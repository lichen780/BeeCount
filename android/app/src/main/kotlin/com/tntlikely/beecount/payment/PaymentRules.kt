package com.tntlikely.beecount.payment

/**
 * 可热更新的付款页识别规则（纯 Kotlin，不依赖 Android API）。
 *
 * 所有识别规则只从云端 JSON 获取，APK 不再内置任何成功词/拒绝词/金额标签/组合规则/
 * 商户标签/商户黑名单/交易号标签。运行时由 [PaymentRulesStore] 拉取并缓存最近一次成功获取的云端规则；
 * 修改规则只需更新云端 JSON，不需要重新构建/安装 APK。
 */
data class CompositePaymentRule(
    val packageName: String? = null,
    val marker: String,
    val allOf: List<String>,
    val anchor: String? = null,
    val clearMerchant: Boolean = false,
)

data class PaymentRules(
    val version: Int,
    val successMarkers: List<String>,
    val rejectMarkers: List<String>,
    val compositeRules: List<CompositePaymentRule>,
    val strongAmountLabels: Set<String>,
    val otherAmountLabels: Set<String>,
    val ocrStatusPrefixes: List<String>,
    val noiseAmountWords: List<String>,
    val merchantLabels: List<String>,
    val merchantBlacklist: Set<String>,
    val merchantBadSubstrings: List<String>,
    val tradeNoLabels: List<String>,
) {
    val allAmountLabels: List<String>
        get() = (strongAmountLabels + otherAmountLabels).sortedByDescending { it.length }

    companion object {
        /**
         * 云端规则尚未拉取成功时的占位值，不包含任何本地规则词表。
         * 此时分析器不会命中任何页面，需联网从云端获取规则后再识别。
         */
        val EMPTY = PaymentRules(
            version = 0,
            successMarkers = emptyList(),
            rejectMarkers = emptyList(),
            compositeRules = emptyList(),
            strongAmountLabels = emptySet(),
            otherAmountLabels = emptySet(),
            ocrStatusPrefixes = emptyList(),
            noiseAmountWords = emptyList(),
            merchantLabels = emptyList(),
            merchantBlacklist = emptySet(),
            merchantBadSubstrings = emptyList(),
            tradeNoLabels = emptyList(),
        )
    }
}