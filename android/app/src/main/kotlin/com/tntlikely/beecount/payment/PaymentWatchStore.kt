package com.tntlikely.beecount.payment

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * 付款页监听的状态存储：去重窗口 + 待确认草稿（交给 Flutter 记账页预填）。
 *
 * 去重分两层（参考 smart-record / Biller-Android）：
 * - 展示窗口 90s：同一笔付款在 90 秒内反复触发页面事件不会连续弹卡片；
 * - 无数据库记录的关闭短冷却 5s：只吞掉关闭面板引发的当次页面事件；
 *   数据库中仍没有这笔记录时，下次重新显示该页面必须再次弹窗；
 * - 数据库已有相关记录的关闭冷却 90s：用户取消重复确认或当天已入账时，
 *   90 秒内不再重复确认，且切换页面不清掉这个长冷却。
 * 签名 = 包名 + 金额 + 交易号（有交易号优先，跨时间桶稳定）；没有交易号时拼商户 + 5 分钟时间桶。
 */
object PaymentWatchStore {

    private const val PREFS_NAME = "payment_watch_prefs"
    private const val KEY_WATCHED_APPS = "watched_app_packages"
    private const val KEY_RECENT = "recent_signatures"
    private const val KEY_DISMISSED = "dismissed_signatures"
    private const val KEY_EXISTING_RECORD_DISMISSED = "existing_record_dismissed_signatures"
    private const val KEY_PENDING = "pending_payment"
    private const val KEY_KEEP_ALIVE_NOTIFICATION = "keep_alive_notification"
    private const val KEY_DEBUG_WIN_W = "debug_win_width"
    private const val KEY_DEBUG_WIN_H = "debug_win_height"
    private const val KEY_DEBUG_WIN_X = "debug_win_x"
    private const val KEY_DEBUG_WIN_Y = "debug_win_y"
    private const val KEY_NATIVE_SAVED = "native_saved_events"
    private const val KEY_RECENT_EVENTS = "recent_capture_events"

    private const val SHOW_WINDOW_MS = 90_000L
    private const val CROSS_CHANNEL_WINDOW_MS = 120_000L
    private const val SAME_PAGE_WINDOW_MS = 5 * 60_000L
    private const val ONE_SIDE_TRADE_NO_WINDOW_MS = 20 * 60_000L
    private const val SHORT_DISMISS_WINDOW_MS = 5_000L
    private const val EXISTING_RECORD_COOLDOWN_MS = 90_000L
    private const val EVENT_RETENTION_WINDOW_MS = 20 * 60_000L
    private const val MAX_EVENTS = 64
    private const val PENDING_TTL_MS = 15 * 60_000L
    private const val MAX_SIGNATURES = 64

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 当前用户勾选要监听的 App 包名；从未自定义过时默认全部启用。 */
    @Synchronized
    fun watchedPackages(context: Context): Set<String> {
        val raw = try {
            prefs(context).getString(KEY_WATCHED_APPS, null)
        } catch (_: Exception) {
            null
        } ?: return PaymentWatchApps.defaultPackages
        val parsed = try {
            val arr = JSONArray(raw)
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val pkg = arr.optString(i, "").trim()
                if (pkg.isNotEmpty() && PaymentWatchApps.find(pkg) != null) out.add(pkg)
            }
            out
        } catch (_: Exception) {
            emptySet()
        }
        // 保存的内容为空或只剩已下线的 App 时，回退为默认全部启用。
        return parsed.ifEmpty { PaymentWatchApps.defaultPackages }
    }

    fun isAppWatched(context: Context, packageName: String): Boolean =
        watchedPackages(context).contains(packageName)

    /**
     * 开关某个 App 的付款页识别；至少保留一个 App（否则无障碍服务将收不到任何事件）。
     * @return true 表示已保存并刷新服务监听列表；false 表示不允许关闭最后一个或包名无效。
     */
    @Synchronized
    fun setAppWatched(context: Context, packageName: String, enabled: Boolean): Boolean {
        if (PaymentWatchApps.find(packageName) == null) return false
        val current = watchedPackages(context).toMutableSet()
        if (enabled) {
            current.add(packageName)
        } else {
            if (current.size <= 1 && current.contains(packageName)) return false
            current.remove(packageName)
        }
        val arr = JSONArray()
        current.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_WATCHED_APPS, arr.toString()).apply()
        PaymentWatchService.refreshWatchedApps()
        return true
    }

    data class RecentCapture(
        val key: String,
        val packageName: String,
        val amount: Double,
        val merchant: String,
        val tradeNo: String?,
        val pageHash: String,
        val source: String,
        val at: Long,
    )

    /** 页面文字去掉数字和标点后的指纹：同一页反复被 OCR 读到，指纹不变。 */
    private fun pageHash(candidate: PaymentCandidate): String {
        val letters = candidate.rawText.filter { it.isLetter() }.take(160)
        return Integer.toHexString(letters.hashCode())
    }

    /** 供数据库查重持久化使用的 OCR 页面指纹。 */
    fun pageFingerprint(candidate: PaymentCandidate): String = pageHash(candidate)

    fun signature(candidate: PaymentCandidate): String {
        val amount = String.format(Locale.US, "%.2f", candidate.amount)
        val tradeNo = candidate.tradeNo?.trim().orEmpty()
        if (tradeNo.isNotEmpty()) {
            return "${candidate.packageName}|$amount|$tradeNo"
        }
        val merchant = candidate.merchant?.trim().orEmpty()
        return "${candidate.packageName}|$amount|$merchant|${pageHash(candidate)}"
    }

    /** 是否允许为这笔付款弹卡片；允许时会顺手登记展示时间戳。 */
    fun shouldShow(context: Context, signature: String): Boolean =
        decide(context, signature) == null

    /**
     * 去重判定（旧签名入口，保留给兼容调用）：返回 null 表示可以弹卡片。
     */
    @Synchronized
    fun decide(context: Context, signature: String): String? {
        val now = System.currentTimeMillis()
        val dismissed = readMap(context, KEY_DISMISSED)
        prune(dismissed, now, SHORT_DISMISS_WINDOW_MS)
        val existingDismissed = readMap(context, KEY_EXISTING_RECORD_DISMISSED)
        prune(existingDismissed, now, EXISTING_RECORD_COOLDOWN_MS)
        if (dismissed[signature]?.let { now - it <= SHORT_DISMISS_WINDOW_MS } == true) {
            writeMap(context, KEY_DISMISSED, dismissed)
            writeMap(context, KEY_EXISTING_RECORD_DISMISSED, existingDismissed)
            return "刚刚关闭过同一笔付款（短冷却）"
        }
        if (existingDismissed[signature]?.let { now - it <= EXISTING_RECORD_COOLDOWN_MS } == true) {
            writeMap(context, KEY_DISMISSED, dismissed)
            writeMap(context, KEY_EXISTING_RECORD_DISMISSED, existingDismissed)
            return "数据库已有相关记录，90 秒内不再重复确认"
        }
        val recent = readMap(context, KEY_RECENT)
        prune(recent, now, SHOW_WINDOW_MS)
        if (recent[signature]?.let { now - it <= SHOW_WINDOW_MS } == true) {
            writeMap(context, KEY_RECENT, recent)
            writeMap(context, KEY_DISMISSED, dismissed)
            writeMap(context, KEY_EXISTING_RECORD_DISMISSED, existingDismissed)
            return "90 秒内已弹过同一笔付款"
        }
        recent[signature] = now
        writeMap(context, KEY_RECENT, recent)
        writeMap(context, KEY_DISMISSED, dismissed)
        writeMap(context, KEY_EXISTING_RECORD_DISMISSED, existingDismissed)
        return null
    }

    /**
     * 去重检查（只读，不登记展示）：返回 null 表示可以继续判断是否真正弹窗。
     * 供调用方在数据库查重 / 历史账单判断之后再调用 [markShown]，避免“没弹窗却占用了 90 秒冷却”。
     */
    @Synchronized
    fun checkDeny(context: Context, candidate: PaymentCandidate, source: String): String? {
        val now = System.currentTimeMillis()
        val signature = signature(candidate)
        val dismissed = readMap(context, KEY_DISMISSED)
        prune(dismissed, now, SHORT_DISMISS_WINDOW_MS)
        val existingDismissed = readMap(context, KEY_EXISTING_RECORD_DISMISSED)
        prune(existingDismissed, now, EXISTING_RECORD_COOLDOWN_MS)
        val recent = readMap(context, KEY_RECENT)
        prune(recent, now, SHOW_WINDOW_MS)
        val trimmed = readEvents(context)
            .filter { now - it.at in 0..EVENT_RETENTION_WINDOW_MS }
            .takeLast(MAX_EVENTS)

        if (dismissed[signature]?.let { now - it <= SHORT_DISMISS_WINDOW_MS } == true) {
            return "刚刚关闭过同一笔付款（5 秒短冷却）"
        }
        if (existingDismissed[signature]?.let { now - it <= EXISTING_RECORD_COOLDOWN_MS } == true) {
            return "数据库已有相关记录，90 秒内不再重复确认"
        }
        if (recent[signature]?.let { now - it <= SHOW_WINDOW_MS } == true ||
            trimmed.any { it.key == signature && now - it.at <= SHOW_WINDOW_MS }
        ) {
            return "90 秒内已弹过同一笔付款"
        }
        val currentPage = pageHash(candidate)
        val currentMerchant = candidate.merchant?.trim().orEmpty()
        // 两边都有交易单号且不一致：已经是两笔不同的付款，跨通道“同金额/同商户”兜底不能合并。
        val candidateTradeNo = candidate.tradeNo?.trim().orEmpty()
        // 跨通道同金额：通知和识屏可能只有一个通道带商户/单号，按包名+金额+短窗合并
        trimmed.lastOrNull { e ->
            e.source != source &&
                e.packageName == candidate.packageName &&
                kotlin.math.abs(e.amount - candidate.amount) <= 0.005 &&
                now - e.at in 0..CROSS_CHANNEL_WINDOW_MS &&
                !tradeNoConflict(candidate.tradeNo, e.tradeNo) &&
                (e.merchant.isBlank() || currentMerchant.isBlank() || merchantMatch(e.merchant, currentMerchant))
        }?.let {
            return "120 秒内另一通道已识别同一笔付款"
        }
        // 一侧读到交易单号、另一侧没读到（常见于结果页与账单详情页各读一次）：
        // 同应用 + 同金额 + 双方商户都明确且匹配时放宽到 20 分钟，避免隔几分钟打开详情页被重复弹窗。
        trimmed.lastOrNull { e ->
            val otherTradeNo = e.tradeNo?.trim().orEmpty()
            e.packageName == candidate.packageName &&
                kotlin.math.abs(e.amount - candidate.amount) <= 0.005 &&
                now - e.at in 0..ONE_SIDE_TRADE_NO_WINDOW_MS &&
                candidateTradeNo.isEmpty() != otherTradeNo.isEmpty() &&
                merchantComparable(currentMerchant) &&
                merchantComparable(e.merchant) &&
                merchantMatch(e.merchant, currentMerchant)
        }?.let {
            return "20 分钟内已识别同一笔付款（一侧读到交易单号）"
        }
        if (candidate.tradeNo.isNullOrBlank()) {
            trimmed.lastOrNull { e ->
                e.tradeNo.isNullOrBlank() &&
                    e.packageName == candidate.packageName &&
                    kotlin.math.abs(e.amount - candidate.amount) <= 0.005 &&
                    e.pageHash == currentPage &&
                    now - e.at in 0..SAME_PAGE_WINDOW_MS &&
                    (e.merchant.isBlank() || currentMerchant.isBlank() || merchantMatch(e.merchant, currentMerchant))
            }?.let {
                return "5 分钟内同一支付页面已识别过，不重复弹窗"
            }
        }
        return null
    }

    /** 确认真正展示弹窗（快记面板 / 重复确认窗）后登记展示时间，供后续去重使用。 */
    @Synchronized
    fun markShown(context: Context, candidate: PaymentCandidate, source: String) {
        val now = System.currentTimeMillis()
        val signature = signature(candidate)
        val dismissed = readMap(context, KEY_DISMISSED)
        prune(dismissed, now, SHORT_DISMISS_WINDOW_MS)
        val existingDismissed = readMap(context, KEY_EXISTING_RECORD_DISMISSED)
        prune(existingDismissed, now, EXISTING_RECORD_COOLDOWN_MS)
        val recent = readMap(context, KEY_RECENT)
        prune(recent, now, SHOW_WINDOW_MS)
        recent[signature] = now
        writeMap(context, KEY_RECENT, recent)
        writeMap(context, KEY_DISMISSED, dismissed)
        writeMap(context, KEY_EXISTING_RECORD_DISMISSED, existingDismissed)

        val trimmed = readEvents(context)
            .filter { now - it.at in 0..EVENT_RETENTION_WINDOW_MS }
            .takeLast(MAX_EVENTS)
        val currentPage = pageHash(candidate)
        val currentMerchant = candidate.merchant?.trim().orEmpty()
        val next = (trimmed + RecentCapture(
            key = signature,
            packageName = candidate.packageName,
            amount = candidate.amount,
            merchant = currentMerchant,
            tradeNo = candidate.tradeNo?.trim()?.takeIf { it.isNotEmpty() },
            pageHash = currentPage,
            source = source,
            at = now,
        )).takeLast(MAX_EVENTS)
        saveEvents(context, next)
    }

    /**
     * 用户没有保存账单就关闭了面板：撤销这次“已展示”登记。
     * 数据库中仍没有记录时，下次重新显示该页面必须再次弹窗，
     * 不能被 90 秒 / 5 分钟 / 20 分钟等展示去重规则继续挡住。
     */
    @Synchronized
    fun clearShown(
        context: Context,
        candidate: PaymentCandidate,
        removeExistingDismissed: Boolean = true,
    ) {
        val signature = signature(candidate)
        val recent = readMap(context, KEY_RECENT)
        recent.remove(signature)
        writeMap(context, KEY_RECENT, recent)

        val dismissed = readMap(context, KEY_DISMISSED)
        if (dismissed.remove(signature) != null) {
            writeMap(context, KEY_DISMISSED, dismissed)
        }
        if (removeExistingDismissed) {
            val existingDismissed = readMap(context, KEY_EXISTING_RECORD_DISMISSED)
            if (existingDismissed.remove(signature) != null) {
                writeMap(context, KEY_EXISTING_RECORD_DISMISSED, existingDismissed)
            }
        }

        val page = pageHash(candidate)
        val merchant = candidate.merchant?.trim().orEmpty()
        val tradeNo = candidate.tradeNo?.trim().orEmpty()
        val events = readEvents(context).filterNot { e ->
            if (e.key == signature) return@filterNot true
            if (e.packageName != candidate.packageName) return@filterNot false
            if (kotlin.math.abs(e.amount - candidate.amount) > 0.005) return@filterNot false
            val sameTradeNo = tradeNo.isNotEmpty() && e.tradeNo?.trim() == tradeNo
            val samePage = page.isNotEmpty() && e.pageHash == page
            val sameMerchant = merchant.isNotEmpty() && e.merchant.isNotEmpty() &&
                (merchant == e.merchant || merchant.contains(e.merchant) || e.merchant.contains(merchant))
            sameTradeNo || samePage || sameMerchant
        }
        saveEvents(context, events)
    }

    /**
     * 页面切换（窗口状态变化）后清掉该 App 的无记录短冷却，重新显示同一页时立即允许弹窗。
     * 数据库已有记录的 90 秒冷却不随切页清除，避免用户取消重复确认后切走再回来又被打扰。
     */
    @Synchronized
    fun clearDismissedForPackage(context: Context, packageName: String) {
        val dismissed = readMap(context, KEY_DISMISSED)
        if (dismissed.isEmpty()) return
        val prefix = "$packageName|"
        val stale = dismissed.keys.filter { it.startsWith(prefix) }
        if (stale.isNotEmpty()) {
            stale.forEach { dismissed.remove(it) }
            writeMap(context, KEY_DISMISSED, dismissed)
        }
    }

    /**
     * 去重判定（带候选信息）：返回 null 表示可以弹卡片并顺手登记展示。
     * 规则：
     * - 无数据库记录时，关闭面板后 5 秒短冷却（仅吞掉关闭面板引发的当次事件）；
     * - 数据库已有相关记录时，取消重复确认后 90 秒内不再重复确认；
     * - 90 秒内同一签名已弹过不重复弹；
     * - 120 秒内不同通道（通知 ↔ 识屏）识别到同包名同金额，视为同一笔，避免双弹窗；
     * - 无交易号时，同包名 + 同金额 + 同商户 + 同页面指纹在 5 分钟内只弹一次，
     *   解决用户停留在成功页超过 5 分钟后再次触发的问题。有交易号时以交易号为准。
     * @param source "识屏" 或 "通知"
     */
    @Synchronized
    fun decide(context: Context, candidate: PaymentCandidate, source: String): String? {
        val deny = checkDeny(context, candidate, source)
        if (deny != null) return deny
        markShown(context, candidate, source)
        return null
    }

    private fun merchantComparable(name: String): Boolean {
        if (name.length < 2) return false
        return name !in setOf("微信支付", "支付宝", "云闪付", "未知商户", "支付", "消费")
    }

    private fun merchantMatch(a: String, b: String): Boolean {
        if (!merchantComparable(a) || !merchantComparable(b)) return true
        return a.contains(b) || b.contains(a)
    }

    private fun tradeNoConflict(a: String?, b: String?): Boolean {
        val x = a?.trim().orEmpty()
        val y = b?.trim().orEmpty()
        return x.isNotEmpty() && y.isNotEmpty() && x != y
    }

    private fun readEvents(context: Context): List<RecentCapture> {
        val raw = try {
            prefs(context).getString(KEY_RECENT_EVENTS, null)
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<RecentCapture>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pkg = obj.optString("packageName", "")
                if (pkg.isEmpty()) continue
                out.add(
                    RecentCapture(
                        key = obj.optString("key", ""),
                        packageName = pkg,
                        amount = obj.optDouble("amount", 0.0),
                        merchant = obj.optString("merchant", ""),
                        tradeNo = obj.optString("tradeNo", "").takeIf { it.isNotEmpty() },
                        pageHash = obj.optString("pageHash", ""),
                        source = obj.optString("source", ""),
                        at = obj.optLong("at", 0L),
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveEvents(context: Context, events: List<RecentCapture>) {
        try {
            val arr = JSONArray()
            for (e in events) {
                arr.put(
                    JSONObject()
                        .put("key", e.key)
                        .put("packageName", e.packageName)
                        .put("amount", e.amount)
                        .put("merchant", e.merchant)
                        .put("tradeNo", e.tradeNo ?: "")
                        .put("pageHash", e.pageHash)
                        .put("source", e.source)
                        .put("at", e.at)
                )
            }
            prefs(context).edit().putString(KEY_RECENT_EVENTS, arr.toString()).apply()
        } catch (_: Exception) {
        }
    }

    /**
     * 记录用户关闭弹窗的时间。
     * @param existingRecord true 表示数据库已有相关记录，使用 90 秒冷却；
     * false 表示数据库无记录，只使用 5 秒短冷却吞掉关闭动作自身触发的事件。
     */
    @Synchronized
    fun markDismissed(context: Context, signature: String, existingRecord: Boolean = false) {
        val now = System.currentTimeMillis()
        if (existingRecord) {
            val dismissed = readMap(context, KEY_EXISTING_RECORD_DISMISSED)
            prune(dismissed, now, EXISTING_RECORD_COOLDOWN_MS)
            dismissed[signature] = now
            writeMap(context, KEY_EXISTING_RECORD_DISMISSED, dismissed)
        } else {
            val dismissed = readMap(context, KEY_DISMISSED)
            prune(dismissed, now, SHORT_DISMISS_WINDOW_MS)
            dismissed[signature] = now
            writeMap(context, KEY_DISMISSED, dismissed)
        }
    }

    /** 当天数据库已命中相关记录时，登记 90 秒重复识别冷却。 */
    @Synchronized
    fun markExistingRecordCooldown(context: Context, candidate: PaymentCandidate) {
        markDismissed(context, signature(candidate), existingRecord = true)
    }

    @Synchronized
    fun savePending(context: Context, candidate: PaymentCandidate) {
        val obj = JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("packageName", candidate.packageName)
            .put("appName", candidate.appLabel)
            .put("amount", candidate.amount)
            .put("merchant", candidate.merchant ?: JSONObject.NULL)
            .put("tradeNo", candidate.tradeNo ?: JSONObject.NULL)
            .put("marker", candidate.matchedMarker)
            .put("detectedAt", System.currentTimeMillis())
            .put("rawText", candidate.rawText)
        prefs(context).edit().putString(KEY_PENDING, obj.toString()).apply()
    }

    /** 原地快记面板已接管识别结果时，清掉旧版本遗留的“打开 App 记账”草稿。 */
    fun clearPending(context: Context) {
        prefs(context).edit().remove(KEY_PENDING).apply()
    }

    /** 取走待确认草稿（取走即清空）；超过 15 分钟视为过期。 */
    @Synchronized
    fun consumePending(context: Context): String? {        val p = prefs(context)
        val raw = p.getString(KEY_PENDING, null) ?: return null
        p.edit().remove(KEY_PENDING).apply()
        return try {
            val obj = JSONObject(raw)
            val ts = obj.optLong("detectedAt", 0L)
            val age = System.currentTimeMillis() - ts
            if (age < 0 || age > PENDING_TTL_MS) null else obj.toString()
        } catch (_: Exception) {
            null
        }
    }

    /** 通知栏保活（常驻前台服务通知）开关，默认开启（可在设置页或通知上关闭）。 */
    fun isKeepAliveNotificationEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_KEEP_ALIVE_NOTIFICATION, true)

    fun setKeepAliveNotificationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_ALIVE_NOTIFICATION, enabled).apply()
    }

    /**
     * 记录一笔「已在底部快记面板直接写入数据库」的账单。
     * Flutter 下次回到前台时通过 [consumeNativeSaved] 取走，用来刷新首页/统计并弹提示。
     */
    @Synchronized
    fun recordNativeSave(context: Context, summary: String, appName: String, amount: Double) {
        try {
            val p = prefs(context)
            val arr = try {
                JSONArray(p.getString(KEY_NATIVE_SAVED, null) ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            arr.put(
                JSONObject()
                    .put("time", System.currentTimeMillis())
                    .put("summary", summary)
                    .put("app", appName)
                    .put("amount", amount)
            )
            while (arr.length() > 20) arr.remove(0)
            p.edit().putString(KEY_NATIVE_SAVED, arr.toString()).apply()
        } catch (_: Exception) {
        }
    }

    /** 取走并清空「原地快记已保存」事件（JSON 数组字符串）；没有则返回 null。 */
    @Synchronized
    fun consumeNativeSaved(context: Context): String? {
        val p = prefs(context)
        val raw = p.getString(KEY_NATIVE_SAVED, null) ?: return null
        if (raw.isEmpty() || raw == "[]") return null
        p.edit().remove(KEY_NATIVE_SAVED).apply()
        return raw
    }

    /** 调试日志窗上次的宽高（px），0 表示使用默认尺寸。 */
    fun debugWindowSize(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_DEBUG_WIN_W, 0) to p.getInt(KEY_DEBUG_WIN_H, 0)
    }

    fun saveDebugWindowSize(context: Context, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        prefs(context).edit()
            .putInt(KEY_DEBUG_WIN_W, width)
            .putInt(KEY_DEBUG_WIN_H, height)
            .apply()
    }

    fun debugWindowPosition(context: Context): Pair<Int, Int> {
        val p = prefs(context)
        return p.getInt(KEY_DEBUG_WIN_X, Int.MIN_VALUE) to
            p.getInt(KEY_DEBUG_WIN_Y, Int.MIN_VALUE)
    }

    fun saveDebugWindowPosition(context: Context, x: Int, y: Int) {
        prefs(context).edit()
            .putInt(KEY_DEBUG_WIN_X, x)
            .putInt(KEY_DEBUG_WIN_Y, y)
            .apply()
    }

    private fun prune(map: MutableMap<String, Long>, now: Long, ttl: Long) {
        map.entries.removeAll { now - it.value > ttl || it.value > now + 60_000L }
        if (map.size > MAX_SIGNATURES) {
            val overflow = map.size - MAX_SIGNATURES
            map.entries.sortedBy { it.value }.take(overflow).forEach { map.remove(it.key) }
        }
    }

    private fun readMap(context: Context, key: String): MutableMap<String, Long> {
        val raw = prefs(context).getString(key, null) ?: return mutableMapOf()
        val map = mutableMapOf<String, Long>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optLong(k, 0L)
            }
        } catch (_: Exception) {
        }
        return map
    }

    private fun writeMap(context: Context, key: String, map: Map<String, Long>) {
        val obj = JSONObject()
        for ((k, v) in map) {
            obj.put(k, v)
        }
        prefs(context).edit().putString(key, obj.toString()).apply()
    }
}