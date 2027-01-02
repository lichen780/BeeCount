package com.tntlikely.beecount.payment

/**
 * 可热更新的付款页识别规则（纯 Kotlin，不依赖 Android API）。
 *
 * 所有识别规则只从云端 JSON 获取，APK 不再内置任何成功词/拒绝词/金额标签/组合规则/
 * 商户标签/商户黑名单/交易号标签/自动分类规则。运行时由 [PaymentRulesStore] 拉取并缓存最近一次成功获取的云端规则；
 * 修改规则只需更新云端 JSON，不需要重新构建/安装 APK。
 */
data class CompositePaymentRule(
    val packageName: String? = null,
    val marker: String,
    val allOf: List<String>,
    val anchor: String? = null,
    val clearMerchant: Boolean = false,
)

/** 云端自动分类规则：命中 keywords 后，把快记面板预选到 BeeCount 中对应的分类。 */
data class PaymentCategoryRule(
    val category: String,
    val keywords: List<String>,
    val kind: String = "expense",
    val aliases: List<String> = emptyList(),
    val excludeKeywords: List<String> = emptyList(),
)

/**
 * 云端时段细分规则：例如先识别为“餐饮”后，再按交易时间选择“早餐/午餐/晚餐/夜宵”。
 * start / end 使用 HH:mm；start > end 表示跨午夜（如 21:30–04:59）。
 */
data class PaymentTimeCategoryRule(
    val whenCategory: String,
    val category: String,
    val start: String,
    val end: String,
    val kind: String = "expense",
    val aliases: List<String> = emptyList(),
)

/** 微信 OCR 文本守卫词表（云端配置，可在不发版的情况下增删）。 */
data class PaymentOcrGuardRules(
    val playerHints: List<String> = emptyList(),
    val viewerHints: List<String> = emptyList(),
    val chatHints: List<String> = emptyList(),
    val payPageHints: List<String> = emptyList(),
    val strongBillHints: List<String> = emptyList(),
)

/** 微信转账付款成功页的待确认句式词表（云端配置：「待[昵称]确认收款」）。 */
data class PaymentTransferConfirmRules(
    val prefixWords: List<String> = emptyList(),
    val actionWords: List<String> = emptyList(),
    val ignoreNames: List<String> = emptyList(),
)

/** 微信 OCR 前的页面来源门禁线索词（类名 / viewId 片段，云端配置）。 */
data class PaymentPageGateRules(
    val mediaClassHints: List<String> = emptyList(),
    val mediaIdHints: List<String> = emptyList(),
    val chatIdHints: List<String> = emptyList(),
    val chatClassHints: List<String> = emptyList(),
    val webViewClassHints: List<String> = emptyList(),
    val payHints: List<String> = emptyList(),
)


/** 各 App 的识屏来源策略（OCR 优先 / 节点为空兜底 / 节点未命中兜底 / 空节点立即 OCR），全部由云端 JSON 配置。 */
data class PaymentRecognitionRules(
    val ocrFirstPackages: List<String> = emptyList(),
    val ocrFallbackWhenNodesEmptyPackages: List<String> = emptyList(),
    val ocrFallbackOnNodeMissPackages: List<String> = emptyList(),
    val ocrImmediatelyWhenNodesEmptyPackages: List<String> = emptyList(),
)

/** 支付通知解析词表（拒收线索、成功线索、营销线索、金额/商户标签、噪声词等），由云端 JSON 配置。 */
data class PaymentNotificationRules(
    val rejectCues: List<String> = emptyList(),
    val successCues: List<String> = emptyList(),
    val marketingCues: List<String> = emptyList(),
    val definitiveSuccessCues: List<String> = emptyList(),
    val noiseAmountWords: List<String> = emptyList(),
    val uiNoise: List<String> = emptyList(),
    val genericMerchants: List<String> = emptyList(),
    val amountLabels: List<String> = emptyList(),
    val originalLabels: List<String> = emptyList(),
    val discountLabels: List<String> = emptyList(),
    val merchantLabels: List<String> = emptyList(),
    val tradeNoLabels: List<String> = emptyList(),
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
    val originalLabels: List<String> = emptyList(),
    val discountLabels: List<String> = emptyList(),
    val merchantLabels: List<String>,
    val merchantBlacklist: Set<String>,
    val merchantBadSubstrings: List<String>,
    val tradeNoLabels: List<String>,
    val categoryRules: List<PaymentCategoryRule> = emptyList(),
    val timeCategoryRules: List<PaymentTimeCategoryRule> = emptyList(),
    /** 实付类最高优先级标签（如 实付 / 实付款）：页面同时出现「支付金额 原价」和「实付 优惠后金额」时，优先取这里。 */
    val primaryAmountLabels: Set<String> = emptySet(),
    val balanceLabelWords: List<String> = emptyList(),
    val balanceLabelExcludeWords: List<String> = emptyList(),
    val entryCues: List<String> = emptyList(),
    val internalTransferStrong: List<String> = emptyList(),
    val internalTransferReceiptFields: List<String> = emptyList(),
    val pageTimeLabels: List<String> = emptyList(),
    val uiNoise: List<String> = emptyList(),
    val listPageTitles: List<String> = emptyList(),
    val productFieldLabels: List<String> = emptyList(),
    val nonMerchantPrefixes: List<String> = emptyList(),
    val paymentInstitutionBlacklist: List<String> = emptyList(),
    val extraMerchantBadWords: List<String> = emptyList(),
    val ocrGuard: PaymentOcrGuardRules = PaymentOcrGuardRules(),
    val pageGate: PaymentPageGateRules = PaymentPageGateRules(),
    val transferConfirm: PaymentTransferConfirmRules = PaymentTransferConfirmRules(),
    val recognitionPolicy: PaymentRecognitionRules = PaymentRecognitionRules(),
    val notification: PaymentNotificationRules = PaymentNotificationRules(),
    val paymentMethodLabels: List<String> = emptyList(),
    val merchantNameStrongWords: List<String> = emptyList(),
    val listPageDetailLabels: List<String> = emptyList(),
    val internalTransferWords: List<String> = emptyList(),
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
            originalLabels = emptyList(),
            discountLabels = emptyList(),
            merchantLabels = emptyList(),
            merchantBlacklist = emptySet(),
            merchantBadSubstrings = emptyList(),
            tradeNoLabels = emptyList(),
            categoryRules = emptyList(),
            timeCategoryRules = emptyList(),
            primaryAmountLabels = emptySet(),
            balanceLabelWords = emptyList(),
            balanceLabelExcludeWords = emptyList(),
            entryCues = emptyList(),
            internalTransferStrong = emptyList(),
            internalTransferReceiptFields = emptyList(),
            pageTimeLabels = emptyList(),
            uiNoise = emptyList(),
            listPageTitles = emptyList(),
            productFieldLabels = emptyList(),
            nonMerchantPrefixes = emptyList(),
            paymentInstitutionBlacklist = emptyList(),
            extraMerchantBadWords = emptyList(),
            ocrGuard = PaymentOcrGuardRules(),
            pageGate = PaymentPageGateRules(),
            transferConfirm = PaymentTransferConfirmRules(),
            recognitionPolicy = PaymentRecognitionRules(),
            notification = PaymentNotificationRules(),
            paymentMethodLabels = emptyList(),
            merchantNameStrongWords = emptyList(),
            listPageDetailLabels = emptyList(),
            internalTransferWords = emptyList(),
        )
    }
}