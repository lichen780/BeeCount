package com.tntlikely.beecount.payment

/**
 * 支付类 App 的通知解析（微信 / 支付宝 / 云闪付 / 电商 / 外卖等）。
 *
 * 仅处理「已完成的消费支出」，不改动 SMS：退款、收款、转账、提现、还款、
 * 待支付、失败、验证码和营销通知一律不生成候选。通知只是无障碍识屏的补充通道，
 * 解析结果仍会经过同一套去重和原地快记面板确认。
 *
 * 所有识别词表（拒收/成功/营销线索、金额/商户标签、噪声词等）均来自云端 [PaymentRules.notification]，
 * APK 不内置词表；规则未加载时不会解析任何通知。
 */
object PaymentNotificationParser {

    private const val NUM = """([0-9]{1,3}(?:,[0-9]{3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)"""
    private val CURRENCY_AMOUNT = Regex("""(?:[¥￥]|人民币|RMB|CNY)\s*$NUM""")
    private val YUAN_AMOUNT = Regex("""$NUM\s*元""")
    private val MERCHANT_PAY_TO = Regex("""向(.{1,24}?)(?:付款|支付|转账)""")
    private val MERCHANT_AT = Regex("""你在(.{1,24}?)(?:有一笔|消费)""")
    private val EXPENSE_SENTENCE = Regex(
        """一笔[^。;；\n]{0,16}元的支出|支出[：:\s]*[¥￥]?\s*$NUM"""
    )

    private fun labeledRegex(labels: List<String>, amountPattern: Boolean): Regex? {
        val words = labels.filter { it.isNotBlank() }.sortedByDescending { it.length }
        if (words.isEmpty()) return null
        val pattern = words.joinToString("|") { Regex.escape(it) }
        return if (amountPattern) {
            Regex("""(?:$pattern)[：:\s]*(?:人民币|RMB|CNY)?\s*[¥￥]?\s*$NUM""")
        } else {
            Regex("""(?:$pattern)[：:\s]*[¥￥]?\s*$NUM""")
        }
    }

    private fun labeledMerchantRegex(labels: List<String>): Regex? {
        val words = labels.filter { it.isNotBlank() }.sortedByDescending { it.length }
        if (words.isEmpty()) return null
        return Regex("""(?:${words.joinToString("|") { Regex.escape(it) }})[：:]\s*([^，,。;；|\n]{2,30})""")
    }

    private fun tradeNoRegex(labels: List<String>): Regex? {
        val words = labels.filter { it.isNotBlank() }.sortedByDescending { it.length }
        if (words.isEmpty()) return null
        return Regex("""(?:${words.joinToString("|") { Regex.escape(it) }})[：:\s]*([0-9A-Za-z_-]{8,40})""")
    }

    fun parse(
        packageName: String,
        title: String,
        text: String,
        rules: PaymentRules = PaymentRules.EMPTY,
        nowMs: Long = System.currentTimeMillis(),
    ): PaymentCandidate? {
        val app = PaymentWatchApps.find(packageName) ?: return null
        val nr = rules.notification
        if (nr.successCues.isEmpty() && nr.rejectCues.isEmpty()) return null
        val cleanTitle = normalize(title)
        val cleanText = normalize(text)
        val all = listOf(cleanTitle, cleanText).filter { it.isNotBlank() }.joinToString(" ")
        if (all.length < 4) return null
        if (nr.rejectCues.any { all.contains(it) }) return null
        if (rules.rejectMarkers.any { all.contains(it) }) return null
        if (nr.successCues.none { all.contains(it) } && !EXPENSE_SENTENCE.containsMatchIn(all)) return null
        if (isMarketingOnly(all, nr)) return null

        val amount = findAmount(cleanText, nr) ?: findAmount(all, nr) ?: return null
        if (amount < 0.01 || amount > 1_000_000.0) return null
        val merchant = findMerchant(packageName, app.label, all, nr)
        val tradeNo = tradeNoRegex(nr.tradeNoLabels)?.find(all)?.groupValues?.getOrNull(1)
        val original = labeledRegex(nr.originalLabels, amountPattern = false)?.find(all)?.groupValues?.getOrNull(1)
            ?.replace(",", "")?.toDoubleOrNull()?.takeIf { it > amount }
        val discountRaw = labeledRegex(nr.discountLabels, amountPattern = false)?.find(all)?.groupValues?.getOrNull(1)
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
        val finalMerchant = merchant?.takeIf { it.isNotBlank() && it !in nr.genericMerchants }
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

    private fun isMarketingOnly(text: String, rules: PaymentNotificationRules): Boolean {
        if (rules.marketingCues.none { text.contains(it) }) return false
        // 通知标题常直接写「支付成功」，但正文是「最高可得6.6元红包，立即抢」这类营销推送；
        // 只有明确出现「一笔…元的支出」或「支付金额/实付¥…」时才认为正文本身是真实消费提醒。
        if (EXPENSE_SENTENCE.containsMatchIn(text) ||
            labeledRegex(rules.amountLabels, amountPattern = true)?.containsMatchIn(text) == true
        ) return false
        return rules.definitiveSuccessCues.none { text.contains(it) }
    }

    private fun findAmount(text: String, rules: PaymentNotificationRules): Double? {
        labeledRegex(rules.amountLabels, amountPattern = true)?.find(text)?.groupValues?.getOrNull(1)?.let { raw ->
            raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
        }
        // 逐段过滤：余额、优惠、积分、额度等数字不能当付款金额
        val clauses = text.split(Regex("""[，,。;；|\n]""")).map { it.trim() }.filter { it.isNotEmpty() }
        for (clause in clauses) {
            if (rules.noiseAmountWords.any { clause.contains(it) }) continue
            CURRENCY_AMOUNT.find(clause)?.groupValues?.getOrNull(1)?.let { raw ->
                raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
            }
            YUAN_AMOUNT.find(clause)?.groupValues?.getOrNull(1)?.let { raw ->
                raw.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
            }
        }
        // 整段里带「已支付/支出」的句子，去掉噪声词后再兜一次
        val cleaned = rules.noiseAmountWords.fold(text) { acc, w ->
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

    private fun findMerchant(
        packageName: String,
        appLabel: String,
        all: String,
        rules: PaymentNotificationRules,
    ): String? {
        val candidates = listOfNotNull(
            labeledMerchantRegex(rules.merchantLabels)?.find(all)?.groupValues?.getOrNull(1),
            MERCHANT_PAY_TO.find(all)?.groupValues?.getOrNull(1),
            MERCHANT_AT.find(all)?.groupValues?.getOrNull(1),
        )
        for (raw in candidates) {
            val v = cleanMerchant(raw, rules) ?: continue
            if (v !in rules.genericMerchants) return v
        }
        // 电商/外卖/出行 App 的通知常常只写「支付成功」，用平台名兜底商户。
        return when (packageName) {
            "com.tencent.mm", "com.eg.android.AlipayGphone" -> null
            else -> appLabel
        }
    }

    private fun cleanMerchant(raw: String?, rules: PaymentNotificationRules): String? {
        var v = raw?.trim()?.trim('：', ':', '，', ',', '。', '.', ' ', '|') ?: return null
        v = v.replace(Regex("""\s+"""), " ")
        if (v.length !in 2..30) return null
        if (v.any { it == '¥' || it == '￥' }) return null
        if (rules.uiNoise.any { v == it || v.startsWith(it) && v.length <= it.length + 2 }) return null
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
