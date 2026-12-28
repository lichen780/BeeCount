package com.tntlikely.beecount.payment

import android.content.Context
import android.os.Build
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 付款页识别的调试日志（默认关闭，只存在本机 SharedPreferences）。
 *
 * 开启后，无障碍服务每次收到窗口事件、抓到的页面文字、规则判定结果、去重结论、弹窗动作
 * 都会记一行；原生悬浮窗（[PaymentDebugOverlay]）和设置页可以实时看到。
 * 只有用户主动点「复制」或「分享」时，日志文本才会离开设备。
 */
object PaymentWatchDebug {

    private const val PREFS_NAME = "payment_watch_prefs"
    private const val KEY_ENABLED = "debug_enabled"
    private const val KEY_LOGS = "debug_logs"

    /** 最多保留的日志行数（超出后丢弃最旧的）。 */
    const val MAX_LOGS = 240

    private val lock = Any()

    @Volatile
    private var cachedEnabled: Boolean? = null

    private val buffer = ArrayList<String>()
    private var loaded = false
    private val listeners = CopyOnWriteArraySet<(List<String>) -> Unit>()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun nowTime(): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())

    fun isEnabled(context: Context): Boolean {
        cachedEnabled?.let { return it }
        val value = try {
            prefs(context).getBoolean(KEY_ENABLED, false)
        } catch (_: Exception) {
            false
        }
        cachedEnabled = value
        return value
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled) {
            if (isEnabled(context)) return
            cachedEnabled = true
            try {
                prefs(context).edit().putBoolean(KEY_ENABLED, true).apply()
            } catch (_: Exception) {
            }
            // 每次开启清空上一轮日志，方便用户抓一次完整的问题现场
            synchronized(lock) {
                ensureLoaded(context)
                buffer.clear()
                writeLocked(context)
            }
            log(context, "调试", "调试模式已开启")
            notifyListeners()
        } else {
            if (!isEnabled(context)) return
            log(context, "调试", "调试模式已关闭")
            cachedEnabled = false
            try {
                prefs(context).edit().putBoolean(KEY_ENABLED, false).apply()
            } catch (_: Exception) {
            }
            notifyListeners()
        }
    }

    /** 追加一行日志；调试模式关闭时直接返回（几乎零开销）。 */
    fun log(context: Context, tag: String, message: String) {
        if (!isEnabled(context)) return
        val line = "${nowTime()} [$tag] $message"
        synchronized(lock) {
            ensureLoaded(context)
            buffer.add(line)
            while (buffer.size > MAX_LOGS) buffer.removeAt(0)
            writeLocked(context)
        }
        notifyListeners()
    }

    fun logs(context: Context): List<String> {
        synchronized(lock) {
            ensureLoaded(context)
            return ArrayList(buffer)
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            ensureLoaded(context)
            buffer.clear()
            writeLocked(context)
        }
        notifyListeners()
    }

    /** 发给开发者看的完整报告：设备/系统/App 信息 + 当前服务状态 + 日志正文。 */
    fun exportReport(context: Context): String {
        val sb = StringBuilder()
        val app = context.applicationContext
        sb.append("=== BeeCount 付款页识别调试日志 ===\n")
        sb.append("导出时间: ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            .append('\n')
        sb.append("设备: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
        sb.append("应用: ${app.packageName}\n")
        try {
            @Suppress("DEPRECATION")
            val info = app.packageManager.getPackageInfo(app.packageName, 0)
            sb.append("版本: ${info.versionName} (${info.versionCode})\n")
        } catch (_: Exception) {
        }
        sb.append("无障碍已授权: ${PaymentWatchService.isEnabledInSettings(app)}\n")
        sb.append("无障碍服务已连接: ${PaymentWatchService.isConnected}\n")
        sb.append("服务组件: ${PaymentWatchService.SERVICE_CLASS_NAME}\n")
        sb.append("监听应用数: ${PaymentWatchStore.watchedPackages(app).size} / ${PaymentWatchApps.ALL.size}\n")
        sb.append("调试模式: ${if (isEnabled(app)) "开启" else "关闭"}\n")
        sb.append("通知栏保活: ${if (PaymentWatchStore.isKeepAliveNotificationEnabled(app)) "开启" else "关闭"} (运行中=${PaymentKeepAliveService.isRunning})\n")
        try {
            val wxInfo = app.packageManager.getPackageInfo("com.tencent.mm", 0)
            sb.append("微信版本: ${wxInfo.versionName}\n")
        } catch (_: Exception) {
            sb.append("微信版本: 未安装或不可查询\n")
        }
        sb.append("微信识别方式: 直接截屏 + PaddleOCR PP-OCRv6 Tiny 本地精简 OCR（节点为空时同样兜底）\n")
        sb.append("支付宝识别方式: 无障碍节点优先；节点为空或未命中成功页时截屏 + 本地 OCR 兜底\n")
        sb.append("识别弹窗: 原地快记底部面板（直接写入 SQLite，不跳转 App）\n")
        try {
            val pm = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            sb.append("忽略电池优化: ${pm.isIgnoringBatteryOptimizations(app.packageName)}\n")
        } catch (_: Exception) {
        }
        sb.append("--- 日志（旧 → 新）---\n")
        val all = logs(app)
        if (all.isEmpty()) {
            sb.append("(暂无日志)\n")
        } else {
            for (line in all) sb.append(line).append('\n')
        }
        return sb.toString()
    }

    fun addListener(listener: (List<String>) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (List<String>) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        if (listeners.isEmpty()) return
        val snapshot: List<String> = synchronized(lock) { ArrayList(buffer) }
        for (l in listeners) {
            try {
                l(snapshot)
            } catch (_: Exception) {
            }
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        if (!isEnabled(context)) {
            // 调试关闭时不需要读历史日志；等真正开启/读取时再加载
            loaded = false
            return
        }
        try {
            val raw = prefs(context).getString(KEY_LOGS, null) ?: return
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotEmpty()) buffer.add(s)
            }
            while (buffer.size > MAX_LOGS) buffer.removeAt(0)
        } catch (_: Exception) {
        }
    }

    private fun writeLocked(context: Context) {
        try {
            val arr = JSONArray()
            for (line in buffer) arr.put(line)
            prefs(context).edit().putString(KEY_LOGS, arr.toString()).apply()
        } catch (_: Exception) {
        }
    }
}