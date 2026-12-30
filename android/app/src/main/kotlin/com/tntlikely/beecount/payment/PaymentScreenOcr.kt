package com.tntlikely.beecount.payment

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.paddle.ocr.EngineConfig
import com.paddle.ocr.PaddleOCRConfig
import com.paddle.ocr.engine.OCREngine
import com.paddle.ocr.util.OpenCVUtils
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 本地 OCR（PaddleOCR 官方 Android SDK + PP-OCRv6 Tiny 精简 ONNX 模型，模型随 APK 打包，不联网）。
 * 无障碍服务先 takeScreenshot()，再把位图交给这里识别文字；
 * 结果按屏幕位置（从上到下、从左到右）排序后交给 [PaymentPageAnalyzer] 复用同一套付款判定规则。
 *
 * OCR 引擎按单线程 worker 复用：连续识别不再每次重新加载模型，
 * 空闲 [ENGINE_IDLE_RELEASE_MS] 后自动释放，避免常驻模型工作区。
 * 当前精简运行时 AAR 仅包含 arm64-v8a。
 */
class PaymentScreenOcr(context: Context) {

    companion object {
        private const val ENGINE_IDLE_RELEASE_MS = 30_000L
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BeeCount-PPOCR").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)

    /** 只在 worker 线程创建、使用和释放。 */
    private var engine: OCREngine? = null

    @Volatile
    private var idleReleaseToken = 0
    private var idleReleaseRunnable: Runnable? = null

    fun recognize(
        bitmap: Bitmap,
        onSuccess: (List<String>) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (closed.get()) {
            recycle(bitmap)
            postError(onError, "OCR 已关闭")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            recycle(bitmap)
            postError(onError, "PP-OCRv6 Tiny 需要 Android 7.0 及以上，当前设备继续使用节点识别")
            return
        }
        if (Build.SUPPORTED_ABIS.none { it.equals("arm64-v8a", ignoreCase = true) }) {
            recycle(bitmap)
            postError(onError, "PP-OCRv6 Tiny 精简运行时当前仅支持 arm64-v8a 设备")
            return
        }

        // 取消上一次的空闲释放，并让旧的释放任务失效
        idleReleaseToken++
        idleReleaseRunnable?.let { mainHandler.removeCallbacks(it) }
        idleReleaseRunnable = null

        try {
            worker.execute {
                var cropped: Bitmap? = null
                try {
                    if (!OpenCVUtils.init(appContext)) {
                        throw IllegalStateException("本地识别组件加载失败（OpenCV）")
                    }
                    val ocrEngine = ensureEngine()
                    cropped = cropStatusBar(bitmap)
                    val result = ocrEngine.run(cropped)
                    val lines = ArrayList<String>()
                    result.results.forEach { item ->
                        val s = item.text
                            .replace('\u00A0', ' ')
                            .replace(Regex("""\s+"""), " ")
                            .trim()
                        if (s.isNotEmpty() && !isStatusBarNoise(s) && lines.lastOrNull() != s) lines.add(s)
                    }
                    mainHandler.post {
                        if (!closed.get()) {
                            onSuccess(lines)
                            scheduleIdleRelease()
                        }
                    }
                } catch (t: Throwable) {
                    releaseEngineOnWorker()
                    val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                    postError(onError, "PP-OCRv6 Tiny 识别失败: $detail")
                } finally {
                    cropped?.let { if (it !== bitmap) recycle(it) }
                    recycle(bitmap)
                }
            }
        } catch (e: Exception) {
            recycle(bitmap)
            postError(onError, "OCR 任务提交失败: ${e.message}")
        }
    }

    /** 在 worker 线程懒加载引擎；已加载则直接复用。 */
    private fun ensureEngine(): OCREngine {
        engine?.let { return it }
        return OCREngine(
            appContext,
            PaddleOCRConfig(),
            EngineConfig(numThreads = 4),
            "models/v6/det/inference.onnx",
            "models/v6/rec/inference.onnx",
            "models/v6/rec/inference.yml",
        ).also { engine = it }
    }

    private fun scheduleIdleRelease() {
        val token = idleReleaseToken
        idleReleaseRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            try {
                worker.execute {
                    if (!closed.get() && token == idleReleaseToken) {
                        releaseEngineOnWorker()
                    }
                }
            } catch (_: Exception) {
            }
        }
        idleReleaseRunnable = runnable
        mainHandler.postDelayed(runnable, ENGINE_IDLE_RELEASE_MS)
    }

    private fun releaseEngineOnWorker() {
        try {
            engine?.release()
        } catch (_: Throwable) {
        }
        engine = null
    }

    /**
     * 截掉顶部系统状态栏后再 OCR：避免把状态栏里的时间、网速、电量或通知图标误识别成金额/商户。
     * 状态栏高度优先取系统 dimen，部分 ROM 取不到时按屏幕高度约 3.5% 估算；
     * 再多裁一点边距，并限制在屏高 2%~7.5% 内，避免异常值把页面内容裁掉。
     */
    private fun cropStatusBar(bitmap: Bitmap): Bitmap {
        if (bitmap.width <= 0 || bitmap.height <= 0) return bitmap
        val resId = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusPx = if (resId > 0) appContext.resources.getDimensionPixelSize(resId) else 0
        val base = if (statusPx > 0) statusPx else (bitmap.height * 0.035f).toInt()
        val minCut = (bitmap.height * 0.02f).toInt()
        val maxCut = (bitmap.height * 0.075f).toInt()
        val cut = (base + (bitmap.height * 0.006f).toInt()).coerceIn(minCut, maxCut)
        if (cut <= 0 || cut >= bitmap.height) return bitmap
        return try {
            Bitmap.createBitmap(bitmap, 0, cut, bitmap.width, bitmap.height - cut)
        } catch (_: Throwable) {
            bitmap
        }
    }

    /** 状态栏常见文本（网速、电量百分比）即使被 OCR 读到也不参与账单解析。 */
    private fun isStatusBarNoise(text: String): Boolean {
        if (Regex("""^\d+(?:[.,]\d+)?\s*(?:B|KB|MB|GB)/s$""", RegexOption.IGNORE_CASE).matches(text)) return true
        if (Regex("""^\d{1,3}%$""").matches(text)) return true
        return false
    }

    private fun postError(onError: (String) -> Unit, message: String) {
        mainHandler.post {
            if (!closed.get()) onError(message)
        }
    }

    private fun recycle(bitmap: Bitmap) {
        try {
            if (!bitmap.isRecycled) bitmap.recycle()
        } catch (_: Exception) {
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        idleReleaseRunnable?.let { mainHandler.removeCallbacks(it) }
        idleReleaseRunnable = null
        try {
            worker.execute { releaseEngineOnWorker() }
            worker.shutdown()
        } catch (_: Exception) {
            releaseEngineOnWorker()
        }
    }
}