package com.tntlikely.beecount.payment

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.TargetApi
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
 * 3. 微信窗口直接 takeScreenshot() + PaddleOCR PP-OCRv6 Tiny 本地精简 OCR（不再等待节点为空）；
 *    其他 App 遍历当前窗口节点文本；微信截图能力不可用时才退回节点读取；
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
        private const val DEBOUNCE_MS = 350L
        private const val MAX_NODES = 600
        private const val MAX_LINE_LENGTH = 120
        private const val MAX_DEBUG_TEXT = 1500

        /** 微信 8.0.81+ 会清空无障碍节点；微信窗口出现后直接截屏 OCR，不再先等节点重试为空。 */
        private const val WECHAT_PACKAGE = "com.tencent.mm"
        private const val ALIPAY_PACKAGE = "com.eg.android.AlipayGphone"
        private const val OCR_MIN_INTERVAL_MS = 1500L
        private const val OCR_SETTLE_MS = 450L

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
    private var pendingNotificationFallback: Runnable? = null
    private var duplicateConfirmOverlay: PaymentDuplicateConfirmOverlay? = null
    private val retryCounts = HashMap<String, Int>()
    private val retryRunnables = HashMap<String, Runnable>()

    private val retryDelaysMs = longArrayOf(400, 800, 1400)
    private var quickOverlay: PaymentQuickRecordOverlay? = null
    private var quickOverlayPkg: String? = null
    private var quickOverlayCandidate: PaymentCandidate? = null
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isConnected = true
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
        val typeName = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "窗口切换"
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "内容变化"
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> "窗口列表变化"
            else -> event.eventType.toString()
        }

        // 新的窗口状态变化说明页面已切换/重新显示：清掉关闭面板的短冷却，
        // 只要数据库里还没有这笔记录，重新显示该页面就要再次弹窗。
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            PaymentWatchStore.clearDismissedForPackage(this, pkg)
        }

        // 快记面板还开着时用户切到了别的监听 App（如微信→淘宝）：收起面板，避免盖在别的页面上
        val shownPkg = quickOverlayPkg
        if (shownPkg != null && pkg != shownPkg &&
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            val unsaved = quickOverlayCandidate
            quickOverlay?.dismiss(notifyDismissed = false)
            quickOverlay = null
            quickOverlayPkg = null
            quickOverlayCandidate = null
            if (unsaved != null) PaymentWatchStore.clearShown(this, unsaved)
            dlog("弹窗", "切换到了其他 App（$pkg），已收起未保存的快记面板")
        }

        // 成功页出现时内容变化事件会连续来很多次：按包名合并，最后一次事件后 350ms 再检查
        pendingChecks.remove(pkg)?.let { handler.removeCallbacks(it) }
        retryRunnables.remove(pkg)?.let { handler.removeCallbacks(it) }
        retryCounts[pkg] = 0
        val runnable = Runnable {
            pendingChecks.remove(pkg)
            inspect(pkg, typeName, 0)
        }
        pendingChecks[pkg] = runnable
        handler.postDelayed(runnable, DEBOUNCE_MS)
    }

    private fun inspect(pkg: String, eventTypeName: String, attempt: Int) {
        if (!isScreenInteractive()) {
            dlog("跳过", "[$pkg/$eventTypeName] 屏幕未点亮或已锁屏，不做识别")
            return
        }
        // 快记面板还开着时不重复识别/截图（否则 OCR 会把面板自身的文字也截进去）
        if (quickOverlay?.isShowing == true) return

        // 微信直接截图 OCR：不等待节点，避免 8.0.81+ 清空节点导致的延迟/漏识别。
        // 支付宝也直接截图 OCR：支付宝部分版本会合并/清空无障碍节点文字，OCR 结果更稳定。
        if (pkg == WECHAT_PACKAGE || pkg == ALIPAY_PACKAGE) {
            val appName = if (pkg == WECHAT_PACKAGE) "微信" else "支付宝"
            val scheduled = scheduleOcrCapture(pkg, eventTypeName, "${appName}直接OCR")
            if (scheduled) return
            dlog("OCR", "$appName 截图 OCR 不可用，退回无障碍节点读取")
        }

        val lines = collectTexts(pkg)
        if (lines.isEmpty()) {
            // 支付宝部分版本/页面同样读不到无障碍节点，直接截屏 OCR 兜底。
            if (pkg == ALIPAY_PACKAGE) {
                if (scheduleOcrCapture(pkg, eventTypeName, "支付宝节点为空兜底OCR")) return
                dlog("OCR", "支付宝截图 OCR 不可用，退回无障碍节点读取")
            }
            if (attempt < retryDelaysMs.size) {
                // 页面刚切换时窗口树可能还没就绪（微信容器常见），延迟重试几次
                val delay = retryDelaysMs[attempt]
                retryCounts[pkg] = attempt + 1
                val retry = Runnable {
                    retryRunnables.remove(pkg)
                    inspect(pkg, eventTypeName, attempt + 1)
                }
                retryRunnables[pkg] = retry
                handler.postDelayed(retry, delay)
                dlog(
                    "页面",
                    "[$pkg/$eventTypeName] 暂未读到文字节点，${delay}ms 后第 ${attempt + 2} 次重试"
                )
            } else {
                retryCounts.remove(pkg)
                if (pkg == WECHAT_PACKAGE) {
                    dlog(
                        "页面",
                        "[$pkg/$eventTypeName] 重试 ${retryDelaysMs.size} 次仍无文字节点" +
                            "（微信 8.0.81+ 会在应用层清空无障碍节点），改用截图 OCR 识别"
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
        dlog(
            "页面",
            "[$pkg/$eventTypeName] 共 ${lines.size} 行: " +
                lines.joinToString(" | ").take(MAX_DEBUG_TEXT)
        )
        handleLines(pkg, eventTypeName, lines, "节点", allowOcrFallback = pkg == ALIPAY_PACKAGE)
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
    ) {
        PaymentRulesStore.maybeRefreshAsync(applicationContext)
        val rules = PaymentRulesStore.current(this)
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
        showCandidate(pkg, eventTypeName, candidate, source, sourceChannel, rules)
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
    ) {
        dlog(
            "结果",
            "[$source/$eventTypeName] 命中成功页: ${candidate.appLabel} ¥${candidate.amount} " +
                "商户=${candidate.merchant ?: "-"} 标记=${candidate.matchedMarker} " +
                "单号=${candidate.tradeNo ?: "-"} 原价=${candidate.originalAmount ?: "-"} " +
                "优惠=${candidate.discountAmount ?: "-"} 通道=$sourceChannel"
        )

        if (!confirmedDuplicate) {
            val denyReason = PaymentWatchStore.checkDeny(this, candidate, sourceChannel)
            if (denyReason != null) {
                dlog("去重", "跳过弹窗: $denyReason")
                return
            }
            // 数据库关联查重：优先按交易单号 / OCR 页面指纹 / 同应用同商户匹配；
            // 同金额同日但交易单号或商户不同的记录，不算同一笔，仍会弹窗。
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
                    dlog(
                        "去重",
                        "当天数据库已有相关记录（¥${candidate.amount} · $dateText ×${match.count} · ${match.matchReason}），静默跳过"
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

        val loadResult = PaymentQuickRecordStore.load(this)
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
                quickOverlay = null
                quickOverlayPkg = null
                quickOverlayCandidate = null
                PaymentPendingCache.clear(candidate.packageName)
                // 用户没有点保存：撤销展示登记，只保留 4 秒短冷却吞掉关闭面板引发的当次事件；
                // 数据库里仍没有这笔记录时，下次重新显示页面必须再次弹窗。
                PaymentWatchStore.clearShown(this, candidate)
                PaymentWatchStore.markDismissed(this, signature)
                dlog("操作", "快记面板关闭但未保存，已清除展示去重记录；下次重新显示该页面会再次弹窗")
            },
        )
        quickOverlay = panel
        quickOverlayPkg = candidate.packageName
        quickOverlayCandidate = candidate
        try {
            panel.show()
        } catch (e: Exception) {
            quickOverlay = null
            quickOverlayPkg = null
            quickOverlayCandidate = null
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
                )
            },
            onCancel = {
                duplicateConfirmOverlay = null
                dlog("操作", "用户取消：已有相同金额和日期的记录，本次不记录")
                PaymentWatchStore.clearShown(this, candidate)
                PaymentWatchStore.markDismissed(this, PaymentWatchStore.signature(candidate))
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
        // 当前就在对应支付 App 页面时，先让截图 OCR 跑一遍拿更完整的商户/优惠；
        // OCR 没命中再回退到通知解析结果，避免同一笔先弹一个信息较少的通知面板。
        val foreground = currentForegroundPackage()
        if (foreground == pkg) {
            val scheduled = scheduleOcrCapture(pkg, "通知", "支付通知触发OCR")
            if (scheduled) {
                pendingNotificationFallback?.let { handler.removeCallbacks(it) }
                val fallback = Runnable {
                    pendingNotificationFallback = null
                    if (quickOverlay?.isShowing == true) {
                        dlog("通知", "OCR 或另一通道已接管本笔，取消通知兜底弹窗")
                        return@Runnable
                    }
                    showCandidate(pkg, "通知", candidate, "通知", "通知", rules)
                }
                pendingNotificationFallback = fallback
                handler.postDelayed(fallback, 1800L)
                return
            }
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
    ): Boolean {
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
        dlog("OCR", "[$reason] 等待 ${OCR_SETTLE_MS}ms 页面稳定后截屏")

        // 截图前临时隐藏调试日志窗，避免把日志文字识别进去
        val hadDebugOverlay = debugOverlay?.isShowing == true
        if (hadDebugOverlay) debugOverlay?.dismiss()

        val start = Runnable { startOcrCapture(pkg, eventTypeName, hadDebugOverlay) }
        handler.postDelayed(start, OCR_SETTLE_MS)
        return true
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun startOcrCapture(pkg: String, eventTypeName: String, hadDebugOverlay: Boolean) {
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
                        if (bitmap == null) {
                            ocrInFlight = false
                            restoreDebugOverlay(hadDebugOverlay)
                            dlog("OCR", "截图为空，放弃本次 OCR")
                            return
                        }
                        dlog("OCR", "已截屏 ${bitmap.width}x${bitmap.height}，开始本地 OCR 识别…")
                        val ocr = screenOcr ?: PaymentScreenOcr(this@PaymentWatchService).also { screenOcr = it }
                        ocr.recognize(
                            bitmap,
                            onSuccess = { lines ->
                                ocrInFlight = false
                                restoreDebugOverlay(hadDebugOverlay)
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
                                    handleLines(pkg, eventTypeName, cleaned, "OCR")
                                }
                            },
                            onError = { message ->
                                ocrInFlight = false
                                restoreDebugOverlay(hadDebugOverlay)
                                dlog("OCR", "[$pkg/$eventTypeName] $message")
                            },
                        )
                    }

                    override fun onFailure(errorCode: Int) {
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
            ocrInFlight = false
            restoreDebugOverlay(hadDebugOverlay)
            dlog("OCR", "发起截图异常: ${e.message}")
        }
    }

    private fun createDebugOverlay(): PaymentDebugOverlay =
        PaymentDebugOverlay(this) {
            debugOverlay = null
            debugOverlaySuppressed = true
        }.also { debugOverlay = it }

    private fun restoreDebugOverlay(hadDebugOverlay: Boolean) {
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

    /** 从当前活动窗口（或同包名应用窗口）按屏幕顺序收集节点文本。 */
    private fun collectTexts(pkg: String): List<String> {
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
            return emptyList()
        }

        val out = ArrayList<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (i in roots.indices.reversed()) stack.addLast(roots[i])

        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_NODES) {
            val node = stack.removeLast()
            visited++
            appendNodeText(node, out)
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
        return out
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
        pendingChecks.values.forEach { handler.removeCallbacks(it) }
        pendingChecks.clear()
        retryRunnables.values.forEach { handler.removeCallbacks(it) }
        retryRunnables.clear()
        retryCounts.clear()
        handler.removeCallbacksAndMessages(null)
        val unsaved = quickOverlayCandidate
        quickOverlay?.dismiss(notifyDismissed = false)
        quickOverlay = null
        quickOverlayPkg = null
        quickOverlayCandidate = null
        if (unsaved != null) PaymentWatchStore.clearShown(this, unsaved)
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