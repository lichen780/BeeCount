package com.tntlikely.beecount.payment

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.tntlikely.beecount.LoggerPlugin

/**
 * 调试模式悬浮日志窗（TYPE_ACCESSIBILITY_OVERLAY，由无障碍服务展示）。
 *
 * - 调试模式开启时出现在屏幕下方，实时显示 [PaymentWatchDebug] 记录的无障碍识别日志；
 * - 拖动标题栏可上下移动，点「收起」缩成一行，「复制」把完整报告写进剪贴板，「分享」拉起系统分享；
 * - 窗口本身不抢焦点（FLAG_NOT_FOCUSABLE），点窗口以外区域仍然正常操作支付 App。
 */
class PaymentDebugOverlay(
    private val context: Context,
    private val onClose: (() -> Unit)? = null,
) {

    companion object {
        private const val TAG = "PaymentWatch"
        private const val MAX_DISPLAY_LINES = 60
    }

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var root: View? = null
    private var titleView: TextView? = null
    private var scrollView: ScrollView? = null
    private var bodyText: TextView? = null
    private var toggleButton: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var collapsed = false
    private var expandedHeight = 0

    private val logListener: (List<String>) -> Unit = { lines ->
        handler.post { render(lines) }
    }

    val isShowing: Boolean
        get() = root != null

    fun show() {
        if (root != null) {
            render(PaymentWatchDebug.logs(context))
            return
        }

        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density + 0.5f).toInt()

        val panelBg = Color.parseColor("#F216171A")
        val strokeColor = Color.parseColor("#4A4F57")
        val titleColor = Color.parseColor("#F3F4F6")
        val bodyColor = Color.parseColor("#D0D5DD")
        val accent = Color.parseColor("#7BE38B")
        val danger = Color.parseColor("#FF9B91")
        val muted = Color.parseColor("#A7ACB4")

        fun textView(sizeSp: Float, color: Int, bold: Boolean = false) =
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
                setTextColor(color)
                includeFontPadding = false
                if (bold) typeface = Typeface.DEFAULT_BOLD
            }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(panelBg)
                setStroke(dp(1), strokeColor)
            }
            elevation = dp(8).toFloat()
        }

        // 顶部：标题（可拖动） + 收起/复制/分享/清空
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = textView(12f, titleColor, bold = true).apply {
            text = "识别调试日志"
            maxLines = 1
            setPadding(dp(2), dp(6), dp(6), dp(6))
        }
        header.addView(
            title,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        titleView = title

        fun actionButton(text: String, color: Int, onClick: () -> Unit): TextView =
            textView(11f, color, bold = true).apply {
                this.text = text
                gravity = Gravity.CENTER
                setPadding(dp(7), dp(6), dp(7), dp(6))
                isClickable = true
                setOnClickListener { onClick() }
            }

        val toggle = actionButton("收起", muted) { setCollapsed(!collapsed) }
        header.addView(toggle)
        toggleButton = toggle

        header.addView(actionButton("复制", accent) { copyReport() })
        header.addView(actionButton("分享", accent) { shareReport() })
        header.addView(actionButton("清空", danger) { clearLogs() })
        header.addView(
            actionButton("✕", titleColor) { closeWindow() }.apply {
                contentDescription = "关闭调试日志窗"
            }
        )

        container.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // 正文：可滚动日志
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            setPadding(0, dp(4), 0, 0)
        }
        val body = textView(10f, bodyColor).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(dp(2).toFloat(), 1f)
            text = "（暂无日志）"
        }
        scroll.addView(
            body,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        scrollView = scroll
        bodyText = body

        // 右下角缩放手柄
        val grip = TextView(context).apply {
            text = "◢"
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(2), dp(6), dp(4))
            contentDescription = "拖动调整窗口大小"
            isClickable = true
        }

        // 外层 FrameLayout：承载内容卡片 + 缩放手柄；窗口尺寸固定以便拖拽缩放
        val outer = android.widget.FrameLayout(context).apply {
            addView(
                container,
                android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                grip,
                android.widget.FrameLayout.LayoutParams(
                    dp(28),
                    dp(24),
                    Gravity.BOTTOM or Gravity.END,
                ),
            )
        }

        // 初始位置与尺寸：优先上次拖拽保存的宽高，否则屏幕下方默认大小
        val screenWidth = context.resources.displayMetrics.widthPixels
        val screenHeight = context.resources.displayMetrics.heightPixels
        val savedSize = PaymentWatchStore.debugWindowSize(context)
        val savedPosition = PaymentWatchStore.debugWindowPosition(context)
        val defaultWidth = (screenWidth - dp(16)).coerceAtLeast(dp(240))
        val defaultHeight = dp(230)
        val width = savedSize.first.takeIf { it >= dp(200) } ?: defaultWidth
        val height = savedSize.second.takeIf { it >= dp(120) } ?: defaultHeight
        // BOTTOM + CENTER_HORIZONTAL 下：x 是相对水平中心的偏移，y 是距底部的偏移。
        val maxX = ((screenWidth - width) / 2).coerceAtLeast(0)
        val initialX = savedPosition.first
            .takeIf { it != Int.MIN_VALUE }
            ?.coerceIn(-maxX, maxX)
            ?: 0
        val initialY = savedPosition.second
            .takeIf { it != Int.MIN_VALUE }
            ?.coerceAtLeast(dp(24))
            ?: dp(96)
        val p = WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = initialX
            y = initialY
        }
        params = p
        expandedHeight = height

        // 拖动标题栏自由移动窗口（x 水平、y 垂直）
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        title.setOnTouchListener { _, event ->
            val lp = params ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val screenHeight = context.resources.displayMetrics.heightPixels
                    val viewHeight = root?.height ?: lp.height
                    val maxY = (screenHeight - viewHeight - dp(24)).coerceAtLeast(dp(24))
                    val maxX = ((screenWidth - lp.width) / 2).coerceAtLeast(0)
                    lp.x = (startX + (event.rawX - downRawX).toInt())
                        .coerceIn(-maxX, maxX)
                    lp.y = (startY + (downRawY - event.rawY).toInt())
                        .coerceIn(dp(24), maxY)
                    try {
                        windowManager.updateViewLayout(root, lp)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    try {
                        PaymentWatchStore.saveDebugWindowPosition(context, lp.x, lp.y)
                    } catch (_: Exception) {
                    }
                    true
                }
                else -> true
            }
        }

        // 拖右下角手柄缩放（底部锚定，高度变化时向上扩展）
        var gripDownX = 0f
        var gripDownY = 0f
        var startW = 0
        var startH = 0
        grip.setOnTouchListener { _, event ->
            val lp = params ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gripDownX = event.rawX
                    gripDownY = event.rawY
                    startW = lp.width
                    startH = lp.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxW = screenWidth - dp(16)
                    val maxH = (screenHeight * 0.75f).toInt()
                    lp.width = (startW + (event.rawX - gripDownX).toInt())
                        .coerceIn(dp(240), maxW)
                    lp.height = (startH + (event.rawY - gripDownY).toInt())
                        .coerceIn(dp(140), maxH)
                    expandedHeight = lp.height
                    try {
                        windowManager.updateViewLayout(root, lp)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    params?.let {
                        PaymentWatchStore.saveDebugWindowSize(context, it.width, it.height)
                    }
                    true
                }
                else -> true
            }
        }

        try {
            windowManager.addView(outer, p)
            root = outer
            PaymentWatchDebug.addListener(logListener)
            render(PaymentWatchDebug.logs(context))
        } catch (e: Exception) {
            root = null
            LoggerPlugin.warning(TAG, "显示调试日志悬浮窗失败: ${e.message}")
        }
    }

    private fun closeWindow() {
        dismiss()
        onClose?.invoke()
    }

    fun dismiss() {
        PaymentWatchDebug.removeListener(logListener)
        val view = root ?: return
        root = null
        scrollView = null
        bodyText = null
        toggleButton = null
        titleView = null
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
    }

    private fun render(lines: List<String>) {
        if (root == null) return
        val shown = if (lines.size > MAX_DISPLAY_LINES) lines.takeLast(MAX_DISPLAY_LINES) else lines
        bodyText?.text = if (shown.isEmpty()) {
            "（暂无日志：保持调试模式开启，到微信/支付宝等 App 走一次付款流程）"
        } else {
            shown.joinToString("\n")
        }
        titleView?.text = "识别调试日志 (${lines.size})"
        scrollView?.post { scrollView?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun setCollapsed(value: Boolean) {
        collapsed = value
        scrollView?.visibility = if (value) View.GONE else View.VISIBLE
        toggleButton?.text = if (value) "展开" else "收起"
        val view = root ?: return
        val lp = params ?: return
        try {
            if (value) {
                // 收起后只保留标题栏：高度改为自适应
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT
            } else {
                lp.height = expandedHeight.takeIf { it > 0 }
                    ?: WindowManager.LayoutParams.WRAP_CONTENT
            }
            windowManager.updateViewLayout(view, lp)
        } catch (_: Exception) {
        }
    }

    private fun copyReport() {
        try {
            val report = PaymentWatchDebug.exportReport(context)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("BeeCount 调试日志", report))
            toast("调试日志已复制，可粘贴发送给开发者")
        } catch (e: Exception) {
            toast("复制失败: ${e.message}")
        }
    }

    private fun shareReport() {
        try {
            val report = PaymentWatchDebug.exportReport(context)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "BeeCount 付款页识别调试日志")
                putExtra(Intent.EXTRA_TEXT, report)
            }
            val chooser = Intent.createChooser(send, "发送调试日志").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            LoggerPlugin.warning(TAG, "分享调试日志失败: ${e.message}")
            toast("没有可用的分享应用，已改为复制")
            copyReport()
        }
    }

    private fun clearLogs() {
        PaymentWatchDebug.clear(context)
        toast("调试日志已清空")
    }

    private fun toast(message: String) {
        try {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }
}