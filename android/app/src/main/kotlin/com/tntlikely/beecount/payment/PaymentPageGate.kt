package com.tntlikely.beecount.payment

/**
 * 当前窗口的非文本结构指纹（不读取文字，只读取类名 / viewId / 控件类型）。
 *
 * 微信 8.0.81+ 在无障碍模式下通常只暴露 nodes=1、root=null、classes=[-]、ids=[-]：
 * 文字、节点类名、viewId 都读不到，不能依赖节点结构判断页面类型；
 * 目前可用的只有 AccessibilityEvent.className（日志中的 MMWebViewUI / FrameLayout 等），
 * 页面真正是什么内容还需要 OCR 文本守卫再次校验。
 */
data class PaymentPageStructure(
    val packageName: String,
    val eventClassName: String? = null,
    val rootClassName: String? = null,
    val nodeCount: Int = 0,
    val classNames: Set<String> = emptySet(),
    val viewIds: Set<String> = emptySet(),
    val fullScreenMedia: Boolean = false,
    val hasChatInput: Boolean = false,
    val hasMediaControl: Boolean = false,
) {
    fun debugSummary(): String {
        val sampleIds = viewIds.take(8).joinToString(",").ifEmpty { "-" }
        val sampleClasses = classNames.take(6).joinToString(",").ifEmpty { "-" }
        return "nodes=$nodeCount event=$eventClassName root=$rootClassName " +
            "fullScreenMedia=$fullScreenMedia chatInput=$hasChatInput mediaControl=$hasMediaControl " +
            "ids=[$sampleIds] classes=[$sampleClasses]"
    }
}

enum class PaymentPageGateDecision(
    val allowOcr: Boolean,
    val label: String,
) {
    ALLOW_PAYMENT(true, "微信支付页"),
    ALLOW_WEBVIEW(true, "微信 WebView 账单页（OCR 后严格校验账单字段）"),
    CONTINUE_UNKNOWN(false, "未知页面（不自动 OCR，避免聊天图片/视频误识别）"),
    SKIP_MEDIA(false, "图片/视频查看页，跳过 OCR"),
    SKIP_CHAT(false, "微信聊天页，跳过 OCR"),
}

/**
 * 微信 OCR 前的页面来源门禁。
 *
 * 核心目标不是识别文字，而是阻止聊天页、图片查看器、视频播放器进入截图 OCR。
 * 支付宝不受此门禁影响（支付宝节点优先，节点本身就能区分页面类型）。
 *
 * 注意：微信节点类名/viewId 在实测中全部为空，MEDIA/CHAT 的节点类名与 viewId 判断
 * 对微信基本不会命中；微信侧真正生效的是事件类名（ChattingUI / MMWebViewUI 等）、
 * 未知页面默认不 OCR，以及 OCR 文本守卫对聊天/查看器关键词和账单字段的校验。
 */
object PaymentPageGate {
    fun evaluate(
        packageName: String,
        structure: PaymentPageStructure,
        rules: PaymentPageGateRules = PaymentPageGateRules(),
    ): PaymentPageGateDecision {
        if (packageName != PaymentRecognitionPolicy.WECHAT_PACKAGE) {
            return PaymentPageGateDecision.ALLOW_PAYMENT
        }
        return evaluateWeChat(structure, rules)
    }

    fun evaluateWeChat(
        structure: PaymentPageStructure,
        rules: PaymentPageGateRules = PaymentPageGateRules(),
    ): PaymentPageGateDecision {
        val classes = buildList {
            addAll(structure.classNames)
            structure.rootClassName?.let(::add)
            structure.eventClassName?.let(::add)
        }.joinToString(" ").lowercase()
        val ids = structure.viewIds.joinToString(" ").lowercase()

        val hasMediaClass = rules.mediaClassHints.any { classes.contains(it) }
        val hasMediaId = rules.mediaIdHints.any { ids.contains(it) }
        if (structure.fullScreenMedia || structure.hasMediaControl || hasMediaClass || hasMediaId) {
            return PaymentPageGateDecision.SKIP_MEDIA
        }

        val hasChatId = rules.chatIdHints.any { ids.contains(it) }
        val hasChatClass = rules.chatClassHints.any { classes.contains(it) }
        if (structure.hasChatInput || hasChatId || hasChatClass) {
            return PaymentPageGateDecision.SKIP_CHAT
        }

        if (rules.payHints.any { classes.contains(it) || ids.contains(it) }) {
            return PaymentPageGateDecision.ALLOW_PAYMENT
        }
        val eventClass = structure.eventClassName?.lowercase().orEmpty()
        if (rules.webViewClassHints.any { eventClass.contains(it) }) {
            return PaymentPageGateDecision.ALLOW_WEBVIEW
        }
        return PaymentPageGateDecision.CONTINUE_UNKNOWN
    }
}