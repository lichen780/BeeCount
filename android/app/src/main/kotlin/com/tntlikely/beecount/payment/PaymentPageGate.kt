package com.tntlikely.beecount.payment

/**
 * 当前窗口的非文本结构指纹（不读取文字，只读取类名 / viewId / 控件类型）。
 *
 * 微信 8.0.81+ 会清空无障碍文字节点，但窗口结构和控件类型仍可能保留；
 * OCR 支付识别前先用它判断当前是支付页、聊天页还是图片/视频查看页。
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
    CONTINUE_UNKNOWN(false, "未知页面（不自动 OCR，避免聊天图片/视频误识别）"),
    SKIP_MEDIA(false, "图片/视频查看页，跳过 OCR"),
    SKIP_CHAT(false, "微信聊天页，跳过 OCR"),
}

/**
 * 微信 OCR 前的页面来源门禁。
 *
 * 核心目标不是识别文字，而是阻止聊天页、图片查看器、视频播放器进入截图 OCR。
 * 支付宝不受此门禁影响（支付宝节点优先，节点本身就能区分页面类型）。
 */
object PaymentPageGate {
    private val MEDIA_CLASS_HINTS = listOf(
        "photoview",
        "subsamplingscaleimageview",
        "subscaleview",
        "surfaceview",
        "textureview",
        "videoview",
        "playerview",
        "exoplayer",
        "videoplayer",
        "imagebrowser",
    )
    private val MEDIA_ID_HINTS = listOf(
        "photo_view",
        "photoview",
        "image_viewer",
        "imageviewer",
        "image_browser",
        "video_player",
        "videoplayer",
        "video_view",
        "surface_view",
        "texture_view",
        "seek_bar",
        "seekbar",
        "video_progress",
        "player_progress",
    )
    private val CHAT_ID_HINTS = listOf(
        "chat_input",
        "input_edit",
        "voice_input",
        "chat_input_area",
        "chatting",
        "chat_footer",
    )
    private val CHAT_CLASS_HINTS = listOf(
        "chatting",
        "chatui",
        "conversation",
        "chatroom",
    )
    private val PAY_HINTS = listOf(
        "wallet",
        "wxpaysdk",
        "wxpay",
        "wechatpay",
        "payment",
        "pay_",
        "_pay",
        "bill",
        "receipt",
        "trade",
        "order",
    )

    fun evaluate(packageName: String, structure: PaymentPageStructure): PaymentPageGateDecision {
        if (packageName != PaymentRecognitionPolicy.WECHAT_PACKAGE) {
            return PaymentPageGateDecision.ALLOW_PAYMENT
        }
        return evaluateWeChat(structure)
    }

    fun evaluateWeChat(structure: PaymentPageStructure): PaymentPageGateDecision {
        val classes = buildList {
            addAll(structure.classNames)
            structure.rootClassName?.let(::add)
            structure.eventClassName?.let(::add)
        }.joinToString(" ").lowercase()
        val ids = structure.viewIds.joinToString(" ").lowercase()

        val hasMediaClass = MEDIA_CLASS_HINTS.any { classes.contains(it) }
        val hasMediaId = MEDIA_ID_HINTS.any { ids.contains(it) }
        if (structure.fullScreenMedia || structure.hasMediaControl || hasMediaClass || hasMediaId) {
            return PaymentPageGateDecision.SKIP_MEDIA
        }

        val hasChatId = CHAT_ID_HINTS.any { ids.contains(it) }
        val hasChatClass = CHAT_CLASS_HINTS.any { classes.contains(it) }
        if (structure.hasChatInput || hasChatId || hasChatClass) {
            return PaymentPageGateDecision.SKIP_CHAT
        }

        if (PAY_HINTS.any { classes.contains(it) || ids.contains(it) }) {
            return PaymentPageGateDecision.ALLOW_PAYMENT
        }
        return PaymentPageGateDecision.CONTINUE_UNKNOWN
    }
}