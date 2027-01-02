package com.tntlikely.beecount.payment

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.tntlikely.beecount.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 云端识别规则存储与拉取。
 *
 * - 识别规则只从云端 JSON 获取，APK 不内置任何本地规则；
 * - 启动无障碍服务后每 6 小时最多尝试拉取一次 JSON（没有缓存时每 5 分钟重试），也可在设置页手动「保存地址并更新」；
 * - 拉取成功的 JSON 会缓存到 SharedPreferences，断网时继续使用上一次成功获取的云端缓存；
 * - 从未拉取成功时返回不含任何规则词的 [PaymentRules.EMPTY]，不会回退到本地内置规则。
 */
object PaymentRulesStore {
    private const val TAG = "PaymentRulesStore"
    private const val PREFS_NAME = "payment_watch_prefs"
    private const val KEY_RULES_JSON = "payment_rules_json"
    private const val KEY_RULES_URL = "payment_rules_url"
    private const val KEY_FETCHED_AT = "payment_rules_fetched_at"
    private const val KEY_FETCH_ATTEMPT_AT = "payment_rules_fetch_attempt_at"
    private const val KEY_LAST_MESSAGE = "payment_rules_last_message"
    private const val REFRESH_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private const val INITIAL_RETRY_MS = 5 * 60 * 1000L
    private const val MAX_BODY_BYTES = 512 * 1024
    /** 低于该版本的旧缓存视为无效：v19 起识别策略与通知解析词表全部迁移到远程 JSON。 */
    private const val MIN_RULES_VERSION = 19

    /** 默认云端规则地址：可由构建环境变量 PAYMENT_RULES_URL 覆盖，也可在 App 内随时修改，无需重新构建。 */
    val DEFAULT_RULES_URL: String = BuildConfig.PAYMENT_RULES_URL

    private val fetching = AtomicBoolean(false)

    @Volatile
    private var cachedRules: PaymentRules? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun current(context: Context): PaymentRules {
        cachedRules?.let { return it }
        val parsed = try {
            prefs(context).getString(KEY_RULES_JSON, null)
                ?.takeIf { it.isNotBlank() }
                ?.let { parseRules(JSONObject(it)) }
                ?.takeIf { hasExtendedFields(it) }
        } catch (_: Throwable) {
            null
        }
        val r = parsed ?: PaymentRules.EMPTY
        cachedRules = r
        return r
    }

    /** 旧缓存（没有新版远程词表的规则）视为无效，触发重新拉取，避免升级后识别词表为空。 */
    private fun hasExtendedFields(rules: PaymentRules): Boolean =
        rules.version >= MIN_RULES_VERSION &&
            rules.entryCues.isNotEmpty() &&
            rules.uiNoise.isNotEmpty() &&
            rules.pageTimeLabels.isNotEmpty() &&
            rules.productFieldLabels.isNotEmpty() &&
            rules.ocrGuard.payPageHints.isNotEmpty() &&
            rules.pageGate.payHints.isNotEmpty() &&
            rules.transferConfirm.actionWords.isNotEmpty() &&
            rules.primaryAmountLabels.isNotEmpty() &&
            rules.recognitionPolicy.ocrFirstPackages.isNotEmpty() &&
            rules.notification.successCues.isNotEmpty() &&
            rules.notification.rejectCues.isNotEmpty() &&
            rules.notification.marketingCues.isNotEmpty() &&
            rules.notification.amountLabels.isNotEmpty() &&
            rules.notification.merchantLabels.isNotEmpty() &&
            rules.paymentMethodLabels.isNotEmpty() &&
            rules.merchantNameStrongWords.isNotEmpty() &&
            rules.listPageDetailLabels.isNotEmpty() &&
            rules.internalTransferWords.isNotEmpty()

    fun url(context: Context): String =
        prefs(context).getString(KEY_RULES_URL, null)?.trim().orEmpty()
            .ifEmpty { DEFAULT_RULES_URL }

    fun setUrl(context: Context, url: String) {
        val normalized = url.trim()
        if (normalized.isEmpty()) {
            prefs(context).edit().remove(KEY_RULES_URL).remove(KEY_LAST_MESSAGE).apply()
        } else {
            prefs(context).edit().putString(KEY_RULES_URL, normalized).apply()
        }
    }

    /** 恢复默认规则地址（不动已缓存的云端规则；随后应由页面触发一次云端更新）。 */
    fun resetUrl(context: Context) {
        prefs(context).edit()
            .remove(KEY_RULES_URL)
            .remove(KEY_LAST_MESSAGE)
            .apply()
    }

    fun status(context: Context): Map<String, Any?> {
        val p = prefs(context)
        val raw = p.getString(KEY_RULES_JSON, null)
        val rules = current(context)
        val source = if (!raw.isNullOrBlank() && rules.version > 0) "cloud" else "none"
        val fetchedAt = p.getLong(KEY_FETCHED_AT, 0L)
        return mapOf(
            "ok" to true,
            "url" to url(context),
            "defaultUrl" to DEFAULT_RULES_URL,
            "source" to source,
            "version" to rules.version,
            "fetchedAt" to fetchedAt,
            "successMarkerCount" to rules.successMarkers.size,
            "rejectMarkerCount" to rules.rejectMarkers.size,
            "compositeRuleCount" to rules.compositeRules.size,
            "categoryRuleCount" to rules.categoryRules.size,
            "timeCategoryRuleCount" to rules.timeCategoryRules.size,
            "message" to (p.getString(KEY_LAST_MESSAGE, null) ?: ""),
        )
    }

    /** 无障碍服务连接时调用：距离上次尝试超过间隔才后台拉取，不阻塞事件处理。 */
    fun maybeRefreshAsync(context: Context) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val p = prefs(appContext)
        val lastAttempt = p.getLong(KEY_FETCH_ATTEMPT_AT, 0L)
        val hasCache = current(appContext).version > 0
        val interval = if (hasCache) REFRESH_INTERVAL_MS else INITIAL_RETRY_MS
        if (now - lastAttempt in 0 until interval) return
        if (!fetching.compareAndSet(false, true)) return
        p.edit().putLong(KEY_FETCH_ATTEMPT_AT, now).apply()
        try {
            Thread({
                try {
                    refresh(appContext)
                } catch (t: Throwable) {
                    Log.w(TAG, "后台拉取识别规则失败: ${t.message}")
                } finally {
                    fetching.set(false)
                }
            }, "BeeCount-PaymentRules").apply { isDaemon = true }.start()
        } catch (_: Throwable) {
            fetching.set(false)
        }
    }

    /** 同步拉取并解析规则（调用方需在后台线程执行，设置页通道已用线程包装）。 */
    @Synchronized
    fun refresh(context: Context, urlOverride: String? = null): Map<String, Any?> {
        val appContext = context.applicationContext
        val p = prefs(appContext)
        val target = (urlOverride?.trim().takeIf { !it.isNullOrEmpty() } ?: url(appContext)).trim()
        val now = System.currentTimeMillis()
        p.edit().putLong(KEY_FETCH_ATTEMPT_AT, now).apply()

        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            val msg = "规则地址需以 http:// 或 https:// 开头"
            p.edit().putString(KEY_LAST_MESSAGE, msg).apply()
            return status(appContext).toMutableMap().apply { put("ok", false); put("message", msg) }
        }

        return try {
            val body = httpGet(target)
            if (body.length > MAX_BODY_BYTES) throw IOException("规则文件超过 512KB")
            val parsed = parseRules(JSONObject(body))
            p.edit()
                .putString(KEY_RULES_JSON, body)
                .putLong(KEY_FETCHED_AT, now)
                .putString(KEY_RULES_URL, target)
                .putString(KEY_LAST_MESSAGE, "已更新规则 v${parsed.version}")
                .apply()
            cachedRules = parsed
            Log.i(TAG, "已从云端更新识别规则: v${parsed.version}, success=${parsed.successMarkers.size}, composite=${parsed.compositeRules.size}, category=${parsed.categoryRules.size}, timeCategory=${parsed.timeCategoryRules.size}")
            status(appContext).toMutableMap().apply {
                put("ok", true)
                put("message", "已更新规则 v${parsed.version}")
            }
        } catch (t: Throwable) {
            val msg = "更新失败：${t.message ?: t.javaClass.simpleName}"
            p.edit().putString(KEY_LAST_MESSAGE, msg).apply()
            Log.w(TAG, msg)
            status(appContext).toMutableMap().apply { put("ok", false); put("message", msg) }
        }
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json,text/plain,*/*")
            setRequestProperty("User-Agent", "BeeCount-PaymentWatch/1.0")
            setRequestProperty("Cache-Control", "no-cache")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                var total = 0
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BODY_BYTES) throw IOException("规则文件超过 512KB")
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
        } finally {
            conn.disconnect()
        }
    }

    /** 解析云端规则 JSON；缺少可选字段时按空列表处理，不回退到任何本地内置规则。 */
    fun parseRules(obj: JSONObject): PaymentRules {
        val version = obj.optInt("version", 0)
        if (version <= 0) throw IllegalArgumentException("缺少有效的 version")

        val success = stringList(obj.optJSONArray("successMarkers"))
            ?: throw IllegalArgumentException("缺少 successMarkers")
        if (success.isEmpty()) throw IllegalArgumentException("successMarkers 不能为空")

        val reject = stringList(obj.optJSONArray("rejectMarkers")) ?: emptyList()
        val composite = parseCompositeRules(obj.optJSONArray("compositeRules")) ?: emptyList()
        val strong = stringList(obj.optJSONArray("strongAmountLabels"))?.toSet() ?: emptySet()
        val other = stringList(obj.optJSONArray("otherAmountLabels"))?.toSet() ?: emptySet()
        val prefixes = stringList(obj.optJSONArray("ocrStatusPrefixes")) ?: emptyList()
        val noise = stringList(obj.optJSONArray("noiseAmountWords")) ?: emptyList()
        val originalLabels = stringList(obj.optJSONArray("originalAmountLabels")) ?: emptyList()
        val discountLabels = stringList(obj.optJSONArray("discountAmountLabels")) ?: emptyList()
        val merchantLabels = stringList(obj.optJSONArray("merchantLabels")) ?: emptyList()
        val merchantBlacklist = stringList(obj.optJSONArray("merchantBlacklist"))?.toSet() ?: emptySet()
        val merchantBad = stringList(obj.optJSONArray("merchantBadSubstrings")) ?: emptyList()
        val tradeNoLabels = stringList(obj.optJSONArray("tradeNoLabels")) ?: emptyList()
        val categoryRules = parseCategoryRules(obj.optJSONArray("categoryRules")) ?: emptyList()
        val timeCategoryRules = parseTimeCategoryRules(obj.optJSONArray("timeCategoryRules")) ?: emptyList()
        val primaryAmountLabels = stringList(obj.optJSONArray("primaryAmountLabels"))?.toSet() ?: emptySet()
        val balanceLabelWords = stringList(obj.optJSONArray("balanceLabelWords")) ?: emptyList()
        val balanceLabelExcludeWords = stringList(obj.optJSONArray("balanceLabelExcludeWords")) ?: emptyList()
        val entryCues = stringList(obj.optJSONArray("entryCues")) ?: emptyList()
        val internalTransferStrong = stringList(obj.optJSONArray("internalTransferStrong")) ?: emptyList()
        val internalTransferReceiptFields = stringList(obj.optJSONArray("internalTransferReceiptFields")) ?: emptyList()
        val pageTimeLabels = stringList(obj.optJSONArray("pageTimeLabels")) ?: emptyList()
        val uiNoise = stringList(obj.optJSONArray("uiNoise")) ?: emptyList()
        val listPageTitles = stringList(obj.optJSONArray("listPageTitles")) ?: emptyList()
        val productFieldLabels = stringList(obj.optJSONArray("productFieldLabels")) ?: emptyList()
        val nonMerchantPrefixes = stringList(obj.optJSONArray("nonMerchantPrefixes")) ?: emptyList()
        val paymentInstitutionBlacklist = stringList(obj.optJSONArray("paymentInstitutionBlacklist")) ?: emptyList()
        val extraMerchantBadWords = stringList(obj.optJSONArray("extraMerchantBadWords")) ?: emptyList()
        val guardObj = obj.optJSONObject("wechatOcrGuard")
        val ocrGuard = PaymentOcrGuardRules(
            playerHints = stringList(guardObj?.optJSONArray("playerHints")) ?: emptyList(),
            viewerHints = stringList(guardObj?.optJSONArray("viewerHints")) ?: emptyList(),
            chatHints = stringList(guardObj?.optJSONArray("chatHints")) ?: emptyList(),
            payPageHints = stringList(guardObj?.optJSONArray("payPageHints")) ?: emptyList(),
            strongBillHints = stringList(guardObj?.optJSONArray("strongBillHints")) ?: emptyList(),
        )
        val transferObj = obj.optJSONObject("transferConfirm")
        val transferConfirm = PaymentTransferConfirmRules(
            prefixWords = stringList(transferObj?.optJSONArray("prefixWords")) ?: emptyList(),
            actionWords = stringList(transferObj?.optJSONArray("actionWords")) ?: emptyList(),
            ignoreNames = stringList(transferObj?.optJSONArray("ignoreNames")) ?: emptyList(),
        )
        val gateObj = obj.optJSONObject("wechatPageGate")
        val pageGate = PaymentPageGateRules(
            mediaClassHints = stringList(gateObj?.optJSONArray("mediaClassHints")) ?: emptyList(),
            mediaIdHints = stringList(gateObj?.optJSONArray("mediaIdHints")) ?: emptyList(),
            chatIdHints = stringList(gateObj?.optJSONArray("chatIdHints")) ?: emptyList(),
            chatClassHints = stringList(gateObj?.optJSONArray("chatClassHints")) ?: emptyList(),
            webViewClassHints = stringList(gateObj?.optJSONArray("webViewClassHints")) ?: emptyList(),
            payHints = stringList(gateObj?.optJSONArray("payHints")) ?: emptyList(),
        )
        val policyObj = obj.optJSONObject("recognitionPolicy")
        val recognitionPolicy = PaymentRecognitionRules(
            ocrFirstPackages = stringList(policyObj?.optJSONArray("ocrFirstPackages")) ?: emptyList(),
            ocrFallbackWhenNodesEmptyPackages = stringList(policyObj?.optJSONArray("ocrFallbackWhenNodesEmptyPackages")) ?: emptyList(),
            ocrFallbackOnNodeMissPackages = stringList(policyObj?.optJSONArray("ocrFallbackOnNodeMissPackages")) ?: emptyList(),
            ocrImmediatelyWhenNodesEmptyPackages = stringList(policyObj?.optJSONArray("ocrImmediatelyWhenNodesEmptyPackages")) ?: emptyList(),
        )
        val notificationObj = obj.optJSONObject("notificationRules")
        val notification = PaymentNotificationRules(
            rejectCues = stringList(notificationObj?.optJSONArray("rejectCues")) ?: emptyList(),
            successCues = stringList(notificationObj?.optJSONArray("successCues")) ?: emptyList(),
            marketingCues = stringList(notificationObj?.optJSONArray("marketingCues")) ?: emptyList(),
            definitiveSuccessCues = stringList(notificationObj?.optJSONArray("definitiveSuccessCues")) ?: emptyList(),
            noiseAmountWords = stringList(notificationObj?.optJSONArray("noiseAmountWords")) ?: emptyList(),
            uiNoise = stringList(notificationObj?.optJSONArray("uiNoise")) ?: emptyList(),
            genericMerchants = stringList(notificationObj?.optJSONArray("genericMerchants")) ?: emptyList(),
            amountLabels = stringList(notificationObj?.optJSONArray("amountLabels")) ?: emptyList(),
            originalLabels = stringList(notificationObj?.optJSONArray("originalLabels")) ?: emptyList(),
            discountLabels = stringList(notificationObj?.optJSONArray("discountLabels")) ?: emptyList(),
            merchantLabels = stringList(notificationObj?.optJSONArray("merchantLabels")) ?: emptyList(),
            tradeNoLabels = stringList(notificationObj?.optJSONArray("tradeNoLabels")) ?: emptyList(),
        )
        val paymentMethodLabels = stringList(obj.optJSONArray("paymentMethodLabels")) ?: emptyList()
        val merchantNameStrongWords = stringList(obj.optJSONArray("merchantNameStrongWords")) ?: emptyList()
        val listPageDetailLabels = stringList(obj.optJSONArray("listPageDetailLabels")) ?: emptyList()
        val internalTransferWords = stringList(obj.optJSONArray("internalTransferWords")) ?: emptyList()

        return PaymentRules(
            version = version,
            successMarkers = success.distinctBy { it.lowercase() },
            rejectMarkers = reject.distinctBy { it.lowercase() },
            compositeRules = composite,
            strongAmountLabels = strong,
            otherAmountLabels = other,
            ocrStatusPrefixes = prefixes,
            noiseAmountWords = noise.distinctBy { it.lowercase() },
            originalLabels = originalLabels.distinctBy { it.lowercase() },
            discountLabels = discountLabels.distinctBy { it.lowercase() },
            merchantLabels = merchantLabels.distinctBy { it.lowercase() },
            merchantBlacklist = merchantBlacklist,
            merchantBadSubstrings = merchantBad.distinctBy { it.lowercase() },
            tradeNoLabels = tradeNoLabels.distinctBy { it.lowercase() },
            categoryRules = categoryRules,
            timeCategoryRules = timeCategoryRules,
            primaryAmountLabels = primaryAmountLabels,
            balanceLabelWords = balanceLabelWords,
            balanceLabelExcludeWords = balanceLabelExcludeWords,
            entryCues = entryCues,
            internalTransferStrong = internalTransferStrong,
            internalTransferReceiptFields = internalTransferReceiptFields,
            pageTimeLabels = pageTimeLabels,
            uiNoise = uiNoise,
            listPageTitles = listPageTitles,
            productFieldLabels = productFieldLabels,
            nonMerchantPrefixes = nonMerchantPrefixes,
            paymentInstitutionBlacklist = paymentInstitutionBlacklist,
            extraMerchantBadWords = extraMerchantBadWords,
            ocrGuard = ocrGuard,
            pageGate = pageGate,
            transferConfirm = transferConfirm,
            recognitionPolicy = recognitionPolicy,
            notification = notification,
            paymentMethodLabels = paymentMethodLabels,
            merchantNameStrongWords = merchantNameStrongWords,
            listPageDetailLabels = listPageDetailLabels,
            internalTransferWords = internalTransferWords,
        )
    }

    private fun parseTimeCategoryRules(arr: JSONArray?): List<PaymentTimeCategoryRule>? {
        if (arr == null) return null
        val out = ArrayList<PaymentTimeCategoryRule>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val whenCategory = o.optString("whenCategory").trim()
            val category = o.optString("category").trim()
            val start = o.optString("start").trim()
            val end = o.optString("end").trim()
            if (whenCategory.isEmpty() || category.isEmpty() || start.isEmpty() || end.isEmpty()) continue
            val kind = o.optString("kind", "expense").trim().lowercase()
                .let { if (it == "income") "income" else "expense" }
            val aliases = stringList(o.optJSONArray("aliases"))?.filter { it.isNotBlank() } ?: emptyList()
            out.add(
                PaymentTimeCategoryRule(
                    whenCategory = whenCategory,
                    category = category,
                    start = start,
                    end = end,
                    kind = kind,
                    aliases = aliases.distinctBy { it.lowercase() },
                )
            )
        }
        return out
    }

    private fun parseCategoryRules(arr: JSONArray?): List<PaymentCategoryRule>? {
        if (arr == null) return null
        val out = ArrayList<PaymentCategoryRule>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val category = o.optString("category").trim()
            val keywords = stringList(o.optJSONArray("keywords"))
                ?.filter { it.isNotBlank() }
                ?: continue
            if (category.isEmpty() || keywords.isEmpty()) continue
            val kind = o.optString("kind", "expense").trim().lowercase()
                .let { if (it == "income") "income" else "expense" }
            val aliases = stringList(o.optJSONArray("aliases"))?.filter { it.isNotBlank() } ?: emptyList()
            val exclude = stringList(o.optJSONArray("excludeKeywords"))?.filter { it.isNotBlank() } ?: emptyList()
            out.add(
                PaymentCategoryRule(
                    category = category,
                    keywords = keywords.distinctBy { it.lowercase() },
                    kind = kind,
                    aliases = aliases.distinctBy { it.lowercase() },
                    excludeKeywords = exclude.distinctBy { it.lowercase() },
                )
            )
        }
        return out
    }

    private fun parseCompositeRules(arr: JSONArray?): List<CompositePaymentRule>? {
        if (arr == null) return null
        val out = ArrayList<CompositePaymentRule>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val marker = o.optString("marker").trim()
            val allOf = stringList(o.optJSONArray("allOf"))?.filter { it.isNotBlank() } ?: continue
            if (marker.isEmpty() || allOf.isEmpty()) continue
            val pkg = o.optString("package").trim().takeIf { it.isNotEmpty() }
            val anchor = o.optString("anchor").trim().takeIf { it.isNotEmpty() }
            out.add(
                CompositePaymentRule(
                    packageName = pkg,
                    marker = marker,
                    allOf = allOf,
                    anchor = anchor,
                    clearMerchant = o.optBoolean("clearMerchant", false),
                )
            )
        }
        return out
    }

    private fun stringList(arr: JSONArray?): List<String>? {
        if (arr == null) return null
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}