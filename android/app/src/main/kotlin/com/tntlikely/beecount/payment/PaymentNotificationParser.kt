package com.tntlikely.beecount.payment

/**
 * 支付类 App 的通知解析（微信 / 支付宝 / 云闪付 / 电商 / 外卖等）。
 *
 * 仅处理「已完成的消费支出」，不改动 SMS：退款、收款、转账、提现、还款、
 * 待支付、失败、验证码和营销通知一律不生成候选。通知只是无障碍识屏的补充通道，
 * 解析结果仍会经过同一套去重和原地快记面板确认。
 */
object PaymentNotificationParser {

    private const val NUM = """([0-9]{1,3}(?:,[0-9]{3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)"""
    private val LABELED_AMOUNT = Regex(
        """(?:实付(?:金额)?|实际支付|实际付款|支付金额|付款金额|交易金额|扣款金额|消费金额|支出金额)[：:\s]*(?:人民币|RMB|CNY)?\s*[¥￥]?\s*$NUM"""
    )
    private val CURRENCY_AMOUNT = Regex("""(?:[¥￥]|人民币|RMB|CNY)\s*$NUM""")
    private val YUAN_AMOUNT = Regex("""$NUM\s*元""")
    private val LABELED_MERCHANT = Regex(
        """(?:商户全称|商户名称|商家名称|收款方|收款商户|交易对方|商户|商家)[：:]\s*([^，,。;；|\n]{2,30})"""
    )
    private val MERCHANT_PAY_TO = Regex("""向(.{1,24}?)(?:付款|支付|转账)""")
    private val MERCHANT_AT = Regex("""你在(.{1,24}?)(?:有一笔|消费)""")
    private val TRADE_NO = Regex(
        """(?:交易单号|订单编号|订单号|交易号|流水号)[：:\s]*([0-9A-Za-z_-]{8,40})"""
    )
    private val ORIGINAL_LABEL = Regex("""(?:原价|商品原价|订单金额|门市价)[：:\s]*[¥￥]?\s*$NUM""")
    private val DISCOUNT_LABEL = Regex("""(?:已优惠|优惠|立减|减免|抵扣|红包)[：:\s]*[-−－]?\s*[¥￥]?\s*$NUM""")

    private val REJECT_CUES = listOf(
        "待支付", "待付款", "未支付", "尚未支付", "支付失败", "付款失败", "扣款失败",
        "交易失败", "交易关闭", "订单关闭", "已取消", "支付超时", "验证码", "校验码",
        "登录", "注册", "绑定", "还款提醒", "待还", "应还", "账单日", "还款日",
        "待领取", "领取", "抽奖", "中奖", "优惠券", "立减券", "红包", "积分",
        "退款", "退回", "收款成功", "收款到账", "已收款", "已收钱", "到账", "入账",
        "收入", "转入", "转出", "提现", "充值", "零钱通", "余额宝", "自动续费提醒",
        "预约", "订阅", "开通", "续费", "免密支付开通"
    )
    private val SUCCESS_CUES = listOf(
        "支付成功", "付款成功", "扣款成功", "消费成功", "交易成功", "支付完成",
        "付款完成", "成功付款", "已支付", "已付款", "已扣款"
    )
    private val EXPENSE_SENTENCE = Regex(
        """一笔[^。;；\n]{0,16}元的支出|支出[：:\s]*[¥￥]?\s*$NUM"""
    )
    private val NOISE_AMOUNT_WORDS = listOf(
        "余额", "可用", "额度", "优惠", "立减", "原价", "红包", "积分", "券", "抵扣",
        "已省", "节省", "满减", "返现", "奖励", "手续费", "运费", "配送费"
    )
    private val UI_NOISE = listOf(
        "支付成功", "付款成功", "交易成功", "已支付", "微信支付", "支付宝", "云闪付",
        "收银台", "确认付款", "立即支付", "完成", "返回", "关闭", "查看详情", "查看账单",
        "点击查看", "详情", "通知", "消息", "提醒"
    )
    private val GENERIC_MERCHANTS = setOf(
        "微信支付", "支付宝", "云闪付", "未知商户", "支付", "消费", "商家"
    )

    fun parse(
        packageName: String,
        title: String,
        text: String,
        rules: PaymentRules = PaymentRules.EMPTY,
        nowMs: Long = System.currentTimeMillis(),
    ): PaymentCandidate? {
        val app = PaymentWatchApps.find(packageName) ?: return null
        val cleanTitle = normalize(title)
        val cleanText = normalize(text)
        val all = listOf(cleanTitle, cleanText).filter { it.isNotBlank() }.joinToString(" ")
        if (all.length < 4) return null
        if (REJECT_CUES.any { all.contains(it) }) return null
        if (rules.rejectMarkers.any { all.contains(it) }) return null
        if (SUCCESS_CUES.none { all.contains(it) } && !EXPENSE_SENTENCE.containsMatchIn(all)) return null
        if (isMarketingOnly(all)) return null

        val amount = findAmount(cleanText) ?: findAmount(all) ?: return null
        if (amount < 0.01 || amount > 1_000_000.0) return null
        val merchant = findMerchant(packageName, app.label, all)
        val tradeNo = TRADE_NO.find(all)?.groupValues?.getOrNull(1)
        val original = ORIGINAL_LABEL.find(all)?.groupValues?.getOrNull(1)
            ?.replace(",", "")?.toDoubleOrNull()?.takeIf { it > amount }
        val discountRaw = DISCOUNT_LABEL.find(all)?.groupValues?.getOrNull(1)
            ?.replace(",", "")?.toDoubleOrNull()?.takeIf { it > 0 }
        val discount = when {
            discountRaw != null && original == null -> discountRaw.takeIf { it < amount }
            original != null -> round2(original - amount).takeIf { it > 0 }
            else -> null
        }
        val origin = when {
            cleanTitle.contains("微信支付") || packageName == "com.tencent.mm" -> "微信支付"
            packageName == "com.eg.android.AlipayGphone" -> "支付宝"
            else -> app.label
        }
        // 微信标题常常只写「微信支付」，正文里的商户才是真商户；找不到时保留空商户，不用通道名硬凑。
        val finalMerchant = merchant?.takeIf { it.isNotBlank() && it !in GENERIC_MERCHANTS }
        return PaymentCandidate(
            packageName = packageName,
            appLabel = app.label,
            amount = amount,
            originalAmount = original,
            discountAmount = discount,
            merchant = finalMerchant,
            tradeNo = tradeNo,
            matchedMarker = "通知：$origin",
            rawText = "$cleanTitle | $cleanText".trim().take(600),
            occurredAtMs = nowMs,
        )
    }

    private fun isMarketingOnly(text: String): Boolean {
        val marketing = listOf("最高可得", "最高得", "最高立减", "最高减", "立即抢", "去参与", "去领取", "点击领取", "开通会员", "省钱卡", "限时")
        if (marketing.none { text.contains(it) }) return false
        return !text.contains("已支付") && !text.contains("支付成功") && !text.contains("付款成功") && !text.contains("扣款成功")
    }

    private fun findAmount(text: String): Double? {
        LABELED_AMOUNT.find(text)?.groupValues?.getOrNull(1)?.let { raw ->
            raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
        }
        // 逐段过滤：余额、优惠、积分、额度等数字不能当付款金额
        val clauses = text.split(Regex("""[，,。;；|\n]""")).map { it.trim() }.filter { it.isNotEmpty() }
        for (clause in clauses) {
            if (NOISE_AMOUNT_WORDS.any { clause.contains(it) }) continue
            CURRENCY_AMOUNT.find(clause)?.groupValues?.getOrNull(1)?.let { raw ->
                raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
            }
            YUAN_AMOUNT.find(clause)?.groupValues?.getOrNull(1)?.let { raw ->
                raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
            }
        }
        // 整段里带「已支付/支出」的句子，去掉噪声词后再兜一次
        val cleaned = NOISE_AMOUNT_WORDS.fold(text) { acc, w ->
            if (w == "优惠") acc.replace(Regex("""(?:已优惠|优惠)\s*[¥￥]?\s*$NUM"""), "")
            else acc
        }
        CURRENCY_AMOUNT.find(cleaned)?.groupValues?.getOrNull(1)?.let { raw ->
            raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
        }
        YUAN_AMOUNT.find(cleaned)?.groupValues?.getOrNull(1)?.let { raw ->
            raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
        }
        return null
    }

    private fun findMerchant(packageName: String, appLabel: String, all: String): String? {
        val candidates = listOfNotNull(
            LABELED_MERCHANT.find(all)?.groupValues?.getOrNull(1),
            MERCHANT_PAY_TO.find(all)?.groupValues?.getOrNull(1),
            MERCHANT_AT.find(all)?.groupValues?.getOrNull(1),
        )
        for (raw in candidates) {
            val v = cleanMerchant(raw) ?: continue
            if (v !in GENERIC_MERCHANTS) return v
        }
        // 电商/外卖/出行 App 的通知常常只写「支付成功」，用平台名兜底商户。
        return when (packageName) {
            "com.tencent.mm", "com.eg.android.AlipayGphone" -> null
            else -> appLabel
        }
    }

    private fun cleanMerchant(raw: String?): String? {
        var v = raw?.trim()?.trim('：', ':', '，', ',', '。', '.', ' ', '|') ?: return null
        v = v.replace(Regex("""\s+"""), " ")
        if (v.length !in 2..30) return null
        if (v.any { it == '¥' || it == '￥' }) return null
        if (UI_NOISE.any { v == it || v.startsWith(it) && v.length <= it.length + 2 }) return null
        if (v.count { it.isDigit() } > v.length / 2) return null
        if (v.none { it.isLetter() }) return null
        return v
    }

    private fun normalize(raw: String): String =
        raw.replace('\u00A0', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun round2(value: Double): Double =
        Math.round(value * 100.0) / 100.0
}