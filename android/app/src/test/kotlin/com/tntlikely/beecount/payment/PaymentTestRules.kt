package com.tntlikely.beecount.payment

/** 单测用远程规则词表（与 payment_rules.json 的对应字段保持一致）。 */
object PaymentTestRules {
    val entryCues = listOf(
        "正在付款", "付款中", "更改付款方式", "付款方式", "收银台", "确认付款",
        "立即付款", "支付方式", "请选择付款方式", "请输入支付密码", "输入支付密码",
        "待支付", "待付款", "立即支付", "去支付", "确认支付"
    )
    val internalTransferStrong = listOf(
        "零钱提现", "提现成功", "提现到账", "提现已到账", "提现受理", "提现单号",
        "提现金额", "提现方式", "提现到银行卡", "提现到账银行卡", "提现服务费",
        "提现记录", "提现进度", "已到账银行卡",
        "零钱充值", "充值到零钱", "充值到余额", "转入零钱通", "转出零钱通",
        "自动转入零钱通", "零钱通转入", "零钱通转出",
        "余额宝转入", "余额宝转出", "转入余额宝", "转出余额宝", "自动转入余额宝"
    )
    val internalTransferReceiptFields = listOf(
        "到账时间", "支付时间", "交易单号", "订单号", "银行卡", "服务费",
        "零钱", "余额", "明细", "记录", "预计", "手续费"
    )
    val pageTimeLabels = listOf(
        "支付时间", "付款时间", "交易时间", "创建时间", "下单时间", "扣款时间",
        "转账时间", "支付日期", "交易日期", "到账时间"
    )
    val uiNoise = listOf(
        "请选择", "暂时不用", "加载中", "确认付款", "更改付款方式", "付款方式", "收银台",
        "立即付款", "去支付", "提交订单", "正在付款", "付款中", "支付方式", "选择",
        "返回", "取消", "确定", "添加", "切换", "查看详情", "完成", "关闭", "我知道了",
        "余额", "银行卡", "信用卡", "花呗", "余额宝", "零钱", "添加银行卡", "使用新卡",
        "到店支付", "立减券", "优惠券", "支付成功", "付款成功", "回首页",
        "交易详情", "主页", "小票", "交易服务"
    )
    val listPageTitles = listOf(
        "支付消息", "服务消息", "账单列表", "账单明细", "交易记录",
        "收支明细", "我的账单", "账单总览", "本月支出"
    )
    val productFieldLabels = listOf("商品名称", "商品", "商品说明")
    val nonMerchantPrefixes = listOf(
        "收款方备注", "付款方留言", "收款金额", "备注", "留言", "附言", "转账说明", "交易说明",
        "交易方式", "订单信息", "当前状态", "支付时间", "转账时间", "支付奖励",
        "收单机构", "清算机构", "收款方服务", "账单服务", "交易详情", "主页"
    )
    val paymentInstitutionBlacklist = listOf(
        "财付通支付科技", "财付通", "支付宝（中国）网络技术", "支付宝(中国)网络技术",
        "银联商务", "中国银联", "网联清算"
    )
    val extraMerchantBadWords = listOf(
        "消费券", "代金券", "优惠券", "满减券", "红包", "神券", "立减金", "现金奖励", "福利", "抽奖"
    )

    val transferConfirm = PaymentTransferConfirmRules(
        prefixWords = listOf("等待", "待"),
        actionWords = listOf("确认收款", "确认收钱", "收款"),
        ignoreNames = listOf("对方", "好友", "朋友"),
    )

    val guardRules = PaymentOcrGuardRules(
        playerHints = listOf("播放", "暂停", "全屏", "退出全屏", "静音", "倍速", "清晰度", "下载视频", "保存视频", "转发视频"),
        viewerHints = listOf("查看原图", "保存图片", "图片已保存", "转发给朋友", "发送给朋友", "撤回", "下载原图", "查看大图"),
        chatHints = listOf("按住说话", "按住 说话", "可按住 转文字", "可按住转文字", "转文字", "语音输入", "发送消息", "请输入消息"),
        payPageHints = listOf(
            "完成", "返回商家", "账单", "查看账单", "账单详情", "交易详情", "支付凭证",
            "当前状态", "支付时间", "付款时间", "交易单号", "经营单号",
            "收单机构", "支付方式", "付款方式", "收款方"
        ),
        strongBillHints = listOf(
            "当前状态", "支付时间", "付款时间", "交易单号", "经营单号",
            "收单机构", "支付方式", "付款方式", "账单详情", "交易详情", "支付凭证", "收款方"
        ),
    )

    val gateRules = PaymentPageGateRules(
        mediaClassHints = listOf(
            "photoview", "subsamplingscaleimageview", "subscaleview", "surfaceview", "textureview",
            "videoview", "playerview", "exoplayer", "videoplayer", "imagebrowser"
        ),
        mediaIdHints = listOf(
            "photo_view", "photoview", "image_viewer", "imageviewer", "image_browser", "video_player",
            "videoplayer", "video_view", "surface_view", "texture_view", "seek_bar", "seekbar",
            "video_progress", "player_progress"
        ),
        chatIdHints = listOf("chat_input", "input_edit", "voice_input", "chat_input_area", "chatting", "chat_footer"),
        chatClassHints = listOf("chatting", "chatui", "conversation", "chatroom"),
        webViewClassHints = listOf("mmwebview", "webviewui", "appbrand"),
        payHints = listOf("wallet", "wxpaysdk", "wxpay", "wechatpay", "payment", "pay_", "_pay", "bill", "receipt", "trade", "order", "remittance", "transfer"),
    )
}

/** 给单测里手写的旧版规则补上远程新增词表，避免每个用例重复粘贴。 */
fun PaymentRules.withTestExtras(): PaymentRules = copy(
    primaryAmountLabels = setOf("实付款", "实付"),
    balanceLabelWords = listOf("余额"),
    balanceLabelExcludeWords = listOf("余额宝"),
    entryCues = PaymentTestRules.entryCues,
    internalTransferStrong = PaymentTestRules.internalTransferStrong,
    internalTransferReceiptFields = PaymentTestRules.internalTransferReceiptFields,
    pageTimeLabels = PaymentTestRules.pageTimeLabels,
    uiNoise = PaymentTestRules.uiNoise,
    listPageTitles = PaymentTestRules.listPageTitles,
    productFieldLabels = PaymentTestRules.productFieldLabels,
    nonMerchantPrefixes = PaymentTestRules.nonMerchantPrefixes,
    paymentInstitutionBlacklist = PaymentTestRules.paymentInstitutionBlacklist,
    extraMerchantBadWords = PaymentTestRules.extraMerchantBadWords,
    ocrGuard = PaymentTestRules.guardRules,
    pageGate = PaymentTestRules.gateRules,
    transferConfirm = PaymentTestRules.transferConfirm,
)
