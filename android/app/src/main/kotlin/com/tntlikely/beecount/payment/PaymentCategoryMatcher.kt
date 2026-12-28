package com.tntlikely.beecount.payment

import java.util.Calendar
import java.util.Locale

/**
 * 付款页自动分类匹配（纯 Kotlin，不依赖 Android API，方便写 JVM 单测）。
 *
 * 词表全部来自云端 [PaymentRules.categoryRules]，APK 不内置任何分类关键词。
 * 匹配顺序：App 名称 / 包名 / 商户名 / 页面原始文字（OCR 或无障碍节点）中命中关键词，
 * 取得分最高的规则，再映射到 BeeCount 已存在的同名分类（忽略大小写、空格和标点）。
 * 当基础分类是“餐饮”时，再按云端 [PaymentRules.timeCategoryRules] 和交易时间细分到
 * 早餐/午餐/晚餐/夜宵等二级分类。
 */
object PaymentCategoryMatcher {

    data class Match(
        val categoryId: Long,
        val categoryName: String,
        val rule: PaymentCategoryRule,
        val keyword: String,
        val timeRule: PaymentTimeCategoryRule? = null,
    )

    fun match(
        categories: List<QuickCategory>,
        candidate: PaymentCandidate,
        rules: PaymentRules,
        kind: String = "expense",
    ): Match? = match(
        categories = categories,
        packageName = candidate.packageName,
        appLabel = candidate.appLabel,
        merchant = candidate.merchant,
        rawText = candidate.rawText,
        rules = rules,
        kind = kind,
    )

    fun match(
        categories: List<QuickCategory>,
        packageName: String,
        appLabel: String,
        merchant: String?,
        rawText: String,
        rules: PaymentRules,
        kind: String = "expense",
    ): Match? {
        if (categories.isEmpty() || rules.categoryRules.isEmpty()) return null

        val appText = normalizeText("$appLabel $packageName")
        val merchantText = normalizeText(merchant.orEmpty())
        val fullText = normalizeText("$appLabel $packageName ${merchant.orEmpty()} $rawText")

        var bestRule: PaymentCategoryRule? = null
        var bestKeyword = ""
        var bestScore = 0

        for (rule in rules.categoryRules) {
            if (rule.kind != kind || rule.keywords.isEmpty()) continue
            val excludes = rule.excludeKeywords
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
            if (excludes.any { fullText.contains(it) }) continue

            var ruleKeyword = ""
            var ruleScore = 0
            for (rawKeyword in rule.keywords) {
                val keyword = rawKeyword.trim().lowercase(Locale.ROOT)
                if (keyword.isEmpty() || !fullText.contains(keyword)) continue

                // 关键词越长越具体；App 名/商户名里的命中比页面正文更可信。
                var score = keyword.length * 100
                if (appText.contains(keyword)) score += 40
                if (merchantText.contains(keyword)) score += 30

                var index = fullText.indexOf(keyword)
                var count = 0
                while (index >= 0 && count < 3) {
                    count++
                    index = fullText.indexOf(keyword, index + keyword.length)
                }
                score += count * 5

                if (score > ruleScore || (score == ruleScore && keyword.length > ruleKeyword.length)) {
                    ruleScore = score
                    ruleKeyword = keyword
                }
            }
            if (ruleKeyword.isEmpty()) continue
            if (ruleScore > bestScore) {
                bestScore = ruleScore
                bestRule = rule
                bestKeyword = ruleKeyword
            }
        }

        val rule = bestRule ?: return null
        val category = resolveCategory(categories, rule) ?: return null
        return Match(
            categoryId = category.id,
            categoryName = category.name,
            rule = rule,
            keyword = bestKeyword,
        )
    }

    /**
     * 基础分类命中后，如果云端配置了 [PaymentRules.timeCategoryRules]（如“餐饮”按时段细分），
     * 再根据交易时间（页面解析到的付款时间，否则为识别时刻）选择对应的子分类。
     * 找不到对应子分类时保留基础分类，不会强行改成其他大类。
     */
    fun refineByTime(
        categories: List<QuickCategory>,
        base: Match,
        happenedAtMs: Long,
        rules: PaymentRules,
        kind: String = "expense",
    ): Match {
        if (rules.timeCategoryRules.isEmpty()) return base
        val baseRuleCategory = normalizeName(base.rule.category)
        val baseCategoryName = normalizeName(base.categoryName)
        val calendar = Calendar.getInstance().apply { timeInMillis = happenedAtMs }
        val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)

        for (timeRule in rules.timeCategoryRules) {
            if (timeRule.kind != kind) continue
            val targetBase = normalizeName(timeRule.whenCategory)
            if (targetBase.isEmpty()) continue
            if (targetBase != baseRuleCategory && targetBase != baseCategoryName) continue

            val start = parseClock(timeRule.start) ?: continue
            val end = parseClock(timeRule.end) ?: continue
            if (!minuteInRange(minuteOfDay, start, end)) continue

            val child = resolveTimeCategory(categories, base.categoryId, timeRule, kind) ?: continue
            return base.copy(
                categoryId = child.id,
                categoryName = child.name,
                timeRule = timeRule,
            )
        }
        return base
    }

    private fun resolveTimeCategory(
        categories: List<QuickCategory>,
        parentId: Long,
        rule: PaymentTimeCategoryRule,
        kind: String,
    ): QuickCategory? {
        val names = buildList {
            add(rule.category)
            addAll(rule.aliases)
        }.map { normalizeName(it) }.filter { it.isNotEmpty() }.distinct()
        if (names.isEmpty()) return null

        val pool = categories.filter { it.kind == kind }
        val children = pool.filter { it.parentId == parentId }
        // 1) 优先在基础分类（如“餐饮”）下面找子分类；找不到再兼容平铺的同名分类
        for (scope in listOf(children, pool)) {
            for (name in names) {
                val exact = scope.filter { normalizeName(it.name) == name && it.id != parentId }
                pickBest(exact)?.let { return it }
            }
            for (name in names) {
                if (name.length < 2) continue
                val fuzzy = scope.filter {
                    it.id != parentId && normalizeName(it.name).contains(name)
                }
                pickBest(fuzzy)?.let { return it }
            }
        }
        return null
    }

    private fun parseClock(raw: String): Int? {
        val parts = raw.trim().split(":")
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    private fun minuteInRange(current: Int, start: Int, end: Int): Boolean =
        if (start <= end) current in start..end else current >= start || current <= end

    private fun resolveCategory(
        categories: List<QuickCategory>,
        rule: PaymentCategoryRule,
    ): QuickCategory? {
        val pool = categories.filter { it.kind == rule.kind }
        if (pool.isEmpty()) return null
        val names = buildList {
            add(rule.category)
            addAll(rule.aliases)
        }.map { normalizeName(it) }.filter { it.isNotEmpty() }.distinct()

        // 1) 分类名或别名精确匹配；同名时优先一级分类
        for (name in names) {
            val exact = pool.filter { normalizeName(it.name) == name }
            pickBest(exact)?.let { return it }
        }
        // 2) 云端分类名是本地分类名的一部分（例如“交通”匹配“交通出行”）
        for (name in names) {
            if (name.length < 2) continue
            val fuzzy = pool.filter { normalizeName(it.name).contains(name) }
            pickBest(fuzzy)?.let { return it }
        }
        return null
    }

    private fun pickBest(candidates: List<QuickCategory>): QuickCategory? =
        candidates.sortedWith(
            compareBy<QuickCategory> { if (it.parentId == null || it.parentId == 0L) 0 else 1 }
                .thenBy { it.level }
                .thenBy { it.id }
        ).firstOrNull()

    private fun normalizeText(raw: String): String = raw.lowercase(Locale.ROOT)

    private fun normalizeName(raw: String): String =
        raw.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
}