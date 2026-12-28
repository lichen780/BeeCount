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
 * 每次识别后释放 OCREngine（与 huayoupu-ledger 的内存策略一致），避免常驻无障碍服务保留模型工作区。
 * 当前精简运行时 AAR 仅包含 arm64-v8a。
 */
class PaymentScreenOcr(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BeeCount-PPOCR").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)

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

        try {
            worker.execute {
                var engine: OCREngine? = null
                try {
                    if (!OpenCVUtils.init(appContext)) {
                        throw IllegalStateException("本地识别组件加载失败（OpenCV）")
                    }
                    engine = OCREngine(
                        appContext,
                        PaddleOCRConfig(),
                        EngineConfig(numThreads = 4),
                        "models/v6/det/inference.onnx",
                        "models/v6/rec/inference.onnx",
                        "models/v6/rec/inference.yml",
                    )
                    val result = engine.run(bitmap)
                    val lines = ArrayList<String>()
                    result.results.forEach { item ->
                        val s = item.text
                            .replace('\u00A0', ' ')
                            .replace(Regex("""\s+"""), " ")
                            .trim()
                        if (s.isNotEmpty() && lines.lastOrNull() != s) lines.add(s)
                    }
                    mainHandler.post {
                        if (!closed.get()) onSuccess(lines)
                    }
                } catch (t: Throwable) {
                    val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                    postError(onError, "PP-OCRv6 Tiny 识别失败: $detail")
                } finally {
                    try {
                        engine?.release()
                    } catch (_: Throwable) {
                    }
                    recycle(bitmap)
                }
            }
        } catch (e: Exception) {
            recycle(bitmap)
            postError(onError, "OCR 任务提交失败: ${e.message}")
        }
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
        try {
            worker.shutdown()
        } catch (_: Exception) {
        }
    }
}