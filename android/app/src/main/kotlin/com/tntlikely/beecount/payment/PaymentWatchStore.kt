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
 * - 忽略窗口 10min：用户点了「忽略」之后 10 分钟内同一笔不再打扰。
 * 签名 = 包名 + 金额 + 交易号（有交易号优先，跨时间桶稳定）；没有交易号时拼商户 + 5 分钟时间桶。
 */
object PaymentWatchStore {

    private const val PREFS_NAME = "payment_watch_prefs"
    private const val KEY_WATCHED_APPS = "watched_app_packages"
    private const val KEY_RECENT = "recent_signatures"
    private const val KEY_DISMISSED = "dismissed_signatures"
    private const val KEY_PENDING = "pending_payment"
    private const val KEY_KEEP_ALIVE_NOTIFICATION = "keep_alive_notification"
    private const val KEY_DEBUG_WIN_W = "debug_win_width"
    private const val KEY_DEBUG_WIN_H = "debug_win_height"
    private const val KEY_DEBUG_WIN_X = "debug_win_x"
    private const val KEY_DEBUG_WIN_Y = "debug_win_y"
    private const val KEY_NATIVE_SAVED = "native_saved_events"

    private const val SHOW_WINDOW_MS = 90_000L
    private const val DISMISS_WINDOW_MS = 10 * 60_000L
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

    fun signature(candidate: PaymentCandidate): String {
        val amount = String.format(Locale.US, "%.2f", candidate.amount)
        val tradeNo = candidate.tradeNo?.trim().orEmpty()
        if (tradeNo.isNotEmpty()) {
            return "${candidate.packageName}|$amount|$tradeNo"
        }
        val merchant = candidate.merchant?.trim().orEmpty()
        val bucket = System.currentTimeMillis() / (5 * 60_000L)
        return "${candidate.packageName}|$amount|$merchant|$bucket"
    }

    /** 是否允许为这笔付款弹卡片；允许时会顺手登记展示时间戳。 */
    fun shouldShow(context: Context, signature: String): Boolean =
        decide(context, signature) == null

    /**
     * 去重判定：返回 null 表示可以弹卡片（并登记展示时间戳）；
     * 返回非空字符串表示被拦下的原因（写进调试日志，方便用户反馈）。
     */
    @Synchronized
    fun decide(context: Context, signature: String): String? {
        val now = System.currentTimeMillis()
        val recent = readMap(context, KEY_RECENT)
        prune(recent, now, SHOW_WINDOW_MS)
        val dismissed = readMap(context, KEY_DISMISSED)
        prune(dismissed, now, DISMISS_WINDOW_MS)

        val recentlyShown = recent[signature]?.let { now - it <= SHOW_WINDOW_MS } == true
        val recentlyDismissed = dismissed[signature]?.let { now - it <= DISMISS_WINDOW_MS } == true
        if (recentlyDismissed) {
            writeMap(context, KEY_RECENT, recent)
            writeMap(context, KEY_DISMISSED, dismissed)
            return "10 分钟内已忽略过同一笔付款"
        }
        if (recentlyShown) {
            writeMap(context, KEY_RECENT, recent)
            writeMap(context, KEY_DISMISSED, dismissed)
            return "90 秒内已弹过同一笔付款"
        }
        recent[signature] = now
        writeMap(context, KEY_RECENT, recent)
        writeMap(context, KEY_DISMISSED, dismissed)
        return null
    }

    @Synchronized
    fun markDismissed(context: Context, signature: String) {
        val now = System.currentTimeMillis()
        val dismissed = readMap(context, KEY_DISMISSED)
        prune(dismissed, now, DISMISS_WINDOW_MS)
        dismissed[signature] = now
        writeMap(context, KEY_DISMISSED, dismissed)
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