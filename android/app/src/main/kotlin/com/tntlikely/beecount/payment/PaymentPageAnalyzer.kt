package com.tntlikely.beecount.payment

import java.util.Calendar
import kotlin.math.abs

/**
 * 一笔「付款成功」信号（无障碍页面文字解析结果）。
 *
 * 所有字段都来自当前屏幕上可读到的文字，仅用于预填记账页，最终是否入账由用户点确认决定。
 */
data class PaymentCandidate(
    val packageName: String,
    val appLabel: String,
    val amount: Double,
    val originalAmount: Double? = null,
    val discountAmount: Double? = null,
    val merchant: String?,
    val tradeNo: String?,
    val matchedMarker: String,
    val rawText: String,
    /** 页面明确写出的支付时间；读不到时为 null，由快记面板按识屏时刻兜底。 */
    val occurredAtMs: Long? = null,
)

/**
 * 付款成功页文本分析器（纯 Kotlin，不依赖 Android API，方便写 JVM 单测）。
 *
 * 输入：无障碍节点按屏幕顺序收集到的文本行（已去空、trim）。
 * 输出：识别到的一笔付款信号；识别不了返回 null —— 宁可不弹，也不弹错。
 *
 * 覆盖思路（参考 huayoupu-ledger / smart-record / Biller-Android 的规则）：
 * 1. 必须出现「支付成功 / 付款成功 / 转账成功 …」这类成功标记，且必须是独立短行
 *    （或只跟一个金额），避免聊天长句里出现「支付成功」被误判；
 * 2. 失败 / 待支付 / 收款 / 退款 等页面整体拒绝，只识别「付款支出」；
 * 3. 金额优先取带标签的「实付 / 付款金额 / 支付金额 …」，否则取离成功标记最近的独立金额，
 *    并排除「优惠 / 立减 / 原价 / 积分 / 红包 …」附近的数字；
 * 4. 商户优先取「收款方 / 商户 / 交易对象 …」标签后的内容，其次取金额下方的第一段可信文本；
 * 5. 交易号（交易单号 / 订单号 …）用于去重，读到就带上。
 */
object PaymentPageAnalyzer {

    private const val MIN_AMOUNT = 0.01
    private const val MAX_AMOUNT = 1_000_000.0

    private const val WECHAT_PACKAGE = "com.tencent.mm"
    private const val ALIPAY_PACKAGE = "com.eg.android.AlipayGphone"

    /** 收银台 / 付款中页面的结构词：只缓存，不弹窗。 */
    private val ENTRY_CUES = listOf(
        "正在付款", "付款中", "更改付款方式", "付款方式", "收银台", "确认付款",
        "立即付款", "支付方式", "请选择付款方式", "请输入支付密码", "输入支付密码",
        "待支付", "待付款", "立即支付", "去支付", "确认支付"
    )

    /** 自有账户之间搬家的页面（提现 / 充值零钱 / 零钱通 / 余额宝划转），不能记成消费。 */
    private val INTERNAL_TRANSFER_STRONG = listOf(
        "零钱提现", "提现成功", "提现到账", "提现已到账", "提现受理", "提现单号",
        "提现金额", "提现方式", "提现到银行卡", "提现到账银行卡", "提现服务费",
        "提现记录", "提现进度", "已到账银行卡",
        "零钱充值", "充值到零钱", "充值到余额", "转入零钱通", "转出零钱通",
        "自动转入零钱通", "零钱通转入", "零钱通转出",
        "余额宝转入", "余额宝转出", "转入余额宝", "转出余额宝", "自动转入余额宝",
        "零钱明细"
    )
    private val INTERNAL_TRANSFER_RECEIPT_FIELDS = listOf(
        "到账时间", "支付时间", "交易单号", "订单号", "银行卡", "服务费",
        "零钱", "余额", "明细", "记录", "预计", "手续费"
    )

    private val PAGE_TIME_LABELS = listOf(
        "支付时间", "付款时间", "交易时间", "创建时间", "下单时间", "扣款时间",
        "转账时间", "支付日期", "交易日期", "到账时间"
    )
    private val PAGE_TIME = Regex(
        """(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})日?(?:[ \t\u00A0\u3000]*(\d{1,2}):(\d{2})(?::(\d{2}))?)?"""
    )
    private val UI_NOISE = listOf(
        "请选择", "暂时不用", "加载中", "确认付款", "更改付款方式", "付款方式", "收银台",
        "立即付款", "去支付", "提交订单", "正在付款", "付款中", "支付方式", "选择",
        "返回", "取消", "确定", "添加", "切换", "查看详情", "完成", "关闭", "我知道了",
        "余额", "银行卡", "信用卡", "花呗", "余额宝", "零钱", "添加银行卡", "使用新卡",
        "到店支付", "立减券", "优惠券", "支付成功", "付款成功", "回首页"
    )

    /** 组合规则命中的结果：标记位置、显示名和是否清空商户。 */
    private data class CompositeHit(
        val markerIndex: Int,
        val marker: String,
        val clearMerchant: Boolean,
    )

    /**
     * 成功页主标记和拒绝词等规则全部来自 [PaymentRules]（仅由云端 JSON 热更新，APK 不内置规则词表），
     * 这里只保留金额解析用的通用正则。
     */
    private const val NUM = """([0-9]{1,3}(?:,[0-9]{3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)"""

    private val CURRENCY_AMOUNT = Regex("""[¥￥]\s*$NUM""")
    private val YUAN_AMOUNT = Regex("""$NUM\s*元""")
    private val PLAIN_AMOUNT = Regex("""^-?[0-9]+(?:\.[0-9]{1,2})$""")
    private val STATUS_TIME_LINE = Regex("""^(?:[01]?\d|2[0-3])[:：][0-5]\d$""")
    private val STATUS_SPEED_LINE = Regex("""^\d+(?:[.,]\d+)?\s*(?:B|KB|MB|GB)/s$""", RegexOption.IGNORE_CASE)
    private val STATUS_PERCENT_LINE = Regex("""^\d{1,3}%$""")
    private val SIGNED_DISCOUNT_AMOUNT =
        Regex("""(?<![0-9A-Za-z])(?:[-−－]\s*[¥￥]?\s*|[¥￥]\s*[-−－]\s*)$NUM""")

    private fun labeledAmountRegex(rules: PaymentRules): Regex? {
        val labels = rules.allAmountLabels
        if (labels.isEmpty()) return null
        val pattern = labels.joinToString("|") { Regex.escape(it) }
        return Regex("""($pattern)\s*[:：]?\s*[¥￥]?\s*$NUM""")
    }

    private fun labelAmountRegex(labels: List<String>): Regex? {
        val words = labels.filter { it.isNotBlank() }.sortedByDescending { it.length }
        if (words.isEmpty()) return null
        val pattern = words.joinToString("|") { Regex.escape(it) }
        return Regex("""(?:$pattern)\s*[:：]?\s*(?:[¥￥]\s*[-−－]?\s*|[-−－]\s*[¥￥]?\s*)?$NUM""")
    }

    private fun noiseAmountRegex(rules: PaymentRules): Regex? {
        val words = rules.noiseAmountWords
        if (words.isEmpty()) return null
        return Regex(words.joinToString("|") { Regex.escape(it) })
    }

    private fun merchantLabelsRegex(rules: PaymentRules, loose: Boolean): Regex? {
        val labels = rules.merchantLabels.filter { it.isNotBlank() }.sortedByDescending { it.length }
        if (labels.isEmpty()) return null
        val alternation = labels.joinToString("|") { Regex.escape(it) }
        return if (loose) {
            // OCR 常把标签和值识别成同一行、中间只有空格（如「商品 美滋滋烤肉拌饭」）。
            Regex("""^(?:$alternation)\s*[:：]?\s+(.{2,30})$""")
        } else {
            Regex("""(?:$alternation)\s*[:：]\s*(.+)""")
        }
    }

    private fun tradeNoRegex(rules: PaymentRules): Regex? {
        val labels = rules.tradeNoLabels.filter { it.isNotBlank() }.sortedByDescending { it.length }
        if (labels.isEmpty()) return null
        val alternation = labels.joinToString("|") { Regex.escape(it) }
        return Regex("""(?:$alternation)\s*[:：]?\s*([0-9A-Za-z_-]{8,40})""")
    }

    private val MERCHANT_TO_PATTERN = Regex("""向(.{1,20}?)(?:付款|转账|支付)""")
    private val MERCHANT_TRANSFER_PATTERN = Regex("""(?:转账给|付款给)(.{1,12})""")
    private val MERCHANT_PRICE_SUFFIX = Regex("""^(.{2,40}?)\s*[¥￥]\s*[0-9]""")
    private val TRADE_NO_VALUE = Regex("""^[0-9A-Za-z_-]{8,40}$""")

    private val WHITESPACE = Regex("""\s+""")

    private data class AmountHit(
        val index: Int,
        val value: Double,
        val strongLabel: Boolean,
        val fromLabel: Boolean,
        val standalone: Boolean = false,
        val negative: Boolean = false,
    )

    fun analyze(
        packageName: String,
        rawLines: List<String>,
        rules: PaymentRules = PaymentRules.EMPTY,
        pending: PaymentPending? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): PaymentCandidate? {
        val app = PaymentWatchApps.find(packageName) ?: return null
        val lines = normalize(rawLines)
        if (lines.size < 2) return null
        if (lines.any { line -> rules.rejectMarkers.any { line.contains(it) } }) return null
        // 零钱提现 / 零钱充值 / 零钱通、余额宝划转只是钱在自有账户间搬家，跳过自动弹窗。
        if (isInternalTransferPage(packageName, lines)) return null
        // 账单详情页的支付时间会随候选一起返回：是否属于历史账单/已记账，交给数据库查重与弹窗决策层。
        val pageTimeMs = findPageTimeMs(lines, nowMs)

        var markerIndex = -1
        var marker: String? = null
        val composite = findCompositeMarker(packageName, lines, rules)
        if (composite != null) {
            markerIndex = composite.markerIndex
            marker = composite.marker
        }
        if (markerIndex < 0) {
            for (i in lines.indices) {
                val m = matchSuccessMarker(lines[i], rules) ?: continue
                markerIndex = i
                marker = m
                break
            }
        }
        if (markerIndex < 0 || marker == null) return null

        val amountHit = findAmount(lines, markerIndex, rules)
        // 结果页只有「支付成功」没有金额时，用 2 分钟内同包名收银台页缓存的金额/商户补全。
        val freshPending = if (pending != null && pending.packageName == packageName) {
            val age = nowMs - pending.at
            if (age in 0..PaymentPendingCache.TTL_MS) pending else null
        } else null
        val usablePending = when {
            freshPending == null -> null
            amountHit != null && abs(freshPending.amount - amountHit.value) > 0.005 -> null
            else -> freshPending
        }
        val paidAmount = amountHit?.value ?: usablePending?.amount ?: return null
        val amountIndex = amountHit?.index ?: markerIndex
        val discountInfo = findDiscount(lines, paidAmount, rules)
        // 组合规则可声明 clearMerchant（例如滴滴页面只有地图/按钮噪声，备注只保留 App 名）。
        val merchant = if (composite?.clearMerchant == true) {
            null
        } else {
            findMerchant(lines, amountIndex, markerIndex, rules)
                ?: usablePending?.merchant
        }
        val tradeNo = tradeNoRegex(rules)?.find(lines.joinToString("\n"))?.groupValues?.getOrNull(1)
            ?: findTradeNoOnNextLine(lines, rules)

        return PaymentCandidate(
            packageName = packageName,
            appLabel = app.label,
            amount = paidAmount,
            originalAmount = discountInfo?.first,
            discountAmount = discountInfo?.second,
            merchant = merchant,
            tradeNo = tradeNo,
            matchedMarker = marker,
            rawText = lines.joinToString(" | ").take(600),
            occurredAtMs = pageTimeMs,
        )
    }

    /**
     * 没命中时给调试日志一句原因（命中时返回可命中的摘要）。
     * 只读，不改变 [analyze] 的输出。
     */
    fun diagnose(
        packageName: String,
        rawLines: List<String>,
        rules: PaymentRules = PaymentRules.EMPTY,
    ): String {
        if (PaymentWatchApps.find(packageName) == null) return "不在监听应用列表"
        if (rules.version <= 0 || (rules.successMarkers.isEmpty() && rules.compositeRules.isEmpty())) {
            return "云端识别规则尚未加载，请联网后在设置页点「保存地址并更新」"
        }
        val lines = normalize(rawLines)
        if (lines.size < 2) return "文字行数不足 2 行"
        for (line in lines) {
            val hit = rules.rejectMarkers.firstOrNull { line.contains(it) }
            if (hit != null) return "命中拒绝词「$hit」"
        }
        if (isInternalTransferPage(packageName, lines)) {
            return "微信/支付宝内的提现、零钱充值或零钱通/余额宝划转，跳过自动记账"
        }
        var markerIndex = -1
        var marker: String? = null
        val composite = findCompositeMarker(packageName, lines, rules)
        if (composite != null) {
            markerIndex = composite.markerIndex
            marker = composite.marker
        }
        if (markerIndex < 0) {
            for (i in lines.indices) {
                val m = matchSuccessMarker(lines[i], rules) ?: continue
                markerIndex = i
                marker = m
                break
            }
        }
        if (markerIndex < 0 || marker == null) {
            // 组合规则只命中了一部分时给出明确诊断，便于云端调规则
            for (rule in rules.compositeRules) {
                if (!rule.packageName.isNullOrBlank() && rule.packageName != packageName) continue
                val hits = rule.allOf.map { kw -> kw to lines.any { it.contains(kw) } }
                if (hits.any { it.second } && hits.any { !it.second }) {
                    val detail = hits.joinToString("，") { (kw, yes) -> "$kw=${if (yes) "有" else "无"}" }
                    return "组合规则「${rule.marker}」需同时出现：${rule.allOf.joinToString(" + ")}（当前：$detail）"
                }
            }
            val loose = rules.successMarkers.firstOrNull { m -> lines.any { it.contains(m) } }
            return if (loose != null) {
                "出现「$loose」但所在行不是独立短行（长句被忽略）"
            } else {
                "没有出现「支付成功/付款成功」等成功标记"
            }
        }
        val amount = findAmount(lines, markerIndex, rules)
            ?: return "有成功标记「$marker」但没找到可用金额（可能被优惠/积分等噪声词过滤）"
        val discount = findDiscount(lines, amount.value, rules)
        return if (discount != null) {
            "可命中：标记「$marker」 实付=${amount.value} 原价=${discount.first} 优惠=${discount.second}"
        } else {
            "可命中：标记「$marker」 金额=${amount.value}"
        }
    }

    private fun normalize(rawLines: List<String>): List<String> {
        val out = ArrayList<String>(rawLines.size)
        for (raw in rawLines) {
            val s = raw.replace('\u00A0', ' ').replace(WHITESPACE, " ").trim()
            if (s.isEmpty()) continue
            // 相邻重复节点（text 与 contentDescription 相同、父子容器重复）只保留一个
            if (out.isNotEmpty() && out.last() == s) continue
            out.add(s)
        }
        return out
    }

    /**
     * 云端可配置的组合规则：所有 allOf 关键词同时出现才算命中。
     * 例如滴滴出行「行程已结束 + 费用明细」，避免行程中途页或仅有价格明细时误弹。
     */
    private fun findCompositeMarker(
        packageName: String,
        lines: List<String>,
        rules: PaymentRules,
    ): CompositeHit? {
        for (rule in rules.compositeRules) {
            if (!rule.packageName.isNullOrBlank() && rule.packageName != packageName) continue
            if (rule.allOf.isEmpty()) continue
            if (rule.allOf.any { kw -> lines.none { it.contains(kw) } }) continue
            val anchor = rule.anchor?.takeIf { it.isNotBlank() } ?: rule.allOf.first()
            val anchorIndex = lines.indexOfFirst { it.contains(anchor) }.coerceAtLeast(0)
            return CompositeHit(anchorIndex, rule.marker, rule.clearMerchant)
        }
        return null
    }

    /**
     * 判断一行是不是成功页标记。
     * 允许的形态：`支付成功`、`支付成功：`、`支付成功 ¥23.50`、`付款成功 23.50元`。
     * 其余包含「支付成功」的长句一律不算（聊天消息、推文、客服话术都会命中）。
     */
    private fun matchSuccessMarker(line: String, rules: PaymentRules): String? {
        if (line.length > 24) return null
        var compact = line.replace(WHITESPACE, "")
        // OCR 合并左右两列：剥掉「当前状态 / 交易状态 …」这类状态标签后再按独立短行判断
        for (prefix in rules.ocrStatusPrefixes) {
            if (!compact.startsWith(prefix)) continue
            val after = compact.removePrefix(prefix)
                .trimStart('：', ':', '，', ',', '。', '.', '!', '！', ' ')
            if (rules.successMarkers.any { m -> after == m || after.startsWith(m) }) {
                compact = after
                break
            }
        }
        for (m in rules.successMarkers) {
            if (compact == m) return m
            if (!compact.startsWith(m)) continue
            val rest = compact.removePrefix(m).trimStart('：', ':', '，', ',', '。', '.', '!', '！')
            if (rest.isEmpty()) return m
            if (rest.length <= 14 &&
                (CURRENCY_AMOUNT.matches(rest) || YUAN_AMOUNT.matches(rest) || PLAIN_AMOUNT.matches(rest))
            ) {
                return m
            }
        }
        return null
    }

    private fun findAmount(lines: List<String>, markerIndex: Int, rules: PaymentRules): AmountHit? {
        val labeled = ArrayList<AmountHit>()
        val loose = ArrayList<AmountHit>()
        val labeledAmount = labeledAmountRegex(rules)
        val noiseAmount = noiseAmountRegex(rules)

        lines.forEachIndexed { i, rawLine ->
            val line = rawLine.trim()
            if (line.length > 40) return@forEachIndexed
            // 状态栏噪声（时间、网速、电量百分比）即使出现在 OCR 文本里也不参与金额候选。
            if (STATUS_TIME_LINE.matches(line) || STATUS_SPEED_LINE.matches(line) ||
                STATUS_PERCENT_LINE.matches(line)
            ) return@forEachIndexed
            val signedLine = line.startsWith("-") || line.startsWith("−") || line.startsWith("－")
            // OCR 把「订单金额」和右侧数值拆成两行时，把下一行归到该标签，避免 5.00 被当成独立实付金额。
            val previousLabel = if (i > 0) lines[i - 1].trim().trimEnd('：', ':') else null
            if (previousLabel != null && previousLabel in rules.allAmountLabels) {
                val prevCleaned = line.replace("−", "-").replace("－", "-")
                    .replace(" ", "").replace(",", "")
                val prevAmount = CURRENCY_AMOUNT.matchEntire(line)?.groupValues?.getOrNull(1)
                    ?: YUAN_AMOUNT.matchEntire(line)?.groupValues?.getOrNull(1)
                    ?: if (PLAIN_AMOUNT.matches(prevCleaned)) {
                        prevCleaned.removePrefix("-")
                    } else {
                        null
                    }
                val v = prevAmount?.let(::parseAmount)
                if (v != null) {
                    labeled.add(
                        AmountHit(
                            index = i,
                            value = v,
                            strongLabel = previousLabel in rules.strongAmountLabels,
                            fromLabel = true,
                            standalone = true,
                        )
                    )
                    return@forEachIndexed
                }
            }
            val noiseMatch = noiseAmount?.find(line)
            if (noiseMatch != null) {
                // OCR 常把实付和优惠合在同一行，例如「¥10.10 优惠-¥0.10 费用明细 >」。
                // 只接受位于噪声词之前的独立金额，例如行首的 ¥10.10；「已优惠 ¥2.00」仍会被丢弃。
                val prefix = line.substring(0, noiseMatch.range.first).trim()
                val prefixAmount = CURRENCY_AMOUNT.matchEntire(prefix)?.groupValues?.getOrNull(1)
                    ?: YUAN_AMOUNT.matchEntire(prefix)?.groupValues?.getOrNull(1)
                    ?: PLAIN_AMOUNT.matchEntire(prefix)?.value?.removePrefix("-")
                val v = prefixAmount?.let(::parseAmount)
                if (v != null) {
                    loose.add(AmountHit(index = i, value = v, strongLabel = false, fromLabel = false))
                }
                return@forEachIndexed
            }

            val labeledMatch = labeledAmount?.find(line)
            if (labeledMatch != null) {
                val v = parseAmount(labeledMatch.groupValues[2]) ?: return@forEachIndexed
                labeled.add(
                    AmountHit(
                        index = i,
                        value = v,
                        strongLabel = labeledMatch.groupValues[1] in rules.strongAmountLabels,
                        fromLabel = true,
                    )
                )
                return@forEachIndexed
            }

            val cleaned = line.replace("−", "-").replace("－", "-")
                .replace(" ", "").replace(",", "")
            val currencyWhole = CURRENCY_AMOUNT.matchEntire(line)?.groupValues?.getOrNull(1)
            val yuanWhole = YUAN_AMOUNT.matchEntire(line)?.groupValues?.getOrNull(1)
            // 无货币符号/无标签的纯整数很可能是状态栏电量、时间或数量，必须有小数点才当金额。
            val plainWhole = if (PLAIN_AMOUNT.matches(cleaned) && cleaned.contains('.')) {
                cleaned.removePrefix("-")
            } else {
                null
            }
            val numeric: String? = currencyWhole ?: yuanWhole ?: plainWhole
                ?: when {
                    CURRENCY_AMOUNT.containsMatchIn(line) ->
                        CURRENCY_AMOUNT.find(line)?.groupValues?.getOrNull(1)
                    YUAN_AMOUNT.containsMatchIn(line) ->
                        YUAN_AMOUNT.find(line)?.groupValues?.getOrNull(1)
                    else -> null
                }
            val v = numeric?.let(::parseAmount) ?: return@forEachIndexed
            val standalone = currencyWhole != null || yuanWhole != null || plainWhole != null
            loose.add(
                AmountHit(
                    index = i,
                    value = v,
                    strongLabel = i == markerIndex,
                    fromLabel = false,
                    standalone = standalone,
                    negative = signedLine,
                )
            )
        }

        // 1) 强标签（实付 / 付款金额 / 支付金额…）最可信，优先取离成功标记最近的。
        val strongLabeled = labeled.filter { it.strongLabel }
        if (strongLabeled.isNotEmpty()) {
            return strongLabeled.minByOrNull { distance(it.index, markerIndex) }
        }
        // 2) 独立金额节点优先于「订单金额 / 应付金额」这类弱标签：
        //    账单详情页顶部常是「-3.44」，下方「订单金额 5.00」只是优惠前原价。
        if (loose.isNotEmpty()) {
            val positiveStandalone = loose.filter { it.standalone && !it.negative }
            if (positiveStandalone.isNotEmpty()) {
                return positiveStandalone.minWithOrNull(
                    compareBy<AmountHit> { distance(it.index, markerIndex) }
                        .thenBy { if (it.index >= markerIndex) 0 else 1 }
                        .thenBy { it.index }
                )
            }
            val standalone = loose.filter { it.standalone }
            if (standalone.isNotEmpty()) {
                return standalone.minWithOrNull(
                    compareBy<AmountHit> { distance(it.index, markerIndex) }
                        .thenBy { if (it.index >= markerIndex) 0 else 1 }
                        .thenBy { it.index }
                )
            }
            if (labeled.isEmpty()) {
                return loose.minWithOrNull(
                    compareBy<AmountHit> { if (it.standalone) 0 else 1 }
                        .thenBy { distance(it.index, markerIndex) }
                        .thenBy { if (it.index >= markerIndex) 0 else 1 }
                        .thenBy { it.index }
                )
            }
        }
        if (labeled.isNotEmpty()) {
            // 3) 只有弱标签（订单金额 / 合计 / 总计）时兜底。
            return labeled.minWithOrNull(
                compareBy<AmountHit> { distance(it.index, markerIndex) }
                    .thenBy { it.index }
            )
        }
        return null
    }

    /**
     * 从页面文字提取原价与优惠：
     * - 原价：「原价 ¥2.90」、商户名后的「¥2.90」或任意大于实付的货币金额；
     * - 优惠：「-¥0.63」「优惠 -0.63」「立减券 ¥0.63」等；
     * - 两者只有其一也能反推另一个（原价 = 实付 + 优惠 / 优惠 = 原价 - 实付）。
     * 返回 Pair(原价, 优惠)；没有优惠信息时返回 null。
     */
    private fun findDiscount(lines: List<String>, paid: Double, rules: PaymentRules): Pair<Double, Double>? {
        val originalRegex = labelAmountRegex(rules.originalLabels)
        val discountRegex = labelAmountRegex(
            rules.discountLabels.ifEmpty { rules.noiseAmountWords }
        )
        var labeledOriginal: Double? = null
        var largerAmount: Double? = null
        val discountCandidates = ArrayList<Double>()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.length > 48) continue

            if (originalRegex != null) {
                originalRegex.find(line)?.groupValues?.getOrNull(1)?.let(::parseAmount)?.let { v ->
                    if (v > paid && v <= paid * 20) {
                        if (labeledOriginal == null || v < labeledOriginal!!) labeledOriginal = v
                    }
                }
            }

            if (discountRegex != null) {
                discountRegex.find(line)?.groupValues?.getOrNull(1)?.let(::parseAmount)?.let { v ->
                    if (v > 0 && v < paid) discountCandidates.add(v)
                }
            }

            SIGNED_DISCOUNT_AMOUNT.find(line)?.groupValues?.getOrNull(1)?.let(::parseAmount)?.let { v ->
                if (v > 0 && v < paid) discountCandidates.add(v)
            }

            val currency = CURRENCY_AMOUNT.find(line)?.groupValues?.getOrNull(1)
                ?: YUAN_AMOUNT.find(line)?.groupValues?.getOrNull(1)
            val v = currency?.let(::parseAmount)
            if (v != null && v > paid && v <= paid * 20) {
                if (largerAmount == null || v < largerAmount!!) largerAmount = v
            }
        }

        val original = labeledOriginal ?: largerAmount
        // 页面里常有「下一单立减2元」等广告：已知原价时取最接近「原价-实付」的候选；
        // 未知原价时取最小候选，避免把广告里的大额满减当成这笔优惠。
        val discount = when {
            discountCandidates.isEmpty() -> null
            original != null && original > paid ->
                discountCandidates.minByOrNull { kotlin.math.abs(it - (original - paid)) }
            else -> discountCandidates.minOrNull()
        }
        if (discount != null && discount > 0 && discount < paid) {
            val orig = if (original != null && original > paid) original else round2(paid + discount)
            val diff = round2(orig - paid)
            if (diff > 0) return orig to diff
        }
        if (original != null && original > paid) {
            val diff = round2(original - paid)
            if (diff > 0) return original to diff
        }
        return null
    }

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0

    /** 微信/支付宝里的提现、零钱充值、零钱通、余额宝划转只跳过自动弹窗，不影响其它 App 的充值消费。 */
    private fun isInternalTransferPage(packageName: String, lines: List<String>): Boolean {
        if (packageName != WECHAT_PACKAGE && packageName != ALIPAY_PACKAGE) return false
        val compact = lines.joinToString("").filterNot { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
        if (compact.isBlank()) return false
        if (INTERNAL_TRANSFER_STRONG.any { compact.contains(it) }) return true
        return "提现" in compact && INTERNAL_TRANSFER_RECEIPT_FIELDS.any { compact.contains(it) }
    }

    /**
     * 读取页面上的支付时间。只认带「支付时间 / 交易时间…」标签的日期，
     * 避免把广告里的活动日期、门票有效期当成交易时间。
     */
    private fun findPageTimeMs(lines: List<String>, nowMs: Long): Long? {
        for (i in lines.indices) {
            val line = lines[i]
            if (PAGE_TIME_LABELS.none { line.contains(it) }) continue
            val candidate = PAGE_TIME.find(line)?.takeIf { match ->
                val raw = match.value
                val labelPos = PAGE_TIME_LABELS.maxOfOrNull { label ->
                    val idx = line.indexOf(label)
                    if (idx >= 0) idx + label.length else -1
                } ?: -1
                val datePos = line.indexOf(raw)
                labelPos >= 0 && datePos >= labelPos - 2
            } ?: nextContentLine(lines, i)?.let { next ->
                // 标签独占一行时，日期通常在紧邻的下一行
                PAGE_TIME.find(next)
            } ?: continue
            parsePageTime(candidate)?.let { t ->
                if (t <= nowMs + 10 * 60_000L) return t
            }
        }
        return null
    }

    private fun parsePageTime(match: MatchResult): Long? {
        return try {
            val year = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val day = match.groupValues[3].toInt()
            val hour = match.groupValues[4].toIntOrNull() ?: 0
            val minute = match.groupValues[5].toIntOrNull() ?: 0
            val second = match.groupValues[6].toIntOrNull() ?: 0
            if (year !in 2000..2100 || month !in 1..12 || day !in 1..31 ||
                hour !in 0..23 || minute !in 0..59 || second !in 0..59
            ) return null
            val cal = Calendar.getInstance().apply {
                set(year, month - 1, day, hour, minute, second)
                set(Calendar.MILLISECOND, 0)
                isLenient = false
            }
            cal.timeInMillis
        } catch (_: Exception) {
            null
        }
    }

    fun isBeforeToday(timeMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        val dayStart = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return timeMs < dayStart
    }

    /**
     * 从收银台 / 付款中页面提取「这一单是谁、多少钱」，只用于缓存，不直接记账。
     * 返回 null 表示当前不是收银台页，或者信息不完整。
     */
    fun sniffPending(
        packageName: String,
        rawLines: List<String>,
        rules: PaymentRules = PaymentRules.EMPTY,
        nowMs: Long = System.currentTimeMillis(),
    ): PaymentPending? {
        val app = PaymentWatchApps.find(packageName) ?: return null
        val lines = normalize(rawLines)
        if (lines.size < 2) return null
        val flat = lines.joinToString(" ")
        if (rules.successMarkers.any { flat.contains(it) }) return null
        if (rules.rejectMarkers.any { flat.contains(it) }) return null
        if (isInternalTransferPage(packageName, lines)) return null
        if (lines.any { line -> rules.compositeRules.any { rule -> rule.allOf.isNotEmpty() && rule.allOf.all { line.contains(it) } } }) return null
        if (ENTRY_CUES.none { flat.contains(it) }) return null

        val amountHit = findAmount(lines, 0, rules) ?: return null
        if (amountHit.value < MIN_AMOUNT || amountHit.value > MAX_AMOUNT) return null
        // 收银台页的商户名通常在金额正上方（「零食有鸣 / ¥6.88」），优先向上取；
        // 下方按钮文案（立即付款/确认支付/零钱）不能当商户。
        var upMerchant: String? = null
        val from = (amountHit.index - 1).coerceAtLeast(0)
        val to = (amountHit.index - 3).coerceAtLeast(0)
        for (i in from downTo to) {
            if (i >= lines.size) continue
            val raw = lines[i]
            if (raw.any { it.isDigit() }) continue
            if (rules.successMarkers.any { raw.contains(it) }) continue
            val candidate = cleanMerchant(raw, rules) ?: continue
            if (isUiNoise(candidate) || candidate.contains(app.label)) continue
            upMerchant = candidate
            break
        }
        val merchant = upMerchant
            ?: findMerchant(lines, amountHit.index, 0, rules)
                ?.takeIf { !isUiNoise(it) && !it.contains(app.label) }
        val method = findLabeledValue(lines, listOf("付款方式", "支付方式", "扣款方式"))
        if (merchant == null && method == null) return null
        return PaymentPending(
            packageName = packageName,
            amount = amountHit.value,
            merchant = merchant,
            paymentMethod = method,
            at = nowMs,
        )
    }

    private fun isUiNoise(value: String): Boolean {
        val t = value.trim()
        if (t.length <= 1) return true
        return UI_NOISE.any { cue -> t == cue || (t.startsWith(cue) && t.length <= cue.length + 2) }
    }

    private fun findLabeledValue(lines: List<String>, labels: List<String>): String? {
        for (i in lines.indices) {
            val line = lines[i].trim()
            for (label in labels) {
                if (line == label) {
                    val next = nextContentLine(lines, i)?.trim()
                    if (next != null && next.length <= 20 && !next.any { it.isDigit() }) return next
                } else if (line.startsWith("$label：") || line.startsWith("$label:")) {
                    val value = line.substringAfter(label).trimStart('：', ':', ' ')
                    if (value.isNotEmpty() && value.length <= 20) return value
                }
            }
        }
        return null
    }

    private fun distance(index: Int, markerIndex: Int): Int =
        if (index >= markerIndex) (index - markerIndex) * 2 else (markerIndex - index) * 2 + 1

    private fun parseAmount(raw: String): Double? {
        val v = raw.replace(",", "").toDoubleOrNull() ?: return null
        if (v < MIN_AMOUNT || v > MAX_AMOUNT) return null
        return v
    }

    private fun findMerchant(
        lines: List<String>,
        amountIndex: Int,
        markerIndex: Int,
        rules: PaymentRules,
    ): String? {
        // 1) 「收款方：XX」这类带冒号的同行写法
        val inlineRegex = merchantLabelsRegex(rules, loose = false)
        if (inlineRegex != null) {
            for (line in lines) {
                val m = inlineRegex.find(line) ?: continue
                cleanMerchant(m.groupValues[1], rules)?.let { return it }
            }
            // 1.5) OCR 合并成一行、标签和值之间只有空格：「商品 美滋滋烤肉拌饭」
            val looseRegex = merchantLabelsRegex(rules, loose = true)
            if (looseRegex != null) {
                for (line in lines) {
                    val m = looseRegex.find(line.trim()) ?: continue
                    cleanMerchant(m.groupValues[1], rules)?.let { return it }
                }
            }
        }
        // 2) 「收款方」标签占一行，商户名在下一行
        for (i in lines.indices) {
            val label = lines[i].trim().trimEnd('：', ':')
            if (label !in rules.merchantLabels) continue
            val next = nextContentLine(lines, i) ?: continue
            cleanMerchant(next, rules)?.let { return it }
        }
        // 3) 「向XX付款 / 向XX转账」「转账给XX」（按行匹配，避免把下一行按钮文案拼进来）
        for (line in lines) {
            MERCHANT_TO_PATTERN.find(line)?.groupValues?.getOrNull(1)?.let { raw ->
                cleanMerchant(raw, rules)?.let { return it }
            }
            MERCHANT_TRANSFER_PATTERN.find(line)?.groupValues?.getOrNull(1)?.let { raw ->
                cleanMerchant(raw, rules)?.let { return it }
            }
        }
        // 3.5) OCR 把左侧商户名和右侧原价排在同一行：「零食有鸣（xx店） ¥5.00」
        for (line in lines) {
            val m = MERCHANT_PRICE_SUFFIX.find(line.trim()) ?: continue
            cleanMerchant(m.groupValues[1], rules)?.let { return it }
        }
        // 4) 兜底：金额下方（再不行标记下方）的第一段可信文本，跳过带数字的奖励/能量等行；
        //    优先带「店/公司/超市…」等商户特征的名称，避免把「获得森林能量」当成商户。
        var fallbackBest: String? = null
        var fallbackScore = -1
        for (anchor in intArrayOf(amountIndex, markerIndex)) {
            var checked = 0
            for (i in anchor + 1 until lines.size) {
                if (checked >= 6) break
                checked++
                val raw = lines[i]
                if (raw.any { it.isDigit() }) continue
                val candidate = cleanMerchant(raw, rules) ?: continue
                if (isUiNoise(candidate)) continue
                val score = merchantNameScore(candidate)
                if (score >= 3) return candidate
                if (score > fallbackScore) {
                    fallbackBest = candidate
                    fallbackScore = score
                }
            }
            if (fallbackBest != null) break
        }
        // 4.5) 金额正上方也可能是商户名（如微信「支付成功 / 董生 / ¥6.00」）。
        // 只在金额下方没有候选时向上找 1~3 行，并跳过成功标记行。
        if (fallbackBest == null) {
            val from = (amountIndex - 1).coerceAtLeast(0)
            val to = (amountIndex - 3).coerceAtLeast(0)
            for (i in from downTo to) {
                if (i >= lines.size) continue
                val raw = lines[i]
                if (raw.any { it.isDigit() }) continue
                if (rules.successMarkers.any { raw.contains(it) }) continue
                val candidate = cleanMerchant(raw, rules) ?: continue
                if (isUiNoise(candidate)) continue
                return candidate
            }
        }
        return fallbackBest
    }

    private fun merchantNameScore(name: String): Int {
        var score = if (name.length >= 4) 1 else 0
        val strong = listOf("店", "公司", "超市", "商场", "餐厅", "饭店", "餐饮", "药房", "药店", "医院", "学校", "银行", "营业厅")
        if (strong.any { name.contains(it) }) score += 3
        return score
    }

    /** OCR 把「交易单号」和号码识别成两行时，从标签的下一行取号码。 */
    private fun findTradeNoOnNextLine(lines: List<String>, rules: PaymentRules): String? {
        for (i in lines.indices) {
            val label = lines[i].trim().trimEnd('：', ':')
            if (label !in rules.tradeNoLabels) continue
            val next = lines.getOrNull(i + 1)?.trim() ?: continue
            if (TRADE_NO_VALUE.matches(next)) return next
        }
        return null
    }

    private fun nextContentLine(lines: List<String>, from: Int): String? {
        for (i in from + 1 until lines.size) {
            val v = lines[i].trim()
            if (v.isEmpty()) continue
            return v
        }
        return null
    }

    private fun cleanMerchant(raw: String?, rules: PaymentRules): String? {
        var v = raw?.trim()?.trim('：', ':', '，', ',', '。', '.', ' ', '|', '\n') ?: return null
        v = v.replace(WHITESPACE, " ")
        if (v.length < 2 || v.length > 30) return null
        if (v in rules.merchantBlacklist) return null
        if (v.any { it == '¥' || it == '￥' }) return null
        if (rules.merchantBadSubstrings.any { v.contains(it) }) return null
        if (v.any { it.isDigit() } && v.count { it.isDigit() } > v.length / 2) return null
        if (v.none { it.isLetter() }) return null
        return v
    }
}