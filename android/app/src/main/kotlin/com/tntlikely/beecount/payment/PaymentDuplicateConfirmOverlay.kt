package com.tntlikely.beecount.payment

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 隔天再次打开已记账订单时的二次确认窗：
 * 「已有相同金额和日期的记录，是否记录」
 * - 点「是，继续记录」→ 正常弹出原地快记面板；
 * - 点「取消」/ 返回 / 点遮罩 → 不记录。
 *
 * 使用 TYPE_ACCESSIBILITY_OVERLAY 直接挂在无障碍服务窗口上，无需悬浮窗权限。
 */
class PaymentDuplicateConfirmOverlay(
    private val context: Context,
    private val candidate: PaymentCandidate,
    private val match: ExistingTransactionMatch,
    private val occurredAtMs: Long,
    private val onConfirm: () -> Unit,
    private val onCancel: () -> Unit,
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private var rootView: View? = null
    private var finished = false

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    fun show(): Boolean {
        if (rootView != null) return true
        val ink = Color.parseColor("#1F2328")
        val sub = Color.parseColor("#4B5563")
        val hint = Color.parseColor("#6B7280")
        val primary = Color.parseColor("#3F5A8A")
        val stroke = Color.parseColor("#D1D5DB")

        val dateText = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(occurredAtMs))
        val amountText = String.format(Locale.US, "¥%.2f", candidate.amount)
        val merchant = candidate.merchant?.trim().orEmpty()
        val existingNote = match.note?.trim().orEmpty()

        val scrim = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            isFocusableInTouchMode = true
            setOnClickListener { cancel() }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    cancel()
                    true
                } else {
                    false
                }
            }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(18))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.WHITE)
            }
            isClickable = true
            setOnClickListener { /* 吞掉卡片区域点击，避免误触遮罩取消 */ }
        }

        card.addView(
            TextView(context).apply {
                text = "已有${match.matchReason}的记录"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(ink)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                includeFontPadding = false
            }
        )
        val detail = buildString {
            append("数据库里已有 ")
            append(match.count)
            if (match.count > 1) append(" 笔") else append(" 笔")
            append("相同金额和日期的支出：")
            append(amountText)
            append(" · ")
            append(dateText)
            if (merchant.isNotEmpty()) {
                append(" · ")
                append(merchant)
            }
            if (existingNote.isNotEmpty()) {
                append("\n已有记录备注：")
                append(existingNote.take(40))
            }
            append("\n是否仍然记录这笔？")
        }
        card.addView(
            TextView(context).apply {
                text = detail
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(sub)
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(10), 0, dp(18))
            }
        )

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cancelButton = TextView(context).apply {
            text = "取消"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.parseColor("#374151"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(11), dp(8), dp(11))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), stroke)
            }
            setOnClickListener { cancel() }
        }
        actions.addView(
            cancelButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            }
        )
        val yesButton = TextView(context).apply {
            text = "是，继续记录"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(11), dp(8), dp(11))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(primary)
            }
            setOnClickListener { confirm() }
        }
        actions.addView(
            yesButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f)
        )
        card.addView(actions)

        scrim.addView(
            card,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ).apply {
                leftMargin = dp(24)
                rightMargin = dp(24)
            }
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
        }
        return try {
            windowManager.addView(scrim, params)
            rootView = scrim
            scrim.requestFocus()
            true
        } catch (_: Exception) {
            rootView = null
            finished = true
            false
        }
    }

    private fun confirm() {
        if (finished) return
        finished = true
        dismissView()
        onConfirm()
    }

    private fun cancel() {
        if (finished) return
        finished = true
        dismissView()
        onCancel()
    }

    fun dismiss() {
        if (finished) return
        finished = true
        dismissView()
    }

    private fun dismissView() {
        val view = rootView ?: return
        rootView = null
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
    }
}