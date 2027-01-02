package com.tntlikely.beecount.payment

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.TargetApi
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.tntlikely.beecount.LoggerPlugin

/**
 * 付款成功页监听（无障碍服务）。
 *
 * 流程：
 * 1. 只接收白名单 App（PaymentWatchApps）的窗口/内容变化事件；
 * 2. 防抖 350ms 后遍历当前窗口节点文本（跳过输入框/密码框），交给 PaymentPageAnalyzer 判定；
 * 3. 微信窗口仅在页面切换时做一次直接截屏 OCR + 一次短延迟补拍，截图前先读取窗口结构
 *    拦截聊天页/图片查看器/视频播放器；OCR 结果还会过媒体特征与支付页面字段校验；
 *    支付宝及其他 App 优先读取无障碍节点文本，只有节点为空、或支付宝节点未命中成功页且出现成功提示时
 *    才回退截图 OCR；微信截图能力不可用时才退回节点读取；
 * 4. 命中「支付成功」等页面 → PaymentWatchStore 去重 → 原地底部快记面板（TYPE_ACCESSIBILITY_OVERLAY）：
 *    所有监听 App 都在当前页面内操作，面板可直接改金额/类别/账户/账本/备注，「保存账单」直接写入
 *    BeeCount 的 SQLite；不跳转、不拉起 BeeCount。数据库暂时不可读时也只在面板内提示。
 *
 * 调试模式（设置页手动开启）打开后，会通过 PaymentWatchDebug 记录每次事件/页面文字/判定结果，
 * 并在屏幕下方显示 [PaymentDebugOverlay] 实时日志窗（默认关闭，关闭时不做任何记录）。
 *
 * 只读页面文字/屏幕画面，不模拟点击、不联网上传。
 */
open class PaymentWatchService : AccessibilityService() {

    companion object {
        private const val TAG = "PaymentWatch"
        private const val DEBOUNCE_MS = 180L

        /**
         * 部分 App（如支付宝）成功页会先显示一个金额，0.5~1 秒后再刷新为优惠后的实付金额。
         * 节点识别到候选后先等页面稳定；期间页面内容变化会重新识别并更新候选。
         */
        private const val CANDIDATE_SETTLE_MS = 1000L
        private const val MAX_NODES = 600
        private const val MAX_LINE_LENGTH = 120
        private const val MAX_DEBUG_TEXT = 1500

        /** 微信 8.0.81+ 会清空无障碍节点；微信窗口出现后直接截屏 OCR，不再先等节点重试为空。 */
        private const val WECHAT_PACKAGE = PaymentRecognitionPolicy.WECHAT_PACKAGE
        private const val ALIPAY_PACKAGE = PaymentRecognitionPolicy.ALIPAY_PACKAGE
        private const val OCR_MIN_INTERVAL_MS = 1500L
        private const val OCR_SETTLE_MS = 250L
        /** 通知触发时页面 OCR 还没结束（微信约 2 秒）就先等 OCR 补全商户，避免弹出只有「微信支付」的通知结果。 */
        private const val NOTIFICATION_FALLBACK_DELAY_MS = 1800L
        private const val NOTIFICATION_OCR_WAIT_MAX_MS = 5000L
        private const val NOTIFICATION_OCR_POLL_MS = 250L
        private const val WECHAT_OCR_RETRY_DELAY_MS = 2000L
        private val MEDIA_CONTAINER_CLASSES = setOf(
            "photoview",
            "subsamplingscaleimageview",
            "subscaleview",
            "surfaceview",
            "textureview",
            "videoview",
            "playerview",
            "exoplayer",
            "videoplayer",
        )

        /**
         * 实际在 Manifest 注册的服务组件名。使用 SelectToSpeak 兼容壳类
         * （见 com.google.android.accessibility.selecttospeak.SelectToSpeakService），
         * 授权状态检查必须与 Manifest 完全一致。
         */
        const val SERVICE_CLASS_NAME =
            "com.google.android.accessibility.selecttospeak.SelectToSpeakService"

        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        private var instance: PaymentWatchService? = null

        /**
         * 通知监听服务收到支付类通知后调用：
         * 无障碍服务已连接时交给同一套解析/去重/快记面板处理；未连接时只记调试日志。
         */
        fun handleNotification(context: Context, packageName: String, title: String, text: String) {
            val svc = instance
            if (svc == null) {
                try {
                    PaymentWatchDebug.log(
                        context,
                        "通知",
                        "[$packageName] 无障碍服务未连接，通知暂不弹窗：$title | ${text.take(80)}",
                    )
                } catch (_: Exception) {
                }
                return
            }
            svc.onNotificationCandidate(packageName, title, text)
        }

        /** 设置页切换「调试模式」后调用：服务已连接时立刻显示/隐藏调试日志悬浮窗。 */
        fun syncDebugOverlay() {
            instance?.syncDebugOverlayInternal()
        }

        /** 设置页切换「通知栏保活」或应用回到前台时调用：按开关启动/停止常驻前台服务。 */
        fun syncKeepAliveNotification(context: Context) {
            try {
                if (PaymentWatchStore.isKeepAliveNotificationEnabled(context)) {
                    PaymentKeepAliveService.start(context)
                } else {
                    PaymentKeepAliveService.stop(context)
                }
            } catch (e: Exception) {
                LoggerPlugin.warning(TAG, "同步通知栏保活失败: ${e.message}")
            }
        }

        /** 设置页开关某个 App 后调用：已连接时立刻刷新系统监听的包名列表。 */
        fun refreshWatchedApps() {
            instance?.applyServiceInfo()
        }

        /** 系统「已启用的无障碍服务」里是否包含本服务（不依赖系统是否已 bind）。 */
        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context.packageName, SERVICE_CLASS_NAME)
            val enabled = try {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            } catch (_: Exception) {
                null
            } ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                val cn = ComponentName.unflattenFromString(splitter.next()) ?: continue
                if (cn.packageName == expected.packageName && cn.className == expected.className) {
                    return true
                }
            }
            return false
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val pendingChecks = HashMap<String, Runnable>()
    private val pendingCheckWindowChanges = HashMap<String, Boolean>()
    private val recentWindowEventClasses = HashMap<Int, Pair<String, Long>>()
    private var pendingNotificationFallback: Runnable? = null
    private var wechatOcrRetry: Runnable? = null
    private var wechatOcrRetryToken = 0
    private var pendingOcrStart: Runnable? = null
    private var ocrGeneration = 0
    private var ocrDebugOverlayHidden = false
    private var screenReceiverRegistered = false
    private var duplicateConfirmOverlay: PaymentDuplicateConfirmOverlay? = null
    private val pageDismissTracker = PaymentPageDismissTracker()
    private val lastEventClassNameByPkg = HashMap<String, String?>()
    private val lastRawEventLogAt = HashMap<String, Long>()
    private val lastRawEventSignature = HashMap<String, String>()
    private val retryCounts = HashMap<String, Int>()
    private val retryRunnables = HashMap<String, Runnable>()

    private data class PendingCandidateShow(
        val key: String,
        val runnable: Runnable,
    )
    private val pendingCandidateShows = HashMap<String, PendingCandidateShow>()

    private val retryDelaysMs = longArrayOf(400, 800, 1400)
    private var quickOverlay: PaymentQuickRecordOverlay? = null
    private var quickOverlayPkg: String? = null
    private var quickOverlayCandidate: PaymentCandidate? = null
    private var quickOverlayExistingRecord = false
    private var debugOverlay: PaymentDebugOverlay? = null
    private var debugOverlaySuppressed = false

    // 微信截图 OCR（直接识别；节点为空时也作为兜底）
    private var screenOcr: PaymentScreenOcr? = null
    private var ocrInFlight = false
    private var lastOcrStartedAt = 0L

    private fun dlog(tag: String, message: String) {
        try {
            PaymentWatchDebug.log(this, tag, message)
        } catch (_: Exception) {
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    dlog("屏幕", "屏幕熄灭，取消待执行的识别/OCR/弹窗")
                    cancelRecognitionForScreenOff()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    dlog("屏幕", "屏幕点亮/解锁，恢复监听")
                    if (isScreenInteractive() && ocrDebugOverlayHidden) {
                        restoreDebugOverlay(true)
                    }
                }
            }
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        } catch (e: Exception) {
            dlog("异常", "注册屏幕状态监听失败: ${e.message}")
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        screenReceiverRegistered = false
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
    }

    /** 取消某 App 等待“金额稳定”后再弹窗的任务。 */
    private fun cancelPendingCandidateShow(pkg: String) {
        pendingCandidateShows.remove(pkg)?.let { handler.removeCallbacks(it.runnable) }
    }

    private fun cancelAllPendingCandidateShows() {
        pendingCandidateShows.values.forEach { handler.removeCallbacks(it.runnable) }
        pendingCandidateShows.clear()
    }

    /** 用户关闭/忽略弹窗后，清掉当前页待执行的识别任务，等待页面变化再重新识别。 */
    private fun cancelPendingForDismissedPage(pkg: String) {
        pendingChecks.remove(pkg)?.let { handler.removeCallbacks(it) }
        cancelPendingCandidateShow(pkg)
        retryRunnables.remove(pkg)?.let { handler.removeCallbacks(it) }
        retryCounts.remove(pkg)
        wechatOcrRetry?.let { handler.removeCallbacks(it) }
        wechatOcrRetry = null
        wechatOcrRetryToken++
        pendingNotificationFallback?.let { handler.removeCallbacks(it) }
        pendingNotificationFallback = null
    }

    /** 息屏/锁屏时清理所有待执行任务，避免停留在可识别页面时息屏后继续 OCR 或弹窗。 */
    private fun cancelRecognitionForScreenOff() {
        pendingChecks.values.forEach { handler.removeCallbacks(it) }
        pendingChecks.clear()
        cancelAllPendingCandidateShows()
        retryRunnables.values.forEach { handler.removeCallbacks(it) }
        retryRunnables.clear()
        retryCounts.clear()
        wechatOcrRetry?.let { handler.removeCallbacks(it) }
        wechatOcrRetry = null
        wechatOcrRetryToken++
        pendingNotificationFallback?.let { handler.removeCallbacks(it) }
        pendingNotificationFallback = null
        pendingOcrStart?.let { handler.removeCallbacks(it) }
        pendingOcrStart = null
        ocrGeneration++
        ocrInFlight = false
        duplicateConfirmOverlay?.dismiss()
        duplicateConfirmOverlay = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isConnected = true
        registerScreenReceiver()
        applyServiceInfo()
        syncDebugOverlayInternal()
        PaymentRulesStore.maybeRefreshAsync(applicationContext)
        if (PaymentWatchStore.isKeepAliveNotificationEnabled(this)) {
            PaymentKeepAliveService.start(this)
        }
        LoggerPlugin.info(TAG, "付款页监听服务已连接")
        try {
            val info = serviceInfo
            val toolFlag = try {
                @Suppress("DEPRECATION")
                info?.isAccessibilityTool
            } catch (_: Throwable) {
                null
            }
            dlog(
                "服务",
                "无障碍服务已连接 · 组件=$SERVICE_CLASS_NAME · isAccessibilityTool=$toolFlag · " +
                    "flags=${info?.flags} · eventTypes=${info?.eventTypes} · " +
                    "监听应用=${PaymentWatchStore.watchedPackages(this).size}/${PaymentWatchApps.ALL.size} 个 · notificationTimeout=${info?.notificationTimeout}"
            )
        } catch (_: Exception) {
            dlog("服务", "无障碍服务已连接")
        }
    }

    /** 用代码再兜一遍参数：即使 xml 被改坏，也能保证只监听白名单 App + 读全部节点。 */
    private fun applyServiceInfo() {
        try {
            val info = serviceInfo ?: return
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            info.notificationTimeout = 150
            info.packageNames = PaymentWatchStore.watchedPackages(this).toTypedArray()
            serviceInfo = info
        } catch (e: Exception) {
            LoggerPlugin.warning(TAG, "配置无障碍服务参数失败: ${e.message}")
            dlog("异常", "配置无障碍服务参数失败: ${e.message}")
        }
    }

    /** 按调试模式开关显示/隐藏底部调试日志悬浮窗（主线程执行）。 */
    private fun syncDebugOverlayInternal() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { syncDebugOverlayInternal() }
            return
        }
        try {
            if (PaymentWatchDebug.isEnabled(this)) {
                if (debugOverlaySuppressed) return
                val existing = debugOverlay ?: createDebugOverlay()
                existing.show()
            } else {
                debugOverlaySuppressed = false
                debugOverlay?.dismiss()
                debugOverlay = null
            }
        } catch (e: Exception) {
            LoggerPlugin.warning(TAG, "同步调试日志悬浮窗失败: ${e.message}")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (PaymentWatchApps.find(pkg) == null) return
        if (!PaymentWatchStore.isAppWatched(this, pkg)) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            return
        }
        if (!isScreenInteractive()) return
        val typeName = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "窗口切换"
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "内容变化"
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> "窗口列表变化"
            else -> event.eventType.toString()
        }

        val eventClassName = event.className?.toString()
        logRawAccessibilityEvent(pkg, event, typeName, eventClassName)
        val eventType = event.eventType
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !eventClassName.isNullOrBlank()) {
            val now = System.currentTimeMillis()
            recentWindowEventClasses[event.windowId] = eventClassName to now
            val iterator = recentWindowEventClasses.entries.iterator()
            while (iterator.hasNext()) {
                if (now - iterator.next().value.second > 5000L) iterator.remove()
            }
        }
        // 新的窗口状态变化说明页面已切换/重新显示：清掉关闭面板的短冷却，
        // 只要数据库里还没有这笔记录，重新显示该页面就要再次弹窗。
        // 但关闭本 App 悬浮面板可能立刻触发微信同 Activity 焦点事件，
        // PaymentPageDismissTracker 会在短时间同类名事件下保留关闭状态。
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            PaymentWatchStore.clearDismissedForPackage(this, pkg)
            pageDismissTracker.onPageChanged(pkg, eventClassName)
            // 页面已切换：作废上一页的微信延迟补拍和“金额稳定”等待，
            // 避免把新页面（如聊天里的图片/视频）误当成旧页面补拍或弹窗。
            cancelPendingCandidateShow(pkg)
            wechatOcrRetry?.let { handler.removeCallbacks(it) }
            wechatOcrRetry = null
            wechatOcrRetryToken++
        }

        // 快记面板还开着时用户切到了别的监听 App（如微信→淘宝）：收起面板，避免盖在别的页面上
        val shownPkg = quickOverlayPkg
        if (shownPkg != null && pkg != shownPkg &&
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            val unsaved = quickOverlayCandidate
            val wasExistingRecord = quickOverlayExistingRecord
            quickOverlay?.dismiss(notifyDismissed = false)
            quickOverlay = null
            quickOverlayPkg = null
            quickOverlayCandidate = null
            quickOverlayExistingRecord = false
            if (unsaved != null) {
                PaymentWatchStore.clearShown(
                    this,
                    unsaved,
                    removeExistingDismissed = !wasExistingRecord,
                )
                if (wasExistingRecord) {
                    PaymentWatchStore.markDismissed(
                        this,
                        PaymentWatchStore.signature(unsaved),
                        existingRecord = true,
                    )
                }
            }
            dlog(
                "弹窗",
                if (wasExistingRecord) {
                    "切换到了其他 App（$pkg），已收起已有数据库记录的快记面板并保留 90 秒冷却"
                } else {
                    "切换到了其他 App（$pkg），已收起未保存的快记面板"
                }
            )
        }

        // 已有待处理的窗口切换事件时，后续内容变化不要覆盖它：微信页面切换后常紧跟内容变化事件，
        // 一旦被覆盖就会按“内容变化不触发 OCR”丢掉整个页面切换（如小程序交易详情页）。
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            pendingCheckWindowChanges[pkg] == true &&
            pendingChecks.containsKey(pkg)
        ) {
            return
        }
        // 成功页出现时内容变化事件会连续来很多次：按包名合并，最后一次事件后 350ms 再检查
        pendingChecks.remove(pkg)?.let { handler.removeCallbacks(it) }
        retryRunnables.remove(pkg)?.let { handler.removeCallbacks(it) }
        retryCounts[pkg] = 0
        val isWindowChange = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        pendingCheckWindowChanges[pkg] = isWindowChange
        val runnable = Runnable {
            pendingChecks.remove(pkg)
            pendingCheckWindowChanges.remove(pkg)
            val resolvedClass = if (isWindowChange) {
                resolveWindowEventClass(eventClassName)
            } else {
                eventClassName
            }
            inspect(pkg, typeName, 0, eventType, resolvedClass)
        }
        pendingChecks[pkg] = runnable
        handler.postDelayed(runnable, DEBOUNCE_MS)
    }

    /**
     * 微信同一个包内窗口切换会连续来多个事件（如小程序 AppBrandPluginUI 后紧跟主界面 LauncherUI），
     * 取真正页面窗口的事件类名；优先用当前活动窗口，其次用 2 秒内最近的非壳页面窗口事件类名。
     */
    private fun resolveWindowEventClass(fallback: String?): String? {
        if (!isShellWindowClass(fallback)) return fallback
        val now = System.currentTimeMillis()
        val activeId = try {
            windows?.firstOrNull { it.isActive }?.id
        } catch (_: Exception) {
            null
        }
        val activeClass = activeId?.let { recentWindowEventClasses[it] }
            ?.takeIf { now - it.second <= 5000L }
            ?.first
        if (!isShellWindowClass(activeClass)) return activeClass
        return recentWindowEventClasses.values
            .asSequence()
            .filter { now - it.second <= 2000L && !isShellWindowClass(it.first) }
            .maxByOrNull { it.second }
            ?.first
            ?: activeClass
            ?: fallback
    }

    private fun isShellWindowClass(className: String?): Boolean {
        if (className.isNullOrBlank()) return true
        val lower = className.lowercase()
        return lower.endsWith("launcherui") || lower.contains(".ui.launcherui")
    }

    /**
     * 实时支付成功页可能不产生 WINDOW_STATE_CHANGED，而是在同一 Activity/WebView 内
     * 连续发 CONTENT_CHANGED。这里只做低噪声事件取证：重复且完全相同的内容事件限频，
     * 窗口事件、类名/文本变化以及 source 节点信息保留，便于确认该补哪个页面门禁。
     */
    private fun logRawAccessibilityEvent(
        pkg: String,
        event: AccessibilityEvent,
        typeName: String,
        eventClassName: String?,
    ) {
        if (!PaymentWatchDebug.isEnabled(this)) return
        val now = System.currentTimeMillis()
        val eventText = event.text
            ?.joinToString(" ") { it?.toString().orEmpty() }
            ?.replace("\\s+".toRegex(), " ")
            ?.trim()
            ?.take(160)
            .orEmpty()
        val contentDescription = event.contentDescription
            ?.toString()
            ?.replace("\\s+".toRegex(), " ")
            ?.trim()
            ?.take(100)
            .orEmpty()

        var sourceClass = ""
        var sourceText = ""
        var sourceViewId = ""
        runCatching {
            val source = event.source
            if (source != null) {
                sourceClass = source.className?.toString().orEmpty()
                sourceText = source.text?.toString().orEmpty().take(100)
                sourceViewId = source.viewIdResourceName.orEmpty()
            }
        }

        val signature = listOf(
            typeName, eventClassName.orEmpty(), event.windowId,
            eventText, contentDescription, sourceClass, sourceText, sourceViewId
        ).joinToString("|")
        val lastAt = lastRawEventLogAt[pkg] ?: 0L
        val lastSignature = lastRawEventSignature[pkg]
        val isContentEvent = event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if (isContentEvent && now - lastAt < 300L && signature == lastSignature) return
        lastRawEventLogAt[pkg] = now
        lastRawEventSignature[pkg] = signature

        dlog(
            "事件探针",
            "type=$typeName windowId=${event.windowId} eventClass=${eventClassName?.takeIf { it.isNotBlank() } ?: "(空)"}" +
                " text=[$eventText] desc=[$contentDescription]" +
                " sourceClass=${sourceClass.ifBlank { "(空)" }} sourceText=[$sourceText]" +
                " sourceId=${sourceViewId.ifBlank { "(空)" }}"
        )
    }

    private fun inspect(
        pkg: String,
        eventTypeName: String,
        attempt: Int,
        eventType: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        eventClassName: String? = null,
    ) {
        if (!isScreenInteractive()) {
            dlog("跳过", "[$pkg/$eventTypeName] 屏幕未点亮或已锁屏，不做识别")
            return
        }
        val recognitionRules = PaymentRulesStore.current(this).recognitionPolicy
        // 快记面板还开着时不重复弹窗/截图（否则 OCR 会把面板自身的文字也截进去）；
        // 但节点识别类 App（如支付宝）页面会先出原金额、再异步刷新优惠后的实付金额，
        // 面板已显示时继续读取节点，金额/优惠更新后在原面板上自动刷新，避免先记 1.9 再关掉重弹 1.4。
        if (quickOverlay?.isShowing == true) {
            if (quickOverlayPkg == pkg && !PaymentRecognitionPolicy.ocrFirst(pkg, recognitionRules)) {
                refreshShownOverlayFromNodes(pkg, eventClassName)
            }
            return
        }
        lastEventClassNameByPkg[pkg] = eventClassName

        // 微信 8.0.81+ 会清空无障碍节点，只能直接截图 OCR；
        // 支付宝可以正常读取无障碍节点，不能跳过节点直接截图，只有节点读取失败时才回退 OCR。
        if (PaymentRecognitionPolicy.ocrFirst(pkg, recognitionRules)) {
            if (pkg == WECHAT_PACKAGE) {
                // 微信内容变化事件非常频繁（聊天动画、视频播放进度等），只在页面切换时做一次主 OCR，
                // 再由 scheduleWeChatOcrRetry 做一次短延迟补拍，避免视频播放期间反复截图。
                val eventClassLabel = eventClassName?.takeIf { it.isNotBlank() } ?: "(空)"
                if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    dlog("页面", "[$eventTypeName][eventClass=$eventClassLabel] 微信内容变化不直接触发 OCR，等待页面切换")
                    return
                }
                val structure = collectPageStructure(pkg, eventClassName)
                val decision = PaymentPageGate.evaluate(pkg, structure, PaymentRulesStore.current(this).pageGate)
                dlog(
                    "微信核验",
                    "eventClass=$eventClassLabel | rootClass=${structure.rootClassName?.takeIf { it.isNotBlank() } ?: "(空)"} | " +
                        "nodes=${structure.nodeCount} | 节点类名=" +
                        if (structure.classNames.isEmpty() && structure.rootClassName.isNullOrBlank()) {
                            "全空(无障碍未暴露)"
                        } else {
                            "${structure.classNames.size}个[${structure.classNames.take(4).joinToString(",")}]"
                        } +
                        " | viewId=${structure.viewIds.size}个 | 判定=${decision.label} allowOcr=${decision.allowOcr}"
                )
                dlog("页面门禁", "微信页面判定=${decision.label} ${structure.debugSummary()}")
                if (!decision.allowOcr) return
                val scheduled = scheduleOcrCapture(
                    pkg,
                    eventTypeName,
                    "微信页面切换OCR",
                    strictWechatBillFields =
                        decision == PaymentPageGateDecision.ALLOW_WEBVIEW,
                )
                if (scheduled) {
                    scheduleWeChatOcrRetry(pkg, eventClassName)
                    return
                }
                dlog("OCR", "微信截图 OCR 不可用，退回无障碍节点读取")
            } else {
                val scheduled = scheduleOcrCapture(pkg, eventTypeName, "直接OCR")
                if (scheduled) return
                dlog("OCR", "截图 OCR 不可用，退回无障碍节点读取")
            }
        }

        val collectedNodes = collectTexts(pkg, eventClassName)
        val lines = collectedNodes.texts
        if (lines.isEmpty()) {
            if (PaymentRecognitionPolicy.ocrImmediatelyWhenNodesEmpty(pkg, recognitionRules)) {
                retryCounts.remove(pkg)
                dlog(
                    "页面",
                    "[$pkg/$eventTypeName] 页面无文字节点（淘宝纯图片/容器页），立即改用截图 OCR 兜底识别"
                )
                scheduleOcrCapture(pkg, eventTypeName, "淘宝节点为空兜底OCR")
                return
            }
            if (attempt < retryDelaysMs.size) {
                // 页面刚切换时窗口树可能还没就绪（微信容器常见），延迟重试几次
                val delay = retryDelaysMs[attempt]
                retryCounts[pkg] = attempt + 1
                val retry = Runnable {
                    retryRunnables.remove(pkg)
                    inspect(pkg, eventTypeName, attempt + 1, eventType, eventClassName)
                }
                retryRunnables[pkg] = retry
                handler.postDelayed(retry, delay)
                dlog(
                    "页面",
                    "[$pkg/$eventTypeName] 暂未读到文字节点，${delay}ms 后第 ${attempt + 2} 次重试"
                )
            } else {
                retryCounts.remove(pkg)
                if (PaymentRecognitionPolicy.ocrFallbackWhenNodesEmpty(pkg, recognitionRules)) {
                    val appName = PaymentWatchApps.find(pkg)?.label ?: pkg
                    dlog(
                        "页面",
                        "[$pkg/$eventTypeName] 重试 ${retryDelaysMs.size} 次仍无文字节点" +
                            "（$appName 当前页面节点为空），改用截图 OCR 兜底识别"
                    )
                    scheduleOcrCapture(pkg, eventTypeName, "节点为空兜底OCR")
                } else {
                    dlog(
                        "页面",
                        "[$pkg/$eventTypeName] 重试 ${retryDelaysMs.size} 次仍无文字节点：" +
                            "可能是该 App 对该账号/版本清空了无障碍节点，或页面是纯图片/小程序容器。" +
                            "可尝试：① 确认已允许「受限设置」并重启无障碍；② 换其他 App 验证；" +
                            "③ 用系统截图后手动记账兜底。"
                    )
                }
            }
            return
        }
        retryCounts.remove(pkg)
        if (PaymentWatchDebug.isEnabled(this)) {
            val structure = collectedNodes.structure
            dlog(
                "节点核验",
                "eventClass=${eventClassName?.takeIf { it.isNotBlank() } ?: "(空)"} | " +
                    "rootClass=${structure.rootClassName?.takeIf { it.isNotBlank() } ?: "(空)"} | " +
                    "nodes=${structure.nodeCount} | " +
                    "类名=${structure.classNames.take(6).joinToString(",")
                        .ifEmpty { "(空)" }} | " +
                    "viewId=${structure.viewIds.take(6).joinToString(",")
                        .ifEmpty { "(空)" }}"
            )
        }
        dlog(
            "页面",
            "[$pkg/$eventTypeName] 共 ${lines.size} 行: " +
                lines.joinToString(" | ").take(MAX_DEBUG_TEXT)
        )
        handleLines(
            pkg,
            eventTypeName,
            lines,
            "节点",
            allowOcrFallback = PaymentRecognitionPolicy.ocrFallbackOnNodeMiss(pkg, recognitionRules),
        )
    }

    /**
     * 支付宝节点文字里已经出现成功词/组合规则关键词，但节点解析没命中时，
     * 改用截屏 OCR 再走同一套规则（部分支付宝页面会合并标题和副文案节点，或读出异常文本）。
     */
    private fun shouldFallbackAlipayOcr(
        pkg: String,
        lines: List<String>,
        rules: PaymentRules,
    ): Boolean {
        if (pkg != ALIPAY_PACKAGE) return false
        val hasSuccessHint = rules.successMarkers.any { marker ->
            lines.any { it.contains(marker) }
        }
        if (hasSuccessHint) return true
        return rules.compositeRules.any { rule ->
            (rule.packageName.isNullOrBlank() || rule.packageName == pkg) &&
                rule.allOf.any { kw -> lines.any { it.contains(kw) } }
        }
    }

    private fun maybeFallbackAlipayOcr(
        pkg: String,
        eventTypeName: String,
        lines: List<String>,
        source: String,
        allowOcrFallback: Boolean,
        rules: PaymentRules,
    ) {
        if (!allowOcrFallback || source != "节点") return
        if (!shouldFallbackAlipayOcr(pkg, lines, rules)) return
        dlog("OCR", "[$eventTypeName] 支付宝节点未命中成功页，改用截图 OCR 兜底")
        scheduleOcrCapture(pkg, eventTypeName, "支付宝节点未命中兜底OCR")
    }

    /** 对收集到的页面文字（无障碍节点或 OCR）跑同一套付款成功页判定，并弹出原地快记面板。 */
    private fun handleLines(
        pkg: String,
        eventTypeName: String,
        lines: List<String>,
        source: String,
        allowOcrFallback: Boolean = false,
        strictWechatBillFields: Boolean = false,
    ) {
        if (!isScreenInteractive()) {
            dlog("跳过", "[$source/$eventTypeName] 屏幕未点亮或已锁屏，丢弃本次识别结果")
            return
        }
        PaymentRulesStore.maybeRefreshAsync(applicationContext)
        val rules = PaymentRulesStore.current(this)
        if (pkg == WECHAT_PACKAGE && source == "OCR") {
            val guard = PaymentOcrGuard.checkWechatOcr(lines, strictWechatBillFields, rules.ocrGuard)
            if (!guard.allowed) {
                dlog("页面门禁", "[$eventTypeName] 微信 OCR 已拦截：${guard.reason}")
                return
            }
            dlog("页面门禁", "[$eventTypeName] ${guard.reason}")
        }
        if (lines.size < 2) {
            dlog("结果", "[$source/$eventTypeName] 未命中成功页（文字行数不足 2 行）")
            maybeFallbackAlipayOcr(pkg, eventTypeName, lines, source, allowOcrFallback, rules)
            return
        }

        val pending = PaymentPendingCache.get(pkg)
        val candidate = try {
            PaymentPageAnalyzer.analyze(pkg, lines, rules, pending)
        } catch (e: Exception) {
            LoggerPlugin.warning(TAG, "分析页面文本失败: ${e.message}")
            dlog("异常", "分析页面文本失败: ${e.message}")
            null
        }
        if (candidate == null) {
            // 收银台 / 付款中页面只记下「谁、多少钱」，等随后出现的结果页再补全。
            try {
                val pendingCandidate = PaymentPageAnalyzer.sniffPending(pkg, lines, rules)
                if (pendingCandidate != null) {
                    PaymentPendingCache.remember(pendingCandidate)
                    dlog(
                        "收银台",
                        "[$source] 记下待支付上下文: ¥${pendingCandidate.amount} " +
                            "商户=${pendingCandidate.merchant ?: "-"} " +
                            "方式=${pendingCandidate.paymentMethod ?: "-"}（2 分钟内有效）"
                    )
                }
            } catch (_: Exception) {
            }
            dlog("结果", "[$source] 未命中成功页（${PaymentPageAnalyzer.diagnose(pkg, lines, rules)}）")
            maybeFallbackAlipayOcr(pkg, eventTypeName, lines, source, allowOcrFallback, rules)
            return
        }

        val sourceChannel = "识屏"
        // 节点识别以及支持节点的 App 的 OCR 兜底都等页面金额稳定；微信节点为空且成功页金额静态，直接弹。
        if (source == "节点" || pkg != WECHAT_PACKAGE) {
            scheduleCandidateShowAfterSettle(pkg, eventTypeName, candidate, source, rules)
        } else {
            showCandidate(pkg, eventTypeName, candidate, source, sourceChannel, rules)
        }
    }

    private fun candidateSettleKey(candidate: PaymentCandidate): String =
        "${candidate.amount}|${candidate.originalAmount}|${candidate.discountAmount}|" +
            "${candidate.merchant}|${candidate.tradeNo}|${candidate.matchedMarker}"

    /**
     * 节点识别到支付成功页后，不立刻弹窗：先等 [CANDIDATE_SETTLE_MS] 页面稳定，再重新读一次节点。
     *
     * 支付宝等 App 的支付成功页会先出现原金额（如 ¥1.9），0.5~1 秒后刷新成
     * 优惠后的实付金额（如 ¥1.4 优惠0.5）。如果首屏就弹窗，面板会一直停在 1.9，
     * 后续页面刷新又因为面板已显示而被跳过。
     *
     * 已经带优惠信息或交易单号的页面说明已是最终账单，直接弹窗；等待期间每次内容变化
     * 都会重新进入这里，候选变化时重新计时，最终用页面稳定后的金额弹窗。
     */
    private fun scheduleCandidateShowAfterSettle(
        pkg: String,
        eventTypeName: String,
        candidate: PaymentCandidate,
        source: String,
        rules: PaymentRules,
    ) {
        if (candidate.discountAmount != null || candidate.tradeNo != null) {
            cancelPendingCandidateShow(pkg)
            dlog(
                "结果",
                "[$eventTypeName] 页面已包含最终账单信息（优惠/交易单号），直接弹窗: " +
                    "${candidate.appLabel} ¥${candidate.amount}",
            )
            showCandidate(pkg, eventTypeName, candidate, source, "识屏", rules)
            return
        }
        val key = candidateSettleKey(candidate)
        val existing = pendingCandidateShows[pkg]
        if (existing != null && existing.key == key) {
            // 同一笔候选的重复事件不重置定时，避免页面持续有动画事件时永远不弹窗。
            return
        }
        cancelPendingCandidateShow(pkg)
        dlog(
            "结果",
            "[$eventTypeName] 识别到支付成功页 ¥${candidate.amount}，等待 ${CANDIDATE_SETTLE_MS}ms " +
                "确认页面金额已稳定（可能随后刷新优惠后金额）",
        )
        val runnable = Runnable {
            val pending = pendingCandidateShows[pkg]
            if (pending == null || pending.key != key) return@Runnable
            pendingCandidateShows.remove(pkg)
            if (!isScreenInteractive() || quickOverlay?.isShowing == true) return@Runnable
            val foreground = currentForegroundPackage()
            if (foreground != null && foreground != pkg) {
                dlog("结果", "[$eventTypeName] 等待金额稳定期间已切到 $foreground，放弃弹窗")
                return@Runnable
            }
            val latestRules = PaymentRulesStore.current(this@PaymentWatchService)
            val latestLines = try {
                collectTexts(pkg, lastEventClassNameByPkg[pkg]).texts
            } catch (_: Exception) {
                emptyList()
            }
            val latest = if (latestLines.isNotEmpty()) {
                try {
                    PaymentPageAnalyzer.analyze(pkg, latestLines, latestRules, PaymentPendingCache.get(pkg))
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
            val finalCandidate = latest ?: candidate
            if (latest != null && latest.amount != candidate.amount) {
                dlog(
                    "结果",
                    "[$eventTypeName] 页面稳定后金额已更新: ¥${candidate.amount} -> ¥${latest.amount} " +
                        "原价=${latest.originalAmount ?: "-"} 优惠=${latest.discountAmount ?: "-"}",
                )
            }
            showCandidate(pkg, eventTypeName, finalCandidate, source, "识屏", latestRules)
        }
        pendingCandidateShows[pkg] = PendingCandidateShow(key, runnable)
        handler.postDelayed(runnable, CANDIDATE_SETTLE_MS)
    }

    /**
     * 快记面板已显示时，若节点页面（如支付宝成功页）随后异步刷新出优惠后金额，
     * 直接在原面板上替换为更完整的识别结果，避免用户看到旧金额 1.9 还要关掉重弹 1.4。
     */
    private fun refreshShownOverlayFromNodes(pkg: String, eventClassName: String?) {
        try {
            val rules = PaymentRulesStore.current(this)
            val lines = collectTexts(pkg, eventClassName).texts
            if (lines.size < 2) return
            val updated = PaymentPageAnalyzer.analyze(pkg, lines, rules, PaymentPendingCache.get(pkg)) ?: return
            val shown = quickOverlayCandidate ?: return
            if (!isBetterRefreshCandidate(shown, updated)) return
            // 用户已经手动改过金额时，不能被页面刷新覆盖。
            if (quickOverlay?.isAmountManuallyChanged == true) {
                dlog("结果", "[内容变化] 用户已手动修改金额，忽略页面刷新: ¥${updated.amount}")
                return
            }
            val existing = quickOverlayExistingRecord
            dlog(
                "结果",
                "[内容变化] 现场面板金额/优惠已更新: ¥${shown.amount} -> ¥${updated.amount} " +
                    "原价=${updated.originalAmount ?: "-"} 优惠=${updated.discountAmount ?: "-"}，自动刷新面板",
            )
            showCandidate(
                pkg = pkg,
                eventTypeName = "内容变化",
                candidate = updated,
                source = "节点",
                sourceChannel = "识屏",
                rules = rules,
                hasExistingRecord = existing,
                skipDedup = true,
            )
        } catch (_: Exception) {
        }
    }

    /** 判断页面刷新后的候选是否比当前面板更完整（例如新出现优惠/实付金额，或补全了商户/单号）。 */
    private fun isBetterRefreshCandidate(shown: PaymentCandidate, updated: PaymentCandidate): Boolean {
        val shownHasDiscount = shown.discountAmount != null && shown.discountAmount!! > 0
        val updatedHasDiscount = updated.discountAmount != null && updated.discountAmount!! > 0
        val shownHasOriginal = shown.originalAmount != null
        val updatedHasOriginal = updated.originalAmount != null
        // 1) 优惠后金额出现且与当前不同：核心场景，如 1.9 -> 实付 1.4 / 优惠 0.5。
        if ((updatedHasDiscount || updatedHasOriginal) &&
            Math.abs(updated.amount - shown.amount) > 0.005
        ) return true
        // 2) 金额不变但原来没有优惠信息，现在补全了优惠/原价。
        if (!shownHasDiscount && (updatedHasDiscount || updatedHasOriginal)) return true
        // 3) 金额相同但补全了商户、交易单号等用于备注和查重的信息。
        if (Math.abs(updated.amount - shown.amount) <= 0.005) {
            val merchantImproved = shown.merchant.isNullOrBlank() && !updated.merchant.isNullOrBlank()
            val tradeNoImproved = shown.tradeNo.isNullOrBlank() && !updated.tradeNo.isNullOrBlank()
            if (merchantImproved || tradeNoImproved) return true
        }
        return false
    }

    /** 去重通过后弹出原地快记面板；识屏与通知两个通道共用。 */
    private fun showCandidate(
        pkg: String,
        eventTypeName: String,
        candidate: PaymentCandidate,
        source: String,
        sourceChannel: String,
        rules: PaymentRules,
        confirmedDuplicate: Boolean = false,
        hasExistingRecord: Boolean = false,
        skipDedup: Boolean = false,
    ) {
        if (!isScreenInteractive()) {
            dlog("跳过", "[$source/$eventTypeName] 屏幕未点亮或已锁屏，取消本次弹窗")
            return
        }
        cancelPendingCandidateShow(pkg)
        val dismissKey = PaymentPageDismissTracker.keyFor(candidate)
        if (!confirmedDuplicate &&
            pageDismissTracker.isDismissedOnCurrentPage(candidate.packageName, dismissKey)
        ) {
            dlog(
                "去重",
                "当前页面已关闭/忽略且页面未变化，不重复弹窗: " +
                    "${candidate.appLabel} ¥${candidate.amount} 商户=${candidate.merchant ?: "-"}",
            )
            return
        }
        dlog(
            "结果",
            "[$source/$eventTypeName] 命中成功页: ${candidate.appLabel} ¥${candidate.amount} " +
                "商户=${candidate.merchant ?: "-"} 标记=${candidate.matchedMarker} " +
                "单号=${candidate.tradeNo ?: "-"} 原价=${candidate.originalAmount ?: "-"} " +
                "优惠=${candidate.discountAmount ?: "-"} 通道=$sourceChannel"
        )

        if (skipDedup) {
            // 已在当前页面弹过面板，只是页面金额/优惠刷新后原地重建面板：不重复查重、不重复登记冷却。
        } else if (!confirmedDuplicate) {
            val denyReason = PaymentWatchStore.checkDeny(this, candidate, sourceChannel)
            if (denyReason != null) {
                dlog("去重", "跳过弹窗: $denyReason")
                return
            }
            // 数据库关联查重优先级：交易单号/订单号 → 同应用+同时间+同金额 → 同应用同商户 → OCR 页面指纹（最低）；
            // 同金额同日但上述条件都对不上的记录，不算同一笔，仍会弹窗。
            val effectiveAtMs = candidate.occurredAtMs ?: System.currentTimeMillis()
            val match = try {
                PaymentQuickRecordStore.findRelatedTransaction(this, candidate, effectiveAtMs)
            } catch (_: Exception) {
                null
            }
            if (match != null) {
                val dateText = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                    .format(java.util.Date(effectiveAtMs))
                if (match.isToday) {
                    PaymentWatchStore.markExistingRecordCooldown(this, candidate)
                    dlog(
                        "去重",
                        "当天数据库已有相关记录（¥${candidate.amount} · $dateText ×${match.count} · ${match.matchReason}），90 秒内静默跳过"
                    )
                    return
                }
                dlog(
                    "去重",
                    "隔天再次打开已记账界面：数据库已有相关记录" +
                        "（¥${candidate.amount} · $dateText ×${match.count} · ${match.matchReason}），等待用户确认是否继续记录"
                )
                PaymentWatchStore.markShown(this, candidate, sourceChannel)
                showDuplicateConfirm(
                    pkg = pkg,
                    eventTypeName = eventTypeName,
                    candidate = candidate,
                    source = source,
                    sourceChannel = sourceChannel,
                    rules = rules,
                    occurredAtMs = effectiveAtMs,
                    match = match,
                )
                return
            }
            // 数据库里没有相同金额和日期的记录时，无论页面是当天还是历史账单都弹出快记面板；
            // 确定要展示时才登记冷却，避免静默跳过却误占 90 秒去重窗口。
            PaymentWatchStore.markShown(this, candidate, sourceChannel)
        }
        PaymentPendingCache.clear(pkg)
        // 新识别已由原地快记面板接管；避免旧版本遗留草稿在 App 回到前台时自动打开记账页。
        PaymentWatchStore.clearPending(this)
        pendingNotificationFallback?.let { handler.removeCallbacks(it) }
        pendingNotificationFallback = null

        LoggerPlugin.info(
            TAG,
            "识别到付款成功页: ${candidate.appLabel} ¥${candidate.amount} " +
                "商户=${candidate.merchant ?: "-"} 标记=${candidate.matchedMarker} 来源=$source"
        )

        val loadResult = PaymentQuickRecordStore.load(this, candidate)
        val data = loadResult.data
        if (data == null) {
            dlog(
                "快记",
                "未读取到 BeeCount 数据库/账本：${loadResult.error ?: "未知原因"}；" +
                    "路径=${loadResult.dbPath ?: "-"}。仍在当前页面显示原地面板，不跳转 App"
            )
        }

        val ledgerName = data?.ledgers?.firstOrNull { it.id == data.selectedLedgerId }?.name ?: "-"
        val detectedAtMs = System.currentTimeMillis()
        val happenedAtMs = candidate.occurredAtMs ?: PaymentQuickRecordOverlay.resolveHappenedAtMs(candidate.rawText, detectedAtMs)
        val autoCategory = data?.let { d ->
            PaymentCategoryMatcher.match(d.categories, candidate, rules)?.let { base ->
                PaymentCategoryMatcher.refineByTime(d.categories, base, happenedAtMs, rules)
            }
        }
        dlog(
            "分类",
            if (autoCategory != null) {
                val timeHint = autoCategory.timeRule?.let { "，${it.start}–${it.end} 时段" }.orEmpty()
                "自动分类=${autoCategory.categoryName}（命中「${autoCategory.keyword}」$timeHint）"
            } else {
                "未命中自动分类规则，沿用上次分类"
            }
        )
        val sourceLabel = when {
            sourceChannel == "通知" -> "通知识别"
            source == "OCR" -> "OCR识别"
            else -> "节点识别"
        }
        dlog(
            "弹窗",
            "显示原地快记底部面板（$sourceLabel）: ${candidate.appLabel} ¥${candidate.amount} " +
                "商户=${candidate.merchant ?: "-"} 默认账本=$ledgerName " +
                "分类=${data?.categories?.size ?: 0} 个 账户=${data?.accounts?.size ?: 0} 个"
        )

        quickOverlay?.dismiss(notifyDismissed = false)
        val signature = PaymentWatchStore.signature(candidate)
        val panel = PaymentQuickRecordOverlay(
            context = this,
            data = data,
            candidate = candidate,
            detectedAtMs = detectedAtMs,
            sourceLabel = sourceLabel,
            rules = rules,
            loadError = loadResult.error,
            onSaved = { summary ->
                quickOverlay = null
                quickOverlayPkg = null
                quickOverlayCandidate = null
                quickOverlayExistingRecord = false
                PaymentPendingCache.clear(candidate.packageName)
                dlog("操作", "已点「保存账单」：直接写入数据库，未跳转 App: $summary")
                PaymentWatchStore.recordNativeSave(this, summary, candidate.appLabel, candidate.amount)
                PaymentKeepAliveService.refresh(this)
                try {
                    Toast.makeText(this, "已保存账单：$summary", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                }
            },
            onDismissed = {
                val existingRecord = hasExistingRecord
                quickOverlay = null
                quickOverlayPkg = null
                quickOverlayCandidate = null
                quickOverlayExistingRecord = false
                PaymentPendingCache.clear(candidate.packageName)
                // 用户没有点保存：撤销展示登记。数据库无记录时只保留 5 秒短冷却吞掉
                // 关闭面板引发的当次事件，下次重新显示页面必须再次弹窗；
                // 数据库已有记录时使用 90 秒冷却，避免反复确认同一笔已入账订单。
                PaymentWatchStore.clearShown(this, candidate)
                PaymentWatchStore.markDismissed(this, signature, existingRecord)
                pageDismissTracker.markDismissed(
                    candidate.packageName,
                    dismissKey,
                    lastEventClassNameByPkg[candidate.packageName],
                )
                cancelPendingForDismissedPage(candidate.packageName)
                dlog(
                    "操作",
                    if (existingRecord) {
                        "已有数据库记录，快记面板关闭后进入 90 秒冷却；页面未变化不再重复弹窗"
                    } else {
                        "快记面板关闭但未保存，页面未变化前不再重复弹窗；切换页面后会重新识别"
                    }
                )
            },
        )
        quickOverlay = panel
        quickOverlayPkg = candidate.packageName
        quickOverlayCandidate = candidate
        quickOverlayExistingRecord = hasExistingRecord
        try {
            panel.show()
        } catch (e: Exception) {
            quickOverlay = null
            quickOverlayPkg = null
            quickOverlayCandidate = null
            quickOverlayExistingRecord = false
            LoggerPlugin.warning(TAG, "显示原地快记面板失败: ${e.message}")
            dlog("异常", "显示原地快记面板失败: ${e.javaClass.simpleName}: ${e.message}")
            try {
                Toast.makeText(this, "快记面板显示失败，请查看调试日志", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
            }
        }
    }

    /** 隔天再次打开已记账订单：弹出「已有相同金额和日期的记录，是否记录」确认窗。 */
    private fun showDuplicateConfirm(
        pkg: String,
        eventTypeName: String,
        candidate: PaymentCandidate,
        source: String,
        sourceChannel: String,
        rules: PaymentRules,
        occurredAtMs: Long,
        match: ExistingTransactionMatch,
    ) {
        if (!isScreenInteractive()) {
            dlog("跳过", "[$source/$eventTypeName] 屏幕未点亮或已锁屏，取消重复记录确认窗")
            return
        }
        if (duplicateConfirmOverlay != null) return
        if (quickOverlay?.isShowing == true) return
        val overlay = PaymentDuplicateConfirmOverlay(
            context = this,
            candidate = candidate,
            match = match,
            occurredAtMs = occurredAtMs,
            onConfirm = {
                duplicateConfirmOverlay = null
                dlog("操作", "用户确认继续记录：已有相同金额和日期的记录")
                showCandidate(
                    pkg = pkg,
                    eventTypeName = eventTypeName,
                    candidate = candidate,
                    source = source,
                    sourceChannel = sourceChannel,
                    rules = rules,
                    confirmedDuplicate = true,
                    hasExistingRecord = true,
                )
            },
            onCancel = {
                duplicateConfirmOverlay = null
                dlog("操作", "用户取消：已有相同金额和日期的记录，90 秒内不再重复确认")
                PaymentWatchStore.clearShown(this, candidate)
                PaymentWatchStore.markDismissed(
                    this,
                    PaymentWatchStore.signature(candidate),
                    existingRecord = true,
                )
                pageDismissTracker.markDismissed(
                    candidate.packageName,
                    PaymentPageDismissTracker.keyFor(candidate),
                    lastEventClassNameByPkg[candidate.packageName],
                )
                cancelPendingForDismissedPage(candidate.packageName)
            },
        )
        duplicateConfirmOverlay = overlay
        if (!overlay.show()) {
            duplicateConfirmOverlay = null
            dlog("异常", "显示重复记录确认窗失败")
        }
    }

    // ---- 支付通知补充通道 ----

    private fun onNotificationCandidate(pkg: String, title: String, text: String) {
        if (!isScreenInteractive()) {
            dlog("通知", "[$pkg] 屏幕未点亮或已锁屏，暂不弹窗")
            return
        }
        if (quickOverlay?.isShowing == true) return
        PaymentRulesStore.maybeRefreshAsync(applicationContext)
        val rules = PaymentRulesStore.current(this)
        val candidate = try {
            PaymentNotificationParser.parse(pkg, title, text, rules)
        } catch (e: Exception) {
            dlog("异常", "解析支付通知失败: ${e.message}")
            null
        }
        if (candidate == null) {
            dlog("通知", "[$pkg] 非已完成消费通知，已跳过: ${title.take(24)} | ${text.take(60)}")
            return
        }
        dlog(
            "通知",
            "[$pkg] 通知解析命中: ¥${candidate.amount} 商户=${candidate.merchant ?: "-"} " +
                "单号=${candidate.tradeNo ?: "-"} 标题=$title"
        )
        // 当前就在对应支付 App 页面时，先按该 App 的识别优先级跑一遍页面识别：
        // 微信直接 OCR，支付宝优先节点、节点未命中再 OCR；没命中再回退通知解析结果，
        // 避免同一笔先弹一个信息较少的通知面板。
        val foreground = currentForegroundPackage()
        if (foreground == pkg) {
            inspect(pkg, "通知", 0)
            pendingNotificationFallback?.let { handler.removeCallbacks(it) }
            val fallbackStartedAt = System.currentTimeMillis()
            // 页面 OCR 仍在进行（或 OCR 候选正在等金额稳定）时先不弹通知结果：
            // 微信支付通知通常不带商户（例如页面显示「董生」但通知只有「微信支付」），
            // 等 OCR 出结果后优先用信息更全的页面识别结果；OCR 未命中再回退通知解析。
            val fallback = object : Runnable {
                override fun run() {
                    if (pendingNotificationFallback !== this) return
                    if (!isScreenInteractive()) {
                        pendingNotificationFallback = null
                        dlog("通知", "[$pkg] 屏幕未点亮或已锁屏，取消通知兜底弹窗")
                        return
                    }
                    if (quickOverlay?.isShowing == true) {
                        pendingNotificationFallback = null
                        dlog("通知", "页面识别或另一通道已接管本笔，取消通知兜底弹窗")
                        return
                    }
                    val pageWorkPending = ocrInFlight || pendingOcrStart != null ||
                        pendingCandidateShows.containsKey(pkg)
                    if (pageWorkPending &&
                        System.currentTimeMillis() - fallbackStartedAt < NOTIFICATION_OCR_WAIT_MAX_MS
                    ) {
                        handler.postDelayed(this, NOTIFICATION_OCR_POLL_MS)
                        return
                    }
                    pendingNotificationFallback = null
                    if (pageWorkPending) {
                        dlog("通知", "等待页面 OCR 超过 ${NOTIFICATION_OCR_WAIT_MAX_MS}ms，先用通知结果弹窗")
                    } else {
                        dlog("通知", "页面 OCR 未命中，回退通知解析结果弹窗")
                    }
                    showCandidate(pkg, "通知", candidate, "通知", "通知", rules)
                }
            }
            pendingNotificationFallback = fallback
            handler.postDelayed(fallback, NOTIFICATION_FALLBACK_DELAY_MS)
            return
        }
        showCandidate(pkg, "通知", candidate, "通知", "通知", rules)
    }

    /** 当前前台应用包名（优先活动窗口，读不到再取最上层应用窗口）。 */
    private fun currentForegroundPackage(): String? {
        return try {
            rootInActiveWindow?.packageName?.toString()?.takeIf { it.isNotBlank() }
                ?: windows?.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    ?.root?.packageName?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    // ---- 微信截图 OCR（直接识别；节点为空时也作为兜底） ----

    /** @return 是否已排队截图；false 表示当前设备/权限不支持，调用方可继续走节点读取。 */
    private fun scheduleOcrCapture(
        pkg: String,
        eventTypeName: String,
        reason: String,
        strictWechatBillFields: Boolean = false,
    ): Boolean {
        if (!isScreenInteractive()) {
            dlog("OCR", "屏幕未点亮或已锁屏，跳过截图 OCR")
            return true
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            dlog("OCR", "当前系统低于 Android 11，不支持无障碍 takeScreenshot，无法 OCR")
            return false
        }
        if (ocrInFlight) {
            dlog("OCR", "上一次截图 OCR 尚未完成，跳过本次")
            return true
        }
        val now = System.currentTimeMillis()
        if (now - lastOcrStartedAt < OCR_MIN_INTERVAL_MS) {
            dlog("OCR", "距上次截图不足 ${OCR_MIN_INTERVAL_MS}ms，跳过本次")
            return true
        }
        val capabilities = try {
            serviceInfo?.capabilities ?: 0
        } catch (_: Exception) {
            0
        }
        if (capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT == 0) {
            dlog(
                "OCR",
                "当前无障碍服务未获得截图能力（canTakeScreenshot）：" +
                    "请重新安装新版 APK 后在系统设置里关开一次「蜜蜂记账」"
            )
            return false
        }
        ocrInFlight = true
        lastOcrStartedAt = now
        val generation = ++ocrGeneration
        dlog("OCR", "[$reason] 等待 ${OCR_SETTLE_MS}ms 页面稳定后截屏")

        // 截图前临时隐藏调试日志窗，避免把日志文字识别进去
        val hadDebugOverlay = debugOverlay?.isShowing == true
        if (hadDebugOverlay) {
            debugOverlay?.dismiss()
            ocrDebugOverlayHidden = true
        }

        val start = Runnable {
            pendingOcrStart = null
            startOcrCapture(pkg, eventTypeName, hadDebugOverlay, generation, strictWechatBillFields)
        }
        pendingOcrStart = start
        handler.postDelayed(start, OCR_SETTLE_MS)
        return true
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun startOcrCapture(
        pkg: String,
        eventTypeName: String,
        hadDebugOverlay: Boolean,
        generation: Int,
        strictWechatBillFields: Boolean = false,
    ) {
        if (generation != ocrGeneration) return
        if (!isScreenInteractive()) {
            ocrInFlight = false
            restoreDebugOverlay(hadDebugOverlay)
            dlog("OCR", "截屏前屏幕已熄灭/锁屏，放弃本次 OCR")
            return
        }
        // 截屏前确认前台仍是目标 App，避免在 450ms 稳定等待期间用户切走而把别页文字记进来。
        val foreground = currentForegroundPackage()
        if (foreground != null && foreground != pkg) {
            ocrInFlight = false
            restoreDebugOverlay(hadDebugOverlay)
            dlog("OCR", "截屏前前台已切换到 $foreground（期望 $pkg），放弃本次 OCR")
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        var bitmap: Bitmap? = null
                        try {
                            val buffer = screenshot.hardwareBuffer
                            val wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            bitmap = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            buffer.close()
                        } catch (e: Exception) {
                            dlog("OCR", "截图转位图失败: ${e.message}")
                        }
                        if (generation != ocrGeneration) {
                            bitmap?.recycle()
                            return
                        }
                        if (bitmap == null) {
                            ocrInFlight = false
                            restoreDebugOverlay(hadDebugOverlay)
                            dlog("OCR", "截图为空，放弃本次 OCR")
                            return
                        }
                        if (!isScreenInteractive()) {
                            bitmap.recycle()
                            ocrInFlight = false
                            restoreDebugOverlay(hadDebugOverlay)
                            dlog("OCR", "截图完成时屏幕已熄灭/锁屏，丢弃本次 OCR")
                            return
                        }
                        dlog("OCR", "已截屏 ${bitmap.width}x${bitmap.height}，开始本地 OCR 识别…")
                        val ocr = screenOcr ?: PaymentScreenOcr(this@PaymentWatchService).also { screenOcr = it }
                        ocr.recognize(
                            bitmap,
                            onSuccess = { lines ->
                                if (generation != ocrGeneration) return@recognize
                                ocrInFlight = false
                                restoreDebugOverlay(hadDebugOverlay)
                                if (!isScreenInteractive()) {
                                    dlog("OCR", "[$pkg/$eventTypeName] OCR 完成时屏幕已熄灭/锁屏，丢弃识别结果")
                                    return@recognize
                                }
                                val cleaned = lines
                                    .map { cleanLine(it) }
                                    .filter { it.isNotEmpty() }
                                if (cleaned.isEmpty()) {
                                    dlog(
                                        "OCR",
                                        "[$pkg/$eventTypeName] OCR 没有识别到任何文字" +
                                            "（截图可能全黑/被应用遮挡，或页面没有可识别文字）"
                                    )
                                } else {
                                    dlog(
                                        "OCR",
                                        "[$pkg/$eventTypeName] OCR 识别到 ${cleaned.size} 行: " +
                                            cleaned.joinToString(" | ").take(MAX_DEBUG_TEXT)
                                    )
                                    handleLines(
                                        pkg,
                                        eventTypeName,
                                        cleaned,
                                        "OCR",
                                        strictWechatBillFields = strictWechatBillFields,
                                    )
                                }
                            },
                            onError = { message ->
                                if (generation != ocrGeneration) return@recognize
                                ocrInFlight = false
                                restoreDebugOverlay(hadDebugOverlay)
                                dlog("OCR", "[$pkg/$eventTypeName] $message")
                            },
                        )
                    }

                    override fun onFailure(errorCode: Int) {
                        if (generation != ocrGeneration) return
                        ocrInFlight = false
                        restoreDebugOverlay(hadDebugOverlay)
                        dlog(
                            "OCR",
                            "[$pkg/$eventTypeName] 截图失败 code=$errorCode（${screenshotErrorName(errorCode)}）"
                        )
                    }
                },
            )
        } catch (e: Exception) {
            if (generation != ocrGeneration) return
            ocrInFlight = false
            restoreDebugOverlay(hadDebugOverlay)
            dlog("OCR", "发起截图异常: ${e.message}")
        }
    }

    private fun scheduleWeChatOcrRetry(
        pkg: String,
        eventClassName: String? = null,
    ) {
        wechatOcrRetry?.let { handler.removeCallbacks(it) }
        val token = ++wechatOcrRetryToken
        val retry = Runnable {
            wechatOcrRetry = null
            if (token != wechatOcrRetryToken) return@Runnable
            if (!isScreenInteractive() || quickOverlay?.isShowing == true) return@Runnable
            if (currentForegroundPackage() != pkg) return@Runnable
            val structure = collectPageStructure(pkg, eventClassName)
            val decision = PaymentPageGate.evaluate(pkg, structure, PaymentRulesStore.current(this).pageGate)
            val eventClassLabel = eventClassName?.takeIf { it.isNotBlank() } ?: "(空)"
            dlog(
                "微信核验",
                "[补拍前] eventClass=$eventClassLabel | nodes=${structure.nodeCount} | 节点类名=" +
                    if (structure.classNames.isEmpty() && structure.rootClassName.isNullOrBlank()) {
                        "全空(无障碍未暴露)"
                    } else {
                        "${structure.classNames.size}个"
                    } +
                    " | 判定=${decision.label} allowOcr=${decision.allowOcr}"
            )
            if (!decision.allowOcr) {
                dlog("页面门禁", "微信补拍前页面已切换为 ${decision.label}，跳过")
                return@Runnable
            }
            val scheduled = scheduleOcrCapture(
                pkg,
                "页面补拍",
                "微信页面稳定补拍OCR",
                strictWechatBillFields =
                    decision == PaymentPageGateDecision.ALLOW_WEBVIEW,
            )
            dlog(
                "OCR",
                if (scheduled) "微信页面稳定补拍已排队" else "微信页面补拍 OCR 不可用",
            )
        }
        wechatOcrRetry = retry
        handler.postDelayed(retry, WECHAT_OCR_RETRY_DELAY_MS)
    }

    /** 读取当前窗口的非文本结构（类名/viewId/控件类型），不收集文字，用于 OCR 前的页面来源门禁。 */
    private fun collectPageStructure(
        pkg: String,
        eventClassName: String?,
    ): PaymentPageStructure {
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            val active = rootInActiveWindow
            if (active != null && active.packageName?.toString() == pkg) {
                roots.add(active)
            }
        } catch (_: Exception) {
        }
        if (roots.isEmpty()) {
            try {
                val windowList = windows ?: emptyList()
                for (w in windowList) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = w.root ?: continue
                    if (r.packageName?.toString() == pkg) roots.add(r)
                    if (roots.size >= 2) break
                }
            } catch (_: Exception) {
            }
        }
        val rootClass = try {
            roots.firstOrNull()?.className?.toString()
        } catch (_: Exception) {
            null
        }
        if (roots.isEmpty()) {
            return PaymentPageStructure(
                packageName = pkg,
                eventClassName = eventClassName,
                rootClassName = rootClass,
                nodeCount = 0,
            )
        }

        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels.coerceAtLeast(1)
        val screenHeight = metrics.heightPixels.coerceAtLeast(1)
        val screenArea = screenWidth.toLong() * screenHeight.toLong()

        val classNames = LinkedHashSet<String>()
        val viewIds = LinkedHashSet<String>()
        var nodeCount = 0
        var fullScreenMedia = false
        var hasChatInput = false
        var hasMediaControl = false

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (i in roots.indices.reversed()) stack.addLast(roots[i])
        while (stack.isNotEmpty() && nodeCount < MAX_NODES) {
            val node = stack.removeLast()
            nodeCount++
            val fullClass = try {
                node.className?.toString()
            } catch (_: Exception) {
                null
            }
            val simpleClass = fullClass?.substringAfterLast('.').orEmpty().lowercase()
            if (!fullClass.isNullOrBlank() && classNames.size < 80) classNames.add(fullClass)
            val viewId = try {
                node.viewIdResourceName
            } catch (_: Exception) {
                null
            }
            val idLower = viewId?.lowercase().orEmpty()
            if (!viewId.isNullOrBlank() && viewIds.size < 120) viewIds.add(viewId)

            if (simpleClass in MEDIA_CONTAINER_CLASSES) {
                fullScreenMedia = true
            } else if (simpleClass == "imageview") {
                val rect = Rect()
                try {
                    node.getBoundsInScreen(rect)
                } catch (_: Exception) {
                }
                val area = rect.width().toLong() * rect.height().toLong()
                val widthRatio = rect.width().toFloat() / screenWidth
                val heightRatio = rect.height().toFloat() / screenHeight
                if (area >= (screenArea * 0.45).toLong() &&
                    widthRatio >= 0.65f && heightRatio >= 0.35f
                ) {
                    fullScreenMedia = true
                }
            }
            if (simpleClass.contains("seekbar") || idLower.contains("seekbar") ||
                idLower.contains("video_progress") || idLower.contains("player_progress")
            ) {
                hasMediaControl = true
            }
            val editable = try {
                node.isEditable
            } catch (_: Exception) {
                false
            }
            if (editable || simpleClass.contains("edittext")) {
                hasChatInput = true
            }

            val childCount = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (i in childCount - 1 downTo 0) {
                val child = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                } ?: continue
                stack.addLast(child)
            }
        }

        return PaymentPageStructure(
            packageName = pkg,
            eventClassName = eventClassName,
            rootClassName = rootClass,
            nodeCount = nodeCount,
            classNames = classNames,
            viewIds = viewIds,
            fullScreenMedia = fullScreenMedia,
            hasChatInput = hasChatInput,
            hasMediaControl = hasMediaControl,
        )
    }

    private fun createDebugOverlay(): PaymentDebugOverlay =
        PaymentDebugOverlay(this) {
            // 点悬浮窗的 ✕ 等同关闭调试模式，避免设置页开关仍显示开启
            PaymentWatchDebug.setEnabled(this, false)
            debugOverlay = null
            debugOverlaySuppressed = false
        }.also { debugOverlay = it }

    private fun restoreDebugOverlay(hadDebugOverlay: Boolean) {
        if (hadDebugOverlay) ocrDebugOverlayHidden = false
        if (!hadDebugOverlay || debugOverlaySuppressed) return
        if (!PaymentWatchDebug.isEnabled(this)) return
        try {
            val existing = debugOverlay ?: createDebugOverlay()
            existing.show()
        } catch (_: Exception) {
        }
    }

    private fun screenshotErrorName(code: Int): String = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "两次截图间隔过短"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "无效的显示设备"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> "无效窗口"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "无无障碍访问权限"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "安全窗口禁止截图"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "内部错误"
        else -> "未知错误"
    }

    private data class CollectedNodeTexts(
        val texts: List<String>,
        val structure: PaymentPageStructure,
    )

    /** 从当前活动窗口（或同包名应用窗口）按屏幕顺序收集节点文本。 */
    private fun collectTexts(
        pkg: String,
        eventClassName: String? = null,
    ): CollectedNodeTexts {
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            val active = rootInActiveWindow
            if (active != null && active.packageName?.toString() == pkg) {
                roots.add(active)
            }
        } catch (_: Exception) {
        }
        if (roots.isEmpty()) {
            try {
                val windowList = windows ?: emptyList()
                for (w in windowList) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = w.root ?: continue
                    if (r.packageName?.toString() == pkg) roots.add(r)
                    if (roots.size >= 2) break
                }
                if (roots.isNotEmpty()) {
                    dlog("窗口", "rootInActiveWindow 不可用，改从同包名应用窗口读取（${roots.size} 个）")
                }
            } catch (_: Exception) {
            }
        }
        if (roots.isEmpty()) {
            dlog(
                "窗口",
                "未获取到 [$pkg] 的应用窗口根节点。${describeWindows()} " +
                    "（页面可能是 WebView/Flutter/小程序，或系统敏感节点被屏蔽）"
            )
            return CollectedNodeTexts(
                texts = emptyList(),
                structure = PaymentPageStructure(
                    packageName = pkg,
                    eventClassName = eventClassName,
                    nodeCount = 0,
                ),
            )
        }

        val rootClassName = try {
            roots.firstOrNull()?.className?.toString()
        } catch (_: Exception) {
            null
        }
        val classNames = LinkedHashSet<String>()
        val viewIds = LinkedHashSet<String>()
        val out = ArrayList<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (i in roots.indices.reversed()) stack.addLast(roots[i])

        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_NODES) {
            val node = stack.removeLast()
            visited++
            appendNodeText(node, out)
            try {
                node.className?.toString()?.takeIf { it.isNotBlank() }?.let {
                    if (classNames.size < 40) classNames.add(it)
                }
                node.viewIdResourceName?.takeIf { it.isNotBlank() }?.let {
                    if (viewIds.size < 80) viewIds.add(it)
                }
            } catch (_: Exception) {
            }
            val childCount = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (i in childCount - 1 downTo 0) {
                val child = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                } ?: continue
                stack.addLast(child)
            }
        }
        if (out.isEmpty()) {
            val rootDesc = roots.joinToString(";") { r ->
                val sensitive = try {
                    if (android.os.Build.VERSION.SDK_INT >= 34) r.isAccessibilityDataSensitive else false
                } catch (_: Throwable) {
                    false
                }
                "${r.className}@${r.packageName} sensitive=$sensitive"
            }
            dlog(
                "窗口",
                "[$pkg] 遍历 $visited 个节点但没有任何文本/描述（root=$rootDesc；" +
                    "可能被微信等 App 清空节点信息，或内容只在图片里）"
            )
        }
        return CollectedNodeTexts(
            texts = out,
            structure = PaymentPageStructure(
                packageName = pkg,
                eventClassName = eventClassName,
                rootClassName = rootClassName,
                nodeCount = visited,
                classNames = classNames,
                viewIds = viewIds,
            ),
        )
    }

    /** 输出当前所有窗口的类型/包名/根类名，用于判断是“窗口未就绪”还是“节点被清空”。 */
    private fun describeWindows(): String {
        return try {
            val list = windows ?: return "windows=null"
            if (list.isEmpty()) return "windows=0"
            val sb = StringBuilder("windows=${list.size}: ")
            list.take(6).forEachIndexed { i, w ->
                if (i > 0) sb.append(" | ")
                val rootPkg = try {
                    w.root?.packageName?.toString()
                } catch (_: Exception) {
                    null
                }
                val rootClass = try {
                    w.root?.className?.toString()
                } catch (_: Exception) {
                    null
                }
                sb.append("type=${w.type},pkg=$rootPkg,root=$rootClass")
            }
            sb.toString()
        } catch (e: Exception) {
            "窗口枚举失败: ${e.message}"
        }
    }

    private fun appendNodeText(node: AccessibilityNodeInfo, out: MutableList<String>) {
        try {
            // 输入框、密码框不读（支付密码页、验证码页会大量出现）
            if (node.isEditable || node.isPassword) return
            val text = node.text?.toString()?.let(::cleanLine)
            if (!text.isNullOrEmpty() && out.lastOrNull() != text) out.add(text)
            val desc = node.contentDescription?.toString()?.let(::cleanLine)
            if (!desc.isNullOrEmpty() && desc != text && out.lastOrNull() != desc) out.add(desc)
        } catch (_: Exception) {
        }
    }

    private fun cleanLine(raw: String): String {
        val s = raw.replace('\u00A0', ' ').replace(Regex("""\s+"""), " ").trim()
        return if (s.length > MAX_LINE_LENGTH) s.substring(0, MAX_LINE_LENGTH) else s
    }

    private fun isScreenInteractive(): Boolean {
        return try {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            power.isInteractive && !keyguard.isKeyguardLocked
        } catch (_: Exception) {
            true
        }
    }

    private fun cleanup() {
        unregisterScreenReceiver()
        pendingOcrStart?.let { handler.removeCallbacks(it) }
        pendingOcrStart = null
        ocrGeneration++
        duplicateConfirmOverlay?.dismiss()
        duplicateConfirmOverlay = null
        pendingChecks.values.forEach { handler.removeCallbacks(it) }
        pendingChecks.clear()
        retryRunnables.values.forEach { handler.removeCallbacks(it) }
        retryRunnables.clear()
        retryCounts.clear()
        wechatOcrRetry?.let { handler.removeCallbacks(it) }
        wechatOcrRetry = null
        wechatOcrRetryToken++
        handler.removeCallbacksAndMessages(null)
        val unsaved = quickOverlayCandidate
        val wasExistingRecord = quickOverlayExistingRecord
        quickOverlay?.dismiss(notifyDismissed = false)
        quickOverlay = null
        quickOverlayPkg = null
        quickOverlayCandidate = null
        quickOverlayExistingRecord = false
        if (unsaved != null) {
            PaymentWatchStore.clearShown(
                this,
                unsaved,
                removeExistingDismissed = !wasExistingRecord,
            )
            if (wasExistingRecord) {
                PaymentWatchStore.markDismissed(
                    this,
                    PaymentWatchStore.signature(unsaved),
                    existingRecord = true,
                )
            }
        }
        debugOverlay?.dismiss()
        debugOverlay = null
        ocrInFlight = false
        screenOcr?.close()
        screenOcr = null
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        if (instance === this) instance = null
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false
        duplicateConfirmOverlay?.dismiss()
        duplicateConfirmOverlay = null
        if (instance === this) instance = null
        cleanup()
        super.onDestroy()
    }
}