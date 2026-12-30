package com.tntlikely.beecount.payment

data class PaymentOcrGuardResult(
    val allowed: Boolean,
    val reason: String,
)

/**
 * 微信 OCR 结果的页面内容校验。
 *
 * 仅靠“支付成功 + 金额”无法区分真实支付页与聊天里的付款截图/视频帧，
 * 因此 OCR 后还要过滤图片/视频查看器控件、聊天输入区，并要求存在微信支付页的操作区或账单字段。
 */
object PaymentOcrGuard {
    private val VIDEO_TIME_RANGE = Regex("""\d{1,2}[:：]\d{2}\s*[/|｜]\s*\d{1,2}[:：]\d{2}""")
    private val VIDEO_TIME_LINE = Regex("""^\d{1,2}[:：]\d{2}$""")

    fun checkWechatOcr(
        lines: List<String>,
        strictBillFields: Boolean = false,
        rules: PaymentOcrGuardRules = PaymentOcrGuardRules(),
    ): PaymentOcrGuardResult {
        val compact = lines.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
        if (compact.isEmpty()) return PaymentOcrGuardResult(false, "OCR 文本为空")

        if (VIDEO_TIME_RANGE.containsMatchIn(compact)) {
            return PaymentOcrGuardResult(false, "检测到视频进度条时间，疑似视频播放画面")
        }
        val timeLines = lines.count { VIDEO_TIME_LINE.matches(it.trim()) }
        val playerHint = rules.playerHints.firstOrNull { compact.contains(it) }
        if (timeLines >= 2 && playerHint != null) {
            return PaymentOcrGuardResult(false, "检测到视频播放时间与控件「$playerHint」")
        }

        val viewerHint = rules.viewerHints.firstOrNull { compact.contains(it) }
        if (viewerHint != null) {
            return PaymentOcrGuardResult(false, "检测到图片/视频查看器文字「$viewerHint」")
        }

        val chatHint = rules.chatHints.firstOrNull { compact.contains(it) }
        if (chatHint != null) {
            return PaymentOcrGuardResult(false, "检测到聊天输入区文字「$chatHint」")
        }

        if (rules.payPageHints.none { compact.contains(it) }) {
            return PaymentOcrGuardResult(false, "缺少微信支付页面操作区/账单字段，疑似聊天截图或视频画面")
        }
        if (strictBillFields && rules.strongBillHints.none { compact.contains(it) }) {
            return PaymentOcrGuardResult(false, "微信 WebView 缺少账单详情字段，拒绝仅含“完成”的支付截图画面")
        }

        return PaymentOcrGuardResult(true, "通过微信支付页面内容校验")
    }
}