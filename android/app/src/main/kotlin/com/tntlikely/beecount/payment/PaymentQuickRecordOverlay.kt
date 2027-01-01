package com.tntlikely.beecount.payment

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.tntlikely.beecount.LoggerPlugin
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 原地快记底部面板（类似「记得记账」的识别面板）：
 * 无障碍服务用 TYPE_ACCESSIBILITY_OVERLAY 直接盖在支付 App 的成功页上，
 * 面板里可以改金额、支出/收入、类别、账户、账本、备注，点「保存账单」
 * 直接写入 BeeCount 的本地 SQLite 数据库，不需要跳转到记账 App。
 *
 * - 点「忽略」/「✕」/返回键/2 分钟无操作 → 关闭并进入 10 分钟免打扰；
 * - 点「保存账单」→ 校验金额 → [PaymentQuickRecordStore.insertTransaction]；
 *   写入成功才关闭，失败留在面板上并 Toast 提示原因。
 */
class PaymentQuickRecordOverlay(
    private val context: Context,
    private val data: QuickRecordData?,
    private val candidate: PaymentCandidate,
    private val detectedAtMs: Long,
    private val sourceLabel: String = "节点识别",
    private val rules: PaymentRules = PaymentRules.EMPTY,
    private val loadError: String? = null,
    private val onSaved: (summary: String) -> Unit,
    private val onDismissed: () -> Unit,
) {

    companion object {
        private const val TAG = "PaymentWatch"
        private const val AUTO_DISMISS_MS = 120_000L
        private const val MAX_AMOUNT = 1_000_000.0

        private val TIME_PATTERN = Regex(
            """(\d{4})\s*[年\-/.]\s*(\d{1,2})\s*[月\-/.]\s*(\d{1,2})\s*日?\s*(\d{1,2})\s*:\s*(\d{2})(?:\s*:\s*(\d{2}))?"""
        )

        /**
         * 付款时间：优先从页面文字里解析「支付时间 2026年12月27日 20:12:12」，
         * 只接受最近 40 天内的时间（避免把单号里的数字误当日期），否则用识别时刻。
         */
        fun resolveHappenedAtMs(rawText: String?, fallbackMs: Long): Long {
            val m = TIME_PATTERN.find(rawText ?: "") ?: return fallbackMs
            return try {
                val year = m.groupValues[1].toInt()
                val month = m.groupValues[2].toInt()
                val day = m.groupValues[3].toInt()
                val hour = m.groupValues[4].toInt()
                val minute = m.groupValues[5].toInt()
                val second = m.groupValues[6].toIntOrNull() ?: 0
                if (year < 2020 || month !in 1..12 || day !in 1..31 ||
                    hour !in 0..23 || minute !in 0..59 || second !in 0..59
                ) {
                    return fallbackMs
                }
                val cal = Calendar.getInstance().apply {
                    set(year, month - 1, day, hour, minute, second)
                    set(Calendar.MILLISECOND, 0)
                }
                // lenient=false 校验 2 月 30 日这类非法日期
                cal.isLenient = false
                val t = cal.timeInMillis
                val min = fallbackMs - 40L * 24 * 3600 * 1000
                val max = fallbackMs + 10L * 60 * 1000
                if (t in min..max) t else fallbackMs
            } catch (_: Exception) {
                fallbackMs
            }
        }
    }

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private var rootView: View? = null
    private var sheetScroll: ScrollView? = null
    private var imeOffset = 0

    private var amountEdit: EditText? = null
    private var originalAmountBase: Double? = null
    private var noteEdit: EditText? = null
    private var tabsRow: LinearLayout? = null
    private var categoryContainer: LinearLayout? = null
    private var categoryValueText: TextView? = null
    private var accountContainer: LinearLayout? = null
    private var ledgerContainer: LinearLayout? = null
    private var categoryPickerView: View? = null
    private var categoryPickerList: LinearLayout? = null
    private var categoryPickerTitle: TextView? = null
    private var categoryPickerBack: TextView? = null
    private var categoryPickerParentId: Long? = null

    private var selectedType = "expense"
    private val happenedAtMs = candidate.occurredAtMs ?: resolveHappenedAtMs(candidate.rawText, detectedAtMs)
    private val autoExpenseCategory = PaymentCategoryMatcher.match(
        data?.categories.orEmpty(),
        candidate,
        rules,
        kind = "expense",
    )?.let {
        PaymentCategoryMatcher.refineByTime(
            data?.categories.orEmpty(),
            it,
            happenedAtMs,
            rules,
            kind = "expense",
        )
    }
    private val autoIncomeCategory = PaymentCategoryMatcher.match(
        data?.categories.orEmpty(),
        candidate,
        rules,
        kind = "income",
    )?.let {
        PaymentCategoryMatcher.refineByTime(
            data?.categories.orEmpty(),
            it,
            happenedAtMs,
            rules,
            kind = "income",
        )
    }
    // 兜底顺序：自动分类 → 相同备注上次分类 → 相同商户上次分类 → 最近一笔分类
    private val fallbackExpenseCategoryId: Long? =
        data?.lastExpenseCategoryForNote
            ?: data?.lastExpenseCategoryForMerchant
            ?: data?.lastExpenseCategoryId
    private val fallbackIncomeCategoryId: Long? =
        data?.lastIncomeCategoryForNote
            ?: data?.lastIncomeCategoryForMerchant
            ?: data?.lastIncomeCategoryId
    private var selectedExpenseCategoryId: Long? = autoExpenseCategory?.categoryId ?: fallbackExpenseCategoryId
    private var selectedIncomeCategoryId: Long? = autoIncomeCategory?.categoryId ?: fallbackIncomeCategoryId
    private var selectedAccountId: Long? = data?.lastAccountId
    private var selectedLedgerId: Long = data?.selectedLedgerId ?: 0L

    private val autoDismiss = Runnable { dismiss(notifyDismissed = true) }

    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { updateImeOffset() }
    private val scrollListener = View.OnScrollChangeListener { _, _, _, _, _ -> resetAutoDismiss() }

    val isShowing: Boolean
        get() = rootView != null

    /** 用户是否已经手动改过面板金额；改过就不再被页面后续刷新覆盖。 */
    val isAmountManuallyChanged: Boolean
        get() {
            val current = amountEdit?.text?.toString()?.trim()?.replace(",", "")?.toDoubleOrNull()
                ?: return false
            return kotlin.math.abs(current - candidate.amount) > 0.005
        }

    fun show() {
        if (rootView != null) return

        val inkColor = Color.parseColor("#1F2328")
        val labelColor = Color.parseColor("#4B5563")
        val hintColor = Color.parseColor("#9CA3AF")
        val accent = Color.parseColor("#16A34A")
        val primaryButton = Color.parseColor("#3F5A8A")
        val strokeColor = Color.parseColor("#E5E7EB")

        fun textView(sizeSp: Float, color: Int, bold: Boolean = false) =
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
                setTextColor(color)
                includeFontPadding = false
                if (bold) typeface = Typeface.DEFAULT_BOLD
            }

        val scrim = ScrimLayout(context) { resetAutoDismiss() }.apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event?.action == KeyEvent.ACTION_UP) {
                    if (categoryPickerView != null) {
                        closeCategoryPicker()
                    } else {
                        dismiss(notifyDismissed = true)
                    }
                    true
                } else {
                    false
                }
            }
        }

        val scroll = ScrollView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            )
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setOnScrollChangeListener(scrollListener)
        }
        sheetScroll = scroll

        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadii = floatArrayOf(
                    dp(22).toFloat(), dp(22).toFloat(),
                    dp(22).toFloat(), dp(22).toFloat(),
                    0f, 0f, 0f, 0f,
                )
            }
        }

        // 顶部拖动条
        sheet.addView(
            View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(Color.parseColor("#D1D5DB"))
                }
            },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            },
        )

        // 标题行：记得记账 · 付款页识别 · 关闭
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = textView(18f, inkColor, bold = true).apply {
            text = "蜜蜂记账"
            maxLines = 1
        }
        header.addView(title)
        val tag = textView(11f, Color.parseColor("#6B7280")).apply {
            text = sourceLabel
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.parseColor("#F3F4F6"))
            }
        }
        header.addView(
            tag,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { leftMargin = dp(8) },
        )
        header.addView(
            View(context),
            LinearLayout.LayoutParams(0, 1, 1f),
        )
        val closeView = textView(17f, Color.parseColor("#6B7280")).apply {
            text = "✕"
            gravity = Gravity.CENTER
            contentDescription = "关闭"
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { dismiss(notifyDismissed = true) }
        }
        header.addView(closeView)
        sheet.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        if (data == null) {
            val warning = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#FEF3C7"))
                }
            }
            val warningText = textView(12f, Color.parseColor("#92400E")).apply {
                text = loadError?.takeIf { it.isNotBlank() }?.let {
                    "账本读取失败：$it。金额、时间和备注仍可修改；账本、分类、账户暂不可选，保存时会再次提示。"
                } ?: "账本信息尚未就绪，金额、时间和备注仍可先修改；保存时会在本面板提示原因。"
                maxLines = 6
                setLineSpacing(dp(2).toFloat(), 1f)
            }
            warning.addView(
                warningText,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            sheet.addView(
                warning,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) },
            )
        }

        // 金额行：¥ + 可编辑金额
        val amountRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val currency = textView(20f, accent, bold = true).apply {
            text = "¥"
            setPadding(0, dp(6), dp(4), 0)
        }
        amountRow.addView(currency)
        val amountInput = EditText(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            background = null
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
            hint = "0.00"
            setHintTextColor(Color.parseColor("#C9CED6"))
            setPadding(0, 0, 0, 0)
            setText(String.format(Locale.US, "%.2f", candidate.amount))
            setSelection(text.length)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_DONE ||
                    event?.keyCode == KeyEvent.KEYCODE_ENTER
                ) {
                    hideKeyboard(this)
                    true
                } else {
                    false
                }
            }
        }
        amountRow.addView(
            amountInput,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        amountEdit = amountInput
        sheet.addView(
            amountRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        // 优惠信息条：原价（划线）/ 优惠 / 实付，随实付金额编辑实时更新
        val recognizedDiscount = candidate.discountAmount?.takeIf { it > 0 }
        val recognizedOriginal = candidate.originalAmount
            ?: recognizedDiscount?.let { round2(candidate.amount + it) }
        if (recognizedOriginal != null && recognizedOriginal > candidate.amount) {
            val originalForSummary: Double = recognizedOriginal
            originalAmountBase = originalForSummary
            val originalValue = textView(13f, Color.parseColor("#6B7280"), bold = true).apply {
                paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            }
            val discountValue = textView(13f, Color.parseColor("#D92D20"), bold = true)
            val paidValue = textView(13f, accent, bold = true)
            val summary = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#F8F9FB"))
                }
            }
            fun metricCell(labelText: String, valueView: TextView): LinearLayout =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(textView(10f, hintColor).apply { text = labelText })
                    addView(
                        valueView,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = dp(1) },
                    )
                }
            fun refreshDiscountSummary(actual: Double) {
                if (actual <= 0) return
                val diff = round2(maxOf(0.0, originalForSummary - actual))
                originalValue.text = String.format(Locale.US, "¥%.2f", originalForSummary)
                discountValue.text = String.format(Locale.US, "¥%.2f", diff)
                paidValue.text = String.format(Locale.US, "¥%.2f", actual)
            }
            summary.addView(
                metricCell("原价", originalValue),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            summary.addView(
                metricCell("优惠", discountValue),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            summary.addView(
                metricCell("实付", paidValue),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            refreshDiscountSummary(candidate.amount)
            sheet.addView(
                summary,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(2)
                    bottomMargin = dp(4)
                },
            )
            amountInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val actual = s?.toString()?.trim()?.replace(",", "")?.toDoubleOrNull()
                    if (actual != null && actual > 0) refreshDiscountSummary(actual)
                    resetAutoDismiss()
                }
            })
        }

        // 支出 / 收入 切换
        val tabs = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#F3F4F6"))
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        tabsRow = tabs
        sheet.addView(
            tabs,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
                bottomMargin = dp(2)
            },
        )

        // 分隔线（tabs 与明细行之间）
        sheet.addView(
            View(context).apply { setBackgroundColor(strokeColor) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1),
            ).apply { topMargin = dp(2) },
        )

        // 行：类别 / 账户 / 账本 / 时间 / 备注
        val categoryChips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val categoryValue = textView(14f, Color.parseColor("#374151")).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        categoryValueText = categoryValue
        val categorySelector = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { openCategoryPicker() }
        }
        categorySelector.addView(
            categoryValue,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        categorySelector.addView(
            textView(18f, Color.parseColor("#9CA3AF")).apply {
                text = "›"
                gravity = Gravity.CENTER
                setPadding(dp(6), 0, 0, 0)
            },
        )
        val accountChips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val ledgerChips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        categoryContainer = categoryChips
        accountContainer = accountChips
        ledgerContainer = ledgerChips

        fun chipsScroll(container: LinearLayout): HorizontalScrollView =
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(
                    container,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

        sheet.addView(buildRow("类", "类别", Color.parseColor("#DFF3E4"), categorySelector))
        sheet.addView(buildRow("账", "账户", Color.parseColor("#DCE7FB"), chipsScroll(accountChips)))
        sheet.addView(buildRow("本", "账本", Color.parseColor("#E6E9F8"), chipsScroll(ledgerChips)))

        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val timeView = textView(14f, Color.parseColor("#374151")).apply {
            text = timeFormat.format(Date(happenedAtMs))
            maxLines = 1
        }
        val timeContent = FrameLayout(context).apply {
            addView(
                timeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.START or Gravity.CENTER_VERTICAL,
                ),
            )
        }
        sheet.addView(
            buildRow("时", "时间", Color.parseColor("#E9EBFA"), timeContent),
        )

        val noteInput = EditText(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(inkColor)
            includeFontPadding = false
            background = null
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
            hint = "未填写"
            setHintTextColor(hintColor)
            setPadding(0, 0, 0, 0)
            setText(initialNote())
            setSelection(text.length)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_DONE ||
                    event?.keyCode == KeyEvent.KEYCODE_ENTER
                ) {
                    hideKeyboard(this)
                    true
                } else {
                    false
                }
            }
        }
        noteEdit = noteInput
        val noteContent = FrameLayout(context).apply {
            addView(
                noteInput,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.START or Gravity.CENTER_VERTICAL,
                ),
            )
        }
        sheet.addView(buildRow("注", "备注", Color.parseColor("#EEF0F2"), noteContent))

        // 底部按钮：忽略 / 保存账单
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val ignoreButton = textView(15f, Color.parseColor("#374151"), bold = true).apply {
            text = "忽略"
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#D1D5DB"))
            }
            setOnClickListener { dismiss(notifyDismissed = true) }
        }
        actions.addView(
            ignoreButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(8)
            },
        )
        val saveButton = textView(15f, Color.WHITE, bold = true).apply {
            text = "保存账单"
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(primaryButton)
            }
            setOnClickListener { onSaveClicked() }
        }
        actions.addView(
            saveButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.8f),
        )
        sheet.addView(
            actions,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) },
        )

        scroll.addView(
            sheet,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        scrim.addView(scroll)

        renderTypeTabs()
        renderCategoryChips()
        renderAccountChips()
        renderLedgerChips()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.FILL_HORIZONTAL
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        }

        try {
            windowManager.addView(scrim, params)
            rootView = scrim
            scrim.requestFocus()
            scrim.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
            resetAutoDismiss()
        } catch (e: Exception) {
            rootView = null
            sheetScroll = null
            LoggerPlugin.warning(TAG, "显示原地快记面板失败: ${e.message}")
        }
    }

    fun dismiss(notifyDismissed: Boolean = false) {
        handler.removeCallbacks(autoDismiss)
        val view = rootView ?: return
        hideKeyboard(view)
        rootView = null
        sheetScroll = null
        try {
            view.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
        } catch (_: Exception) {
        }
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
        if (notifyDismissed) onDismissed()
    }

    private fun initialNote(): String =
        PaymentWatchApps.defaultNote(candidate.packageName, candidate.appLabel, candidate.merchant)

    private fun buildRow(badgeText: String, label: String, badgeBg: Int, content: View): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val badge = TextView(context).apply {
            text = badgeText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#374151"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(badgeBg)
            }
            includeFontPadding = false
        }
        row.addView(
            badge,
            LinearLayout.LayoutParams(dp(28), dp(28)),
        )
        val labelView = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.parseColor("#4B5563"))
            includeFontPadding = false
            maxLines = 1
        }
        row.addView(
            labelView,
            LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(10)
            },
        )
        val lp = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        )
        row.addView(content, lp)
        return row
    }

    private fun renderTypeTabs() {
        val tabs = tabsRow ?: return
        tabs.removeAllViews()
        listOf("expense" to "支出", "income" to "收入").forEach { (kind, label) ->
            val selected = selectedType == kind
            val tab = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setPadding(dp(22), dp(6), dp(22), dp(6))
                includeFontPadding = false
                setTextColor(
                    if (selected) Color.parseColor("#1F2328") else Color.parseColor("#6B7280")
                )
                if (selected) typeface = Typeface.DEFAULT_BOLD
                background = if (selected) {
                    GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(Color.WHITE)
                        setStroke(dp(1), Color.parseColor("#E5E7EB"))
                    }
                } else {
                    null
                }
                setOnClickListener {
                    if (selectedType == kind) return@setOnClickListener
                    selectedType = kind
                    resetAutoDismiss()
                    renderTypeTabs()
                    renderCategoryChips()
                }
            }
            tabs.addView(
                tab,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun renderCategoryChips() {
        val value = categoryValueText ?: return
        val currentData = data
        if (currentData == null) {
            value.text = "账本未就绪"
            value.setTextColor(Color.parseColor("#9CA3AF"))
            return
        }
        val selectedId = currentCategoryId()
        val category = currentData.categories.firstOrNull { it.id == selectedId }
        value.text = category?.name?.takeIf { it.isNotBlank() } ?: "未分类"
        value.setTextColor(
            if (category == null) Color.parseColor("#9CA3AF") else Color.parseColor("#374151"),
        )
    }

    private fun openCategoryPicker() {
        val currentData = data ?: return
        resetAutoDismiss()
        val selectedId = currentCategoryId()
        val selectedCategory = currentData.categories.firstOrNull { it.id == selectedId }
        val hasSelectedChildren = selectedCategory != null &&
            currentData.categories.any { it.parentId == selectedCategory.id }
        categoryPickerParentId = when {
            selectedCategory?.parentId != null -> selectedCategory.parentId
            hasSelectedChildren -> selectedCategory.id
            else -> null
        }
        val scrim = rootView as? FrameLayout ?: return

        val pickerRoot = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#33000000"))
            setOnClickListener { closeCategoryPicker() }
        }
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadii = floatArrayOf(
                    dp(22).toFloat(), dp(22).toFloat(),
                    dp(22).toFloat(), dp(22).toFloat(),
                    0f, 0f, 0f, 0f,
                )
            }
        }

        sheet.addView(
            View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(Color.parseColor("#D1D5DB"))
                }
            },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            },
        )

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val back = TextView(context).apply {
            text = "‹"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(Color.parseColor("#4B5563"))
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(2), dp(10), dp(2))
            visibility = View.GONE
            setOnClickListener {
                categoryPickerParentId = null
                renderCategoryPicker()
            }
        }
        categoryPickerBack = back
        header.addView(back)
        val title = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Color.parseColor("#1F2328"))
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        categoryPickerTitle = title
        header.addView(
            title,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val close = TextView(context).apply {
            text = "✕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Color.parseColor("#6B7280"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { closeCategoryPicker() }
        }
        header.addView(close)
        sheet.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        categoryPickerList = list
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                list,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        sheet.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).apply { topMargin = dp(8) },
        )

        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.72f).toInt()
        pickerRoot.addView(
            sheet,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                maxHeight,
                Gravity.BOTTOM,
            ),
        )
        scrim.addView(pickerRoot)
        categoryPickerView = pickerRoot
        renderCategoryPicker()
    }

    private fun closeCategoryPicker() {
        val picker = categoryPickerView ?: return
        (picker.parent as? FrameLayout)?.removeView(picker)
        categoryPickerView = null
        categoryPickerList = null
        categoryPickerTitle = null
        categoryPickerBack = null
        categoryPickerParentId = null
        resetAutoDismiss()
    }

    private data class CategoryGridItem(
        val category: QuickCategory?,
        val name: String,
        val selected: Boolean,
        val compact: Boolean = false,
        val onClick: () -> Unit,
    )

    private fun renderCategoryPicker() {
        val list = categoryPickerList ?: return
        val title = categoryPickerTitle ?: return
        val currentData = data ?: return
        list.removeAllViews()

        val all = currentData.categories.filter { it.kind == selectedType }
        val expandedParentId = categoryPickerParentId
            ?.takeIf { parentId -> all.any { it.parentId == parentId } }
        val selectedId = currentCategoryId()
        val childrenByParent = all.groupBy { it.parentId }
        val rootCategories = all.filter { it.parentId == null || it.parentId == 0L }

        title.text = "请选择分类"

        val uncategorized = QuickCategory(
            id = -1L,
            name = "未分类",
            kind = selectedType,
            icon = "category",
        )
        val rootItems = listOf(
            CategoryGridItem(
                category = uncategorized,
                name = "未分类",
                selected = selectedId == null,
            ) {
                setCurrentCategoryId(null)
                renderCategoryChips()
                closeCategoryPicker()
            },
        ) + rootCategories.map { category ->
            val hasChildren = childrenByParent[category.id]?.isNotEmpty() == true
            CategoryGridItem(
                category = category,
                name = category.name,
                selected = selectedId == category.id,
            ) {
                if (hasChildren) {
                    // 与参考界面一致：选中一级后，在宫格下方内联展开二级分类。
                    setCurrentCategoryId(category.id)
                    renderCategoryChips()
                    categoryPickerParentId = category.id
                    renderCategoryPicker()
                } else {
                    setCurrentCategoryId(category.id)
                    renderCategoryChips()
                    closeCategoryPicker()
                }
            }
        }

        if (rootItems.size == 1 && rootCategories.isEmpty()) {
            list.addView(
                TextView(context).apply {
                    text = "暂无分类"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(Color.parseColor("#9CA3AF"))
                    setPadding(dp(12), dp(18), dp(12), dp(18))
                },
            )
            return
        }

        val columns = 5
        rootItems.chunked(columns).forEach { rowItems ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            rowItems.forEach { item ->
                row.addView(
                    categoryGridCell(item),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            repeat(columns - rowItems.size) {
                row.addView(
                    View(context),
                    LinearLayout.LayoutParams(0, 1, 1f),
                )
            }
            list.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )

            val expandedParent = rowItems
                .mapNotNull { it.category }
                .firstOrNull { it.id == expandedParentId }
            if (expandedParent != null) {
                list.addView(
                    categoryChildrenPanel(
                        parent = expandedParent,
                        children = childrenByParent[expandedParent.id].orEmpty(),
                        selectedId = selectedId,
                    ),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        leftMargin = dp(2)
                        rightMargin = dp(2)
                        topMargin = dp(2)
                        bottomMargin = dp(8)
                    },
                )
            }
        }
    }

    private fun categoryChildrenPanel(
        parent: QuickCategory,
        children: List<QuickCategory>,
        selectedId: Long?,
    ): View {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F3F5F8"))
            }
        }
        val columns = 5
        children.chunked(columns).forEach { rowChildren ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            rowChildren.forEach { category ->
                row.addView(
                    categoryGridCell(
                        CategoryGridItem(
                            category = category,
                            name = category.name,
                            selected = selectedId == category.id,
                            compact = true,
                        ) {
                            setCurrentCategoryId(category.id)
                            renderCategoryChips()
                            closeCategoryPicker()
                        },
                    ),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            repeat(columns - rowChildren.size) {
                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }
            panel.addView(row)
        }
        return panel
    }

    private fun categoryGridCell(item: CategoryGridItem): View {
        val iconBoxSize = if (item.compact) dp(40) else dp(48)
        val iconSize = if (item.compact) dp(20) else dp(24)
        val iconTint = if (item.selected) Color.parseColor("#2563EB") else Color.parseColor("#6B7280")

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (item.selected) Color.parseColor("#E3EEFF") else Color.TRANSPARENT)
            }
            setOnClickListener {
                item.onClick()
                resetAutoDismiss()
            }

            val iconBox = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(
                        when {
                            item.selected -> Color.parseColor("#D7E7FF")
                            item.compact -> Color.parseColor("#E6EAF0")
                            else -> Color.parseColor("#F3F4F6")
                        },
                    )
                }
            }
            iconBox.addView(
                PaymentCategoryIconRenderer.create(context, item.category, iconSize, iconTint),
                FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER),
            )
            addView(iconBox, LinearLayout.LayoutParams(iconBoxSize, iconBoxSize))

            addView(
                TextView(context).apply {
                    text = item.name
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (item.compact) 11f else 12f)
                    setTextColor(
                        if (item.selected) Color.parseColor("#1D4ED8")
                        else Color.parseColor("#374151"),
                    )
                    if (item.selected) typeface = Typeface.DEFAULT_BOLD
                    maxLines = 2
                    setLineSpacing(dp(1).toFloat(), 1f)
                    setPadding(0, dp(5), 0, 0)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun renderAccountChips() {
        val container = accountContainer ?: return
        container.removeAllViews()
        val currentData = data
        if (currentData == null) {
            container.addView(disabledChip("账户未就绪"))
            return
        }
        container.addView(
            makeChip("无账户", selectedAccountId == null) {
                selectedAccountId = null
                resetAutoDismiss()
                renderAccountChips()
            },
        )
        currentData.accounts.forEach { account ->
            container.addView(
                makeChip(account.name, selectedAccountId == account.id) {
                    selectedAccountId = account.id
                    resetAutoDismiss()
                    renderAccountChips()
                },
            )
        }
    }

    private fun renderLedgerChips() {
        val container = ledgerContainer ?: return
        container.removeAllViews()
        val currentData = data
        if (currentData == null) {
            container.addView(disabledChip("账本未就绪"))
            return
        }
        currentData.ledgers.forEach { ledger ->
            container.addView(
                makeChip(ledger.name, selectedLedgerId == ledger.id) {
                    selectedLedgerId = ledger.id
                    resetAutoDismiss()
                    renderLedgerChips()
                },
            )
        }
    }

    private fun currentCategoryId(): Long? =
        if (selectedType == "expense") selectedExpenseCategoryId else selectedIncomeCategoryId

    private fun setCurrentCategoryId(id: Long?) {
        if (selectedType == "expense") selectedExpenseCategoryId = id else selectedIncomeCategoryId = id
        resetAutoDismiss()
    }

    private fun makeChip(text: String, selected: Boolean, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            setTextColor(
                if (selected) Color.parseColor("#1F7A35") else Color.parseColor("#374151")
            )
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(
                    if (selected) Color.parseColor("#E7F5EC") else Color.parseColor("#F4F5F7")
                )
                if (selected) setStroke(dp(1), Color.parseColor("#2F9E44"))
            }
            isFocusable = false
            isClickable = true
            setOnClickListener {
                onClick()
                resetAutoDismiss()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = dp(8) }
        }

    private fun disabledChip(text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F4F5F7"))
            }
            isClickable = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = dp(8) }
        }

    private fun onSaveClicked() {
        resetAutoDismiss()
        val raw = amountEdit?.text?.toString()?.trim()?.replace(",", "").orEmpty()
        val amount = raw.toDoubleOrNull()
        if (amount == null || amount <= 0 || amount > MAX_AMOUNT) {
            Toast.makeText(context, "请输入正确的金额", Toast.LENGTH_SHORT).show()
            return
        }
        val currentData = data
        val ledger = currentData?.ledgers?.firstOrNull { it.id == selectedLedgerId }
        if (currentData == null || ledger == null) {
            Toast.makeText(
                context,
                "本地账本尚未就绪，暂时无法保存；请稍后重试或先在 BeeCount 完成一次账本初始化",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val categoryId = currentCategoryId()
        val categoryName = currentData.categories.firstOrNull { it.id == categoryId }?.name ?: "未分类"
        val ledgerId = ledger.id
        val ledgerCurrency = ledger.currency
        val type = selectedType
        val accountId = selectedAccountId
        val note = noteEdit?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val happenedAtSec = happenedAtMs / 1000L
        val originalBase = originalAmountBase
        val originalAmount = originalBase?.takeIf { it > amount }?.let(::round2)
        val discountAmount = originalAmount?.let { round2(it - amount) }?.takeIf { it > 0 }
        val view = rootView
        hideKeyboard(view)
        try {
            val rowId = PaymentQuickRecordStore.insertTransaction(
                context = context,
                ledgerId = ledgerId,
                ledgerCurrency = ledgerCurrency,
                type = type,
                amount = amount,
                categoryId = categoryId,
                accountId = accountId,
                note = note,
                happenedAtSec = happenedAtSec,
                originalAmount = originalAmount,
                discountAmount = discountAmount,
                tradeNo = candidate.tradeNo,
                merchant = candidate.merchant,
                pageHash = PaymentWatchStore.pageFingerprint(candidate),
                packageName = candidate.packageName,
            )
            PaymentWatchDebug.log(
                context,
                "快记",
                "已直接写入数据库: rowId=$rowId 账本=${ledger.name} 类型=$type " +
                    "实付=$amount 原价=${originalAmount ?: "-"} 优惠=${discountAmount ?: "-"} " +
                    "分类=$categoryName 账户=${accountId ?: "无"}",
            )
            val sign = if (type == "income") "+" else "-"
            val summary = String.format(
                Locale.CHINA,
                "%s¥%.2f · %s",
                sign,
                amount,
                categoryName,
            )
            dismiss(notifyDismissed = false)
            onSaved(summary)
        } catch (e: Exception) {
            LoggerPlugin.warning(TAG, "保存账单失败: ${e.message}")
            PaymentWatchDebug.log(context, "快记", "保存账单失败: ${e.message}")
            Toast.makeText(context, "保存失败：${e.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0

    private fun resetAutoDismiss() {
        handler.removeCallbacks(autoDismiss)
        if (rootView != null) handler.postDelayed(autoDismiss, AUTO_DISMISS_MS)
    }

    private fun updateImeOffset() {
        val rv = rootView ?: return
        val scroll = sheetScroll ?: return
        val visible = Rect()
        rv.getWindowVisibleDisplayFrame(visible)
        val rootHeight = rv.height
        val hidden = rootHeight - visible.bottom
        val keyboard = if (hidden > dp(120)) hidden else 0
        if (keyboard != imeOffset) {
            imeOffset = keyboard
            scroll.translationY = -keyboard.toFloat()
        }
    }

    private fun hideKeyboard(view: View?) {
        if (view == null) return
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(view.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    /** 全屏遮罩层：任意触摸都刷新自动关闭倒计时。 */
    private class ScrimLayout(
        context: Context,
        private val onTouch: () -> Unit,
    ) : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            onTouch()
            return super.dispatchTouchEvent(ev)
        }
    }
}