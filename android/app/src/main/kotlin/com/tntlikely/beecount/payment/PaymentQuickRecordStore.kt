package com.tntlikely.beecount.payment

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** 底部快记面板里可选的账本。 */
data class QuickLedger(val id: Long, val name: String, val currency: String)

/** 底部快记面板里可选的分类（kind: expense / income）。 */
data class QuickCategory(
    val id: Long,
    val name: String,
    val kind: String,
    val parentId: Long? = null,
    val level: Int = 1,
    val icon: String? = null,
    val iconType: String? = null,
    val customIconPath: String? = null,
)

/** 底部快记面板里可选的账户。 */
data class QuickAccount(val id: Long, val name: String)

/** 原生直写数据库的读取结果；error 非空时面板仍可展示金额/时间/备注，但不能保存。 */
data class QuickRecordLoadResult(
    val data: QuickRecordData?,
    val error: String? = null,
    val dbPath: String? = null,
)

/** 弹出底部快记面板所需的数据（直接从 BeeCount 的 SQLite 读取）。 */
data class QuickRecordData(
    val ledgers: List<QuickLedger>,
    val categories: List<QuickCategory>,
    val accounts: List<QuickAccount>,
    val selectedLedgerId: Long,
    val lastExpenseCategoryId: Long?,
    val lastIncomeCategoryId: Long?,
    /** 与当前付款的默认备注或商户相同的上一笔记录所用分类（最高优先级兜底）。 */
    val lastExpenseCategoryForNote: Long? = null,
    val lastIncomeCategoryForNote: Long? = null,
    val lastExpenseCategoryForMerchant: Long? = null,
    val lastIncomeCategoryForMerchant: Long? = null,
    val lastAccountId: Long?,
)

/** 通知栏展示用的当前账本支出汇总。 */
data class ExpenseSummary(
    val currency: String,
    val todayExpense: Double,
    val monthExpense: Double,
)

/** 数据库里与当前支付页相关的已有记录（交易单号 / OCR 页面指纹 / 商户 / 旧版备注匹配）。 */
data class ExistingTransactionMatch(
    val count: Int,
    val happenedAtSec: Long,
    val note: String?,
    /** 这笔支付页所属日期是否为今天；false 表示隔天再次打开的旧订单。 */
    val isToday: Boolean,
    val matchReason: String = "相同金额和日期",
)

/**
 * 原地快记的数据层：在无障碍服务里直接读写 BeeCount 的本地 SQLite 数据库
 * （无需打开 App、无需 Flutter 引擎）。表结构与 Drift 生成的 v40 schema 对齐：
 * - DateTime 列（happened_at）存 Unix 秒（INTEGER）；
 * - 布尔列存 0/1；
 * - transactions 必填 ledger_id / type / amount，其余可空或带默认值。
 */
object PaymentQuickRecordStore {

    private const val DB_NAME = "beecount.sqlite"
    private const val FLUTTER_PREFS = "FlutterSharedPreferences"
    private const val KEY_CURRENT_LEDGER = "flutter.current_ledger_id"
    private const val BUSY_TIMEOUT_MS = 5000
    /** 「同应用 + 同时间 + 同金额」判定时允许的时间误差（秒）。 */
    private const val SAME_TIME_TOLERANCE_SEC = 60L
    private const val META_TABLE = "payment_capture_meta"

    /**
     * BeeCount 通过 path_provider.getApplicationDocumentsDirectory() 拿到的是
     * Android 的 app_flutter 目录（Context.getDir("flutter", MODE_PRIVATE)），
     * 数据库文件是其中的 beecount.sqlite。
     *
     * 同时兼容旧版本/手工迁移后位于 files、databases、外部 files 目录的情况；
     * 找不到时仍返回默认路径，供写入时给出明确错误。
     */
    fun dbFile(context: Context): File =
        findDatabaseFile(context)
            ?: File(
                context.applicationContext.getDir("flutter", Context.MODE_PRIVATE),
                DB_NAME,
            )

    private fun findDatabaseFile(context: Context): File? {
        val candidates = linkedSetOf<File>()
        val appContext = context.applicationContext
        appContext.getDir("flutter", Context.MODE_PRIVATE)
            .let { candidates += File(it, DB_NAME) }
        candidates += File(appContext.filesDir, DB_NAME)
        candidates += File(appContext.filesDir, "app_flutter/$DB_NAME")
        candidates += File(appContext.getExternalFilesDir(null), DB_NAME)
        candidates += File(appContext.getExternalFilesDir(null), "app_flutter/$DB_NAME")
        try {
            appContext.databaseList().forEach { path ->
                if (path.endsWith("/$DB_NAME")) candidates += File(path)
            }
        } catch (_: Exception) {
        }
        // 兼容路径被迁移/备份到其他子目录的情况：只在应用私有数据目录内浅层搜索。
        try {
            val dataDir = File(appContext.applicationInfo.dataDir)
            dataDir.walkTopDown()
                .maxDepth(4)
                .filter { it.isFile && it.name == DB_NAME }
                .forEach { candidates += it }
        } catch (_: Exception) {
        }
        return candidates.firstOrNull { it.isFile }
    }

    fun hasDatabase(context: Context): Boolean = dbFile(context).isFile

    /**
     * 读取账本/分类/账户与默认选中项。数据库不存在或没有任何账本时返回 null
     * （调用方应退回“存草稿 + 打开 App”的旧流程）。
     */
    fun load(context: Context, candidate: PaymentCandidate? = null): QuickRecordLoadResult {
        val file = dbFile(context)
        if (!file.isFile) {
            val message = "未找到数据库文件（已搜索 app_flutter、files、databases 及应用目录浅层）"
            PaymentWatchDebug.log(
                context,
                "快记",
                "$message；默认路径=${file.absolutePath}",
            )
            return QuickRecordLoadResult(null, message, file.absolutePath)
        }
        var db: SQLiteDatabase? = null
        try {
            try {
                // 优先只读：避免与 App 主进程的 WAL 写连接争用。
                db = SQLiteDatabase.openDatabase(
                    file.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY,
                )
                execPragma(db, "query_only = ON")
            } catch (readOnlyError: Exception) {
                PaymentWatchDebug.log(
                    context,
                    "快记",
                    "只读打开数据库失败，改用读写模式重试: ${readOnlyError.message}",
                )
                db?.close()
                db = SQLiteDatabase.openDatabase(
                    file.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                )
            }
            execPragma(db, "busy_timeout = $BUSY_TIMEOUT_MS")

            val ledgerColumns = tableColumns(db, "ledgers")
            if (ledgerColumns.isEmpty()) {
                val tables = tableNames(db).joinToString(", ").take(300)
                val message = "数据库中没有 ledgers 表（可能是错误文件或旧版数据库）"
                PaymentWatchDebug.log(
                    context,
                    "快记",
                    "$message；路径=${file.absolutePath}；表=$tables",
                )
                return QuickRecordLoadResult(null, message, file.absolutePath)
            }
            val currencyExpr = if ("currency" in ledgerColumns) "currency" else "NULL"
            val ledgers = ArrayList<QuickLedger>()
            db.rawQuery(
                "SELECT id, name, $currencyExpr FROM ledgers ORDER BY id ASC",
                null,
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1)?.trim().orEmpty().ifEmpty { "账本$id" }
                    val currency = c.getString(2)?.trim().orEmpty().ifEmpty { "CNY" }
                    ledgers.add(QuickLedger(id, name, currency))
                }
            }
            if (ledgers.isEmpty()) {
                val message = "ledgers 表为空，账本尚未初始化"
                PaymentWatchDebug.log(
                    context,
                    "快记",
                    "$message: ${file.absolutePath}",
                )
                return QuickRecordLoadResult(null, message, file.absolutePath)
            }

            val categories = ArrayList<QuickCategory>()
            val categoryColumns = tableColumns(db, "categories")
            if ("name" in categoryColumns && "kind" in categoryColumns) {
                val parentExpr = if ("parent_id" in categoryColumns) "parent_id" else "NULL"
                val levelExpr = when {
                    "level" in categoryColumns -> "level"
                    "parent_id" in categoryColumns ->
                        "CASE WHEN parent_id IS NULL THEN 1 ELSE 2 END"
                    else -> "1"
                }
                val sortExpr = if ("sort_order" in categoryColumns) "sort_order" else "id"
                val iconExpr = if ("icon" in categoryColumns) "icon" else "NULL"
                val iconTypeExpr = if ("icon_type" in categoryColumns) "icon_type" else "NULL"
                val customIconExpr =
                    if ("custom_icon_path" in categoryColumns) "custom_icon_path" else "NULL"
                try {
                    db.rawQuery(
                        "SELECT id, name, kind, $parentExpr, $levelExpr, " +
                            "$iconExpr, $iconTypeExpr, $customIconExpr " +
                            "FROM categories ORDER BY $sortExpr ASC, id ASC",
                        null,
                    ).use { c ->
                        while (c.moveToNext()) {
                            val kind = c.getString(2)?.trim().orEmpty()
                            if (kind != "expense" && kind != "income") continue
                            val parentId = if (c.isNull(3)) null else c.getLong(3)
                            val level = if (c.isNull(4)) {
                                if (parentId == null) 1 else 2
                            } else {
                                c.getInt(4).coerceAtLeast(1)
                            }
                            categories.add(
                                QuickCategory(
                                    id = c.getLong(0),
                                    name = c.getString(1) ?: "",
                                    kind = kind,
                                    parentId = parentId,
                                    level = level,
                                    icon = if (c.isNull(5)) null else c.getString(5),
                                    iconType = if (c.isNull(6)) null else c.getString(6),
                                    customIconPath = if (c.isNull(7)) null else c.getString(7),
                                ),
                            )
                        }
                    }
                } catch (_: Exception) {
                }
            }
            if (categories.isEmpty() && "name" in categoryColumns && "kind" in categoryColumns) {
                // 少见的 schema/查询兼容问题：退回读取所有分类，避免面板里没有可选分类
                try {
                    db.rawQuery(
                        "SELECT id, name, kind FROM categories ORDER BY id ASC",
                        null,
                    ).use { c ->
                        while (c.moveToNext()) {
                            val kind = c.getString(2)?.trim().orEmpty()
                            if (kind != "expense" && kind != "income") continue
                            categories.add(
                                QuickCategory(
                                    id = c.getLong(0),
                                    name = c.getString(1) ?: "",
                                    kind = kind,
                                ),
                            )
                        }
                    }
                } catch (_: Exception) {
                }
            }

            val accounts = ArrayList<QuickAccount>()
            val accountColumns = tableColumns(db, "accounts")
            if ("name" in accountColumns) {
                val hiddenFilter = if ("hidden" in accountColumns) "WHERE hidden = 0" else ""
                val sortExpr = if ("sort_order" in accountColumns) "sort_order" else "id"
                try {
                    db.rawQuery(
                        "SELECT id, name FROM accounts $hiddenFilter " +
                            "ORDER BY $sortExpr ASC, id ASC",
                        null,
                    ).use { c ->
                        while (c.moveToNext()) {
                            accounts.add(QuickAccount(c.getLong(0), c.getString(1) ?: ""))
                        }
                    }
                } catch (_: Exception) {
                    try {
                        db.rawQuery(
                            "SELECT id, name FROM accounts ORDER BY id ASC",
                            null,
                        ).use { c ->
                            while (c.moveToNext()) {
                                accounts.add(QuickAccount(c.getLong(0), c.getString(1) ?: ""))
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }

            val selectedLedgerId = resolveCurrentLedgerId(context, ledgers) ?: ledgers.first().id
            val lastExpenseCategoryId = lastUsedId(
                db,
                "SELECT category_id FROM transactions WHERE type = 'expense' " +
                    "AND category_id IS NOT NULL ORDER BY id DESC LIMIT 1",
            )?.takeIf { id -> categories.any { it.id == id && it.kind == "expense" } }
            val lastIncomeCategoryId = lastUsedId(
                db,
                "SELECT category_id FROM transactions WHERE type = 'income' " +
                    "AND category_id IS NOT NULL ORDER BY id DESC LIMIT 1",
            )?.takeIf { id -> categories.any { it.id == id && it.kind == "income" } }
            val defaultNote = candidate?.let {
                PaymentWatchApps.defaultNote(it.packageName, it.appLabel, it.merchant)
            }
            val merchant = candidate?.merchant?.trim().orEmpty()
            val expenseForNote = lookupCategoryByNote(db, categories, selectedLedgerId, "expense", defaultNote)
            val incomeForNote = lookupCategoryByNote(db, categories, selectedLedgerId, "income", defaultNote)
            val expenseForMerchant = lookupCategoryByMerchant(
                db, categories, selectedLedgerId, "expense", candidate?.packageName, merchant,
            )
            val incomeForMerchant = lookupCategoryByMerchant(
                db, categories, selectedLedgerId, "income", candidate?.packageName, merchant,
            )
            val lastAccountId = lastUsedId(
                db,
                "SELECT account_id FROM transactions WHERE account_id IS NOT NULL " +
                    "ORDER BY id DESC LIMIT 1",
            )?.takeIf { id -> accounts.any { it.id == id } }

            return QuickRecordLoadResult(
                data = QuickRecordData(
                    ledgers = ledgers,
                    categories = categories,
                    accounts = accounts,
                    selectedLedgerId = selectedLedgerId,
                    lastExpenseCategoryId = lastExpenseCategoryId,
                    lastIncomeCategoryId = lastIncomeCategoryId,
                    lastExpenseCategoryForNote = expenseForNote,
                    lastIncomeCategoryForNote = incomeForNote,
                    lastExpenseCategoryForMerchant = expenseForMerchant,
                    lastIncomeCategoryForMerchant = incomeForMerchant,
                    lastAccountId = lastAccountId,
                ),
                dbPath = file.absolutePath,
            )
        } catch (e: Exception) {
            val message = "${e.javaClass.simpleName}: ${e.message ?: "未知错误"}"
            PaymentWatchDebug.log(
                context,
                "快记",
                "读取 BeeCount 数据库失败: $message\n" +
                    e.stackTraceToString().lineSequence().take(8).joinToString("\n"),
            )
            return QuickRecordLoadResult(null, message, file.absolutePath)
        } finally {
            try {
                db?.close()
            } catch (_: Exception) {
            }
        }
    }

    /** 读取当前账本的本日支出 / 本月支出，供通知栏常驻通知展示。 */
    fun loadExpenseSummary(context: Context): ExpenseSummary? {
        val file = dbFile(context)
        if (!file.isFile) return null
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            )
            execPragma(db, "busy_timeout = 1200")
            val ledgerColumns = tableColumns(db, "ledgers")
            val txColumns = tableColumns(db, "transactions")
            if (ledgerColumns.isEmpty() || txColumns.isEmpty()) return null

            val currencyExpr = if ("currency" in ledgerColumns) "currency" else "NULL"
            val monthStartExpr =
                if ("month_start_day" in ledgerColumns) "month_start_day" else "1"
            val ledgers = ArrayList<Triple<Long, String, Int>>()
            db.rawQuery(
                "SELECT id, $currencyExpr, $monthStartExpr FROM ledgers ORDER BY id ASC",
                null,
            ).use { c ->
                while (c.moveToNext()) {
                    val currency = c.getString(1)?.trim().orEmpty().ifEmpty { "CNY" }
                    val monthStartDay = if (c.isNull(2)) 1 else c.getInt(2).coerceIn(1, 28)
                    ledgers.add(Triple(c.getLong(0), currency, monthStartDay))
                }
            }
            if (ledgers.isEmpty()) return null

            val currentId = resolveCurrentLedgerId(
                context,
                ledgers.map { (id, currency) -> QuickLedger(id, "", currency) },
            ) ?: ledgers.first().first
            val ledger = ledgers.firstOrNull { it.first == currentId } ?: ledgers.first()

            val amountExpr =
                if ("native_amount" in txColumns) "COALESCE(native_amount, amount)" else "amount"
            val excludeClause =
                if ("exclude_from_stats" in txColumns) " AND exclude_from_stats = 0" else ""
            val database = db
            fun sumBetween(startSec: Long, endSec: Long): Double {
                val sql = "SELECT COALESCE(SUM(CASE WHEN type = 'expense' " +
                    "THEN $amountExpr ELSE 0 END), 0) FROM transactions " +
                    "WHERE ledger_id = ? AND happened_at >= ? AND happened_at < ?$excludeClause"
                database.rawQuery(
                    sql,
                    arrayOf(ledger.first.toString(), startSec.toString(), endSec.toString()),
                ).use { c ->
                    return if (c.moveToFirst()) c.getDouble(0) else 0.0
                }
            }

            val now = Calendar.getInstance()
            val todayStart = (now.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val todayEnd = (todayStart.clone() as Calendar).apply {
                add(Calendar.DAY_OF_MONTH, 1)
            }
            val monthStart = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                set(Calendar.DAY_OF_MONTH, ledger.third)
                if (now.get(Calendar.DAY_OF_MONTH) < ledger.third) {
                    add(Calendar.MONTH, -1)
                }
            }
            val monthEnd = (monthStart.clone() as Calendar).apply {
                add(Calendar.MONTH, 1)
            }

            return ExpenseSummary(
                currency = ledger.second,
                todayExpense = sumBetween(
                    todayStart.timeInMillis / 1000L,
                    todayEnd.timeInMillis / 1000L,
                ),
                monthExpense = sumBetween(
                    monthStart.timeInMillis / 1000L,
                    monthEnd.timeInMillis / 1000L,
                ),
            )
        } catch (_: Exception) {
            return null
        } finally {
            try {
                db?.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 查询数据库里是否已有与当前支付页相关的支出记录。
     * 判定优先级：① 交易单号/订单号一致 → ② 同应用 + 同时间 + 同金额 → ③ OCR 页面指纹
     * → ④ 同应用同商户同金额日期；旧版本/手动记录没有元数据时，退回归一化备注中的商户匹配。
     * 只是金额和日期碰巧相同、但交易单号/时间/商户/页面指纹都对不上的记录，不算同一笔，仍会弹窗。
     */
    fun findRelatedTransaction(
        context: Context,
        candidate: PaymentCandidate,
        atMs: Long = candidate.occurredAtMs ?: System.currentTimeMillis(),
        nowMs: Long = System.currentTimeMillis(),
    ): ExistingTransactionMatch? {
        val amount = candidate.amount
        if (amount <= 0.0) return null
        val file = findDatabaseFile(context)
        if (file == null || !file.isFile) return null
        var db: SQLiteDatabase? = null
        try {
            val dayStartMs = localDayStartMs(atMs)
            val dayEndMs = localDayEndMs(atMs)
            val todayStartMs = localDayStartMs(nowMs)
            val startSec = dayStartMs / 1000L
            val endSec = dayEndMs / 1000L
            val target = Math.round(amount * 100.0) / 100.0
            try {
                db = SQLiteDatabase.openDatabase(
                    file.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READONLY,
                )
            } catch (_: Exception) {
                db = SQLiteDatabase.openDatabase(
                    file.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE,
                )
            }
            execPragma(db, "busy_timeout = $BUSY_TIMEOUT_MS")
            val columns = tableColumns(db, "transactions")
            if (columns.isEmpty()) return null
            val hasMeta = META_TABLE in tableNames(db)
            val tradeNo = candidate.tradeNo?.trim().orEmpty()
            val packageName = candidate.packageName.trim()
            val currentPage = PaymentWatchStore.pageFingerprint(candidate)
            val currentMerchant = candidate.merchant?.trim().orEmpty()
            val targetAtSec = atMs / 1000L

            // 1) 交易单号完全一致：最强证据，不受日期/金额是否被用户改过影响。
            if (hasMeta && tradeNo.isNotEmpty()) {
                var count = 0
                var sampleAt = 0L
                var sampleNote: String? = null
                db.rawQuery(
                    "SELECT t.happened_at, t.note FROM $META_TABLE m " +
                        "JOIN transactions t ON t.id = m.transaction_id " +
                        "WHERE t.type = 'expense' AND m.package_name = ? AND m.trade_no = ? " +
                        "ORDER BY t.happened_at DESC",
                    arrayOf(packageName, tradeNo),
                ).use { c ->
                    count = c.count
                    if (c.moveToFirst()) {
                        sampleAt = if (c.isNull(0)) 0L else c.getLong(0)
                        sampleNote = if (c.isNull(1)) null else c.getString(1)
                    }
                }
                if (count > 0) {
                    return ExistingTransactionMatch(
                        count = count,
                        happenedAtSec = sampleAt,
                        note = sampleNote,
                        isToday = dayStartMs == todayStartMs,
                        matchReason = "相同交易单号",
                    )
                }
            }

            // 2) 同金额同日期范围内，结合持久化的支付元数据判断是不是同一笔：
            //    交易单号 → 同应用同时间同金额 → 同商户 → OCR 页面指纹（最低）。
            val selectMeta = if (hasMeta) {
                ", CASE WHEN m.transaction_id IS NULL THEN 0 ELSE 1 END, " +
                    "m.package_name, m.trade_no, m.merchant, m.page_hash"
            } else {
                ", 0, NULL, NULL, NULL, NULL"
            }
            val joinMeta = if (hasMeta) {
                " LEFT JOIN $META_TABLE m ON m.transaction_id = t.id "
            } else {
                ""
            }
            var count = 0
            var sampleAt = 0L
            var sampleNote: String? = null
            var reason: String? = null
            db.rawQuery(
                "SELECT t.happened_at, t.note$selectMeta FROM transactions t$joinMeta " +
                    "WHERE t.type = 'expense' AND ABS(t.amount - ?) <= 0.005 " +
                    "AND t.happened_at >= ? AND t.happened_at < ? " +
                    "ORDER BY t.happened_at DESC",
                arrayOf(target.toString(), startSec.toString(), endSec.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val rowAt = if (c.isNull(0)) 0L else c.getLong(0)
                    val rowNote = if (c.isNull(1)) null else c.getString(1)
                    val rowHasMeta = !c.isNull(2) && c.getInt(2) != 0
                    var matched: String? = null
                    if (rowHasMeta) {
                        val rowPkg = c.getString(3)?.trim().orEmpty()
                        val rowTradeNo = c.getString(4)?.trim().orEmpty()
                        val rowMerchant = c.getString(5)?.trim().orEmpty()
                        val rowPage = c.getString(6)?.trim().orEmpty()
                        if (rowPkg.isNotEmpty() && rowPkg != packageName) {
                            continue
                        }
                        if (tradeNo.isNotEmpty() && rowTradeNo.isNotEmpty() && rowTradeNo != tradeNo) {
                            // 同金额同日期但交易单号不同：确定是另一笔，不能当成重复。
                            continue
                        }
                        matched = when {
                            // ① 交易单号/订单号一致：最强证据。
                            tradeNo.isNotEmpty() && rowTradeNo == tradeNo -> "相同交易单号"
                            // ② 同应用 + 同时间 + 同金额（上一步已保证 rowPkg == packageName）。
                            abs(rowAt - targetAtSec) <= SAME_TIME_TOLERANCE_SEC ->
                                "相同应用、时间与金额"
                            // ③ 同应用同商户同金额日期兜底。
                            merchantMatch(rowMerchant, currentMerchant) -> "相同应用、商户与金额日期"
                            currentMerchant.isBlank() && rowMerchant.isBlank() -> "相同应用与金额日期"
                            // ④ OCR 页面指纹置信度最低，放在最后兜底。
                            currentPage.isNotEmpty() && rowPage == currentPage -> "相同 OCR 页面指纹"
                            else -> null
                        }
                    } else {
                        // 旧版本记录或手动记账没有支付元数据：先看同时间同金额，再按备注里的商户保守匹配。
                        val note = rowNote?.trim().orEmpty()
                        matched = when {
                            abs(rowAt - targetAtSec) <= SAME_TIME_TOLERANCE_SEC -> "相同时间与金额"
                            currentMerchant.isBlank() -> "相同金额和日期"
                            noteContainsMerchant(note, currentMerchant) -> "备注商户与金额日期匹配"
                            else -> null
                        }
                    }
                    if (matched != null) {
                        count++
                        if (reason == null) {
                            reason = matched
                            sampleAt = rowAt
                            sampleNote = rowNote
                        }
                    }
                }
            }
            if (count <= 0) return null
            return ExistingTransactionMatch(
                count = count,
                happenedAtSec = sampleAt,
                note = sampleNote,
                isToday = dayStartMs == todayStartMs,
                matchReason = reason ?: "相同金额和日期",
            )
        } catch (_: Exception) {
            return null
        } finally {
            try {
                db?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun merchantComparable(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.length < 2) return false
        return trimmed !in setOf("微信支付", "支付宝", "云闪付", "未知商户", "支付", "消费")
    }

    private fun merchantMatch(a: String, b: String): Boolean {
        if (!merchantComparable(a) || !merchantComparable(b)) return false
        val x = a.trim()
        val y = b.trim()
        return x.contains(y) || y.contains(x)
    }

    private fun noteContainsMerchant(note: String, merchant: String): Boolean {
        if (!merchantComparable(merchant)) return false
        if (note.isBlank()) return false
        if (note.contains(merchant) || merchant.contains(note)) return true
        // 默认备注格式为「支付宝 · 商户名」，去掉前缀后再比一次。
        val tail = note.substringAfter("·", "").trim().trimStart('-', ' ').trim()
        return tail.length >= 2 && (tail.contains(merchant) || merchant.contains(tail))
    }

    private fun localDayStartMs(timeMs: Long): Long =
        Calendar.getInstance().apply {
            timeInMillis = timeMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun localDayEndMs(timeMs: Long): Long =
        Calendar.getInstance().apply {
            timeInMillis = localDayStartMs(timeMs)
            add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis

    /**
     * 直接写入一条交易到 transactions 表，返回新行 id。
     * 失败会抛异常，由面板弹出 Toast 提示（不静默吞掉）。
     */
    fun insertTransaction(
        context: Context,
        ledgerId: Long,
        ledgerCurrency: String,
        type: String,
        amount: Double,
        categoryId: Long?,
        accountId: Long?,
        note: String?,
        happenedAtSec: Long,
        originalAmount: Double? = null,
        discountAmount: Double? = null,
        tradeNo: String? = null,
        merchant: String? = null,
        pageHash: String? = null,
        packageName: String? = null,
    ): Long {
        val file = dbFile(context)
        if (!file.isFile) throw IllegalStateException("找不到 BeeCount 数据库，请先打开一次蜜蜂记账")
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE,
            )
            execPragma(db, "busy_timeout = $BUSY_TIMEOUT_MS")
            val currency = ledgerCurrency.trim().ifEmpty { "CNY" }
            val values = ContentValues().apply {
                put("ledger_id", ledgerId)
                put("type", type)
                put("amount", amount)
                put("category_id", categoryId)
                put("account_id", accountId)
                put("happened_at", happenedAtSec)
                put("note", note?.trim()?.takeIf { it.isNotEmpty() })
                if (originalAmount != null) put("original_amount", originalAmount)
                if (discountAmount != null) put("discount_amount", discountAmount)
                put("sync_id", UUID.randomUUID().toString())
                put("exclude_from_stats", 0)
                put("exclude_from_budget", 0)
                put("currency_code", currency)
                put("native_amount", amount)
            }
            // 不同本地库版本列可能不同：只写入实际存在的列，避免旧 schema 导致整条保存失败。
            val transactionColumns = tableColumns(db, "transactions")
            if (transactionColumns.isNotEmpty()) {
                values.keySet().toList().forEach { key ->
                    if (key !in transactionColumns) values.remove(key)
                }
            }
            val rowId = try {
                db.insertOrThrow("transactions", null, values)
            } catch (e: android.database.sqlite.SQLiteException) {
                val msg = e.message ?: ""
                // 兼容 v30 之前没有 currency_code / native_amount 列的旧库：去掉两列重试一次
                if (msg.contains("no column", ignoreCase = true) ||
                    msg.contains("has no column", ignoreCase = true)
                ) {
                    values.remove("currency_code")
                    values.remove("native_amount")
                    db.insertOrThrow("transactions", null, values)
                } else {
                    throw e
                }
            }
            // 持久化支付页指纹/交易单号，供后续识别时判断数据库里是不是同一笔，
            // 避免只凭「同金额 + 同日期」把另一笔付款误判成重复记录。
            try {
                val pkg = packageName?.trim().orEmpty()
                val normalizedTradeNo = tradeNo?.trim().orEmpty()
                val normalizedMerchant = merchant?.trim().orEmpty()
                val normalizedPage = pageHash?.trim().orEmpty()
                if (pkg.isNotEmpty() &&
                    (normalizedTradeNo.isNotEmpty() || normalizedMerchant.isNotEmpty() || normalizedPage.isNotEmpty())
                ) {
                    ensurePaymentMetaTable(db)
                    val amountText = String.format(Locale.US, "%.2f", amount)
                    val signature = if (normalizedTradeNo.isNotEmpty()) {
                        "$pkg|$amountText|$normalizedTradeNo"
                    } else {
                        "$pkg|$amountText|$normalizedMerchant|$normalizedPage"
                    }
                    val meta = ContentValues().apply {
                        put("transaction_id", rowId)
                        put("package_name", pkg)
                        put("amount", amount)
                        put("trade_no", normalizedTradeNo.takeIf { it.isNotEmpty() })
                        put("merchant", normalizedMerchant.takeIf { it.isNotEmpty() })
                        put("page_hash", normalizedPage.takeIf { it.isNotEmpty() })
                        put("signature", signature)
                        put("happened_at", happenedAtSec)
                        put("created_at", System.currentTimeMillis())
                    }
                    db.insertWithOnConflict(
                        META_TABLE,
                        null,
                        meta,
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
            } catch (e: Exception) {
                PaymentWatchDebug.log(context, "去重", "记录支付指纹失败: ${e.message}")
            }
            return rowId
        } finally {
            try {
                db?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun ensurePaymentMetaTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $META_TABLE (" +
                "transaction_id INTEGER PRIMARY KEY, " +
                "package_name TEXT, amount REAL, trade_no TEXT, merchant TEXT, " +
                "page_hash TEXT, signature TEXT, happened_at INTEGER, created_at INTEGER)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_payment_capture_meta_trade_no " +
                "ON $META_TABLE(package_name, trade_no)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_payment_capture_meta_signature " +
                "ON $META_TABLE(package_name, signature)"
        )
    }

    private fun execPragma(db: SQLiteDatabase, pragma: String) {
        // Android SQLite 对返回结果集的 PRAGMA 不允许走 execSQL，必须使用 rawQuery。
        db.rawQuery("PRAGMA $pragma", null).use { it.moveToFirst() }
    }

    private fun tableNames(db: SQLiteDatabase): Set<String> = try {
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c ->
            buildSet { while (c.moveToNext()) c.getString(0)?.let { add(it) } }
        }
    } catch (_: Exception) {
        emptySet()
    }

    private fun tableColumns(db: SQLiteDatabase, table: String): Set<String> = try {
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            buildSet { while (c.moveToNext()) c.getString(1)?.let { add(it) } }
        }
    } catch (_: Exception) {
        emptySet()
    }

    private fun resolveCurrentLedgerId(context: Context, ledgers: List<QuickLedger>): Long? {
        val fromPrefs = try {
            val prefs = context.getSharedPreferences(FLUTTER_PREFS, Context.MODE_PRIVATE)
            when (val v = prefs.all[KEY_CURRENT_LEDGER]) {
                is Long -> v
                is Int -> v.toLong()
                is String -> v.toLongOrNull()
                else -> null
            }
        } catch (_: Exception) {
            null
        }
        if (fromPrefs != null && ledgers.any { it.id == fromPrefs }) return fromPrefs
        return null
    }

    private fun lookupCategoryByNote(
        db: SQLiteDatabase,
        categories: List<QuickCategory>,
        ledgerId: Long,
        type: String,
        note: String?,
    ): Long? {
        val key = note?.trim().orEmpty()
        if (key.isEmpty()) return null
        return try {
            db.rawQuery(
                "SELECT category_id FROM transactions WHERE type = ? AND ledger_id = ? " +
                    "AND category_id IS NOT NULL AND TRIM(note) = ? ORDER BY id DESC LIMIT 1",
                arrayOf(type, ledgerId.toString(), key),
            ).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }?.takeIf { id -> categories.any { it.id == id && it.kind == type } }
        } catch (_: Exception) {
            null
        }
    }

    private fun lookupCategoryByMerchant(
        db: SQLiteDatabase,
        categories: List<QuickCategory>,
        ledgerId: Long,
        type: String,
        packageName: String?,
        merchant: String?,
    ): Long? {
        val merchantKey = merchant?.trim().orEmpty()
        val pkg = packageName?.trim().orEmpty()
        if (merchantKey.isEmpty() || pkg.isEmpty()) return null
        if (META_TABLE !in tableNames(db)) return null
        return try {
            db.rawQuery(
                "SELECT t.category_id FROM $META_TABLE m " +
                    "JOIN transactions t ON t.id = m.transaction_id " +
                    "WHERE t.type = ? AND t.ledger_id = ? AND t.category_id IS NOT NULL " +
                    "AND m.package_name = ? AND TRIM(m.merchant) = ? " +
                    "ORDER BY t.id DESC LIMIT 1",
                arrayOf(type, ledgerId.toString(), pkg, merchantKey),
            ).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }?.takeIf { id -> categories.any { it.id == id && it.kind == type } }
        } catch (_: Exception) {
            null
        }
    }

    private fun lastUsedId(db: SQLiteDatabase, sql: String): Long? {
        return try {
            db.rawQuery(sql, null).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}