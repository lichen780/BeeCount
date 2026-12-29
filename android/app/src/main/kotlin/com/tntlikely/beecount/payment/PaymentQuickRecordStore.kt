package com.tntlikely.beecount.payment

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.Calendar
import java.util.UUID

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
    val lastAccountId: Long?,
)

/** 通知栏展示用的当前账本支出汇总。 */
data class ExpenseSummary(
    val currency: String,
    val todayExpense: Double,
    val monthExpense: Double,
)

/** 数据库里与当前支付页「同金额 + 同日期」的已有记录。 */
data class ExistingTransactionMatch(
    val count: Int,
    val happenedAtSec: Long,
    val note: String?,
    /** 这笔支付页所属日期是否为今天；false 表示隔天再次打开的旧订单。 */
    val isToday: Boolean,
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
    fun load(context: Context): QuickRecordLoadResult {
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
     * 直接写入一条交易到 transactions 表，返回新行 id。
     * 失败会抛异常，由面板弹出 Toast 提示（不静默吞掉）。
     */
    /**
     * 按「金额 + 交易日期」查询数据库里是否已有支出记录（永久有效，只要数据库里有这条数据）。
     * 日期按支付页上的支付时间（读不到时用当前时间）所在的本地自然日计算。
     * 数据库不存在/读取失败时返回 null（调用方按「没有重复」继续，不阻塞记账）。
     */
    fun findSameAmountOnDate(
        context: Context,
        amount: Double,
        atMs: Long = System.currentTimeMillis(),
        nowMs: Long = System.currentTimeMillis(),
    ): ExistingTransactionMatch? {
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
            val typeFilter = if ("type" in columns) "type = 'expense' AND " else ""
            val orderCol = if ("happened_at" in columns) "happened_at" else "id"
            val noteExpr = if ("note" in columns) "note" else "NULL"
            var count = 0
            var sampleAt = 0L
            var sampleNote: String? = null
            db.rawQuery(
                "SELECT $orderCol, $noteExpr FROM transactions " +
                    "WHERE $typeFilter ABS(amount - ?) <= 0.005 " +
                    "AND happened_at >= ? AND happened_at < ? " +
                    "ORDER BY happened_at DESC",
                arrayOf(target.toString(), startSec.toString(), endSec.toString()),
            ).use { c ->
                count = c.count
                if (c.moveToFirst()) {
                    sampleAt = if (c.isNull(0)) 0L else c.getLong(0)
                    sampleNote = if (c.isNull(1)) null else c.getString(1)
                }
            }
            if (count <= 0) return null
            return ExistingTransactionMatch(
                count = count,
                happenedAtSec = sampleAt,
                note = sampleNote,
                isToday = dayStartMs == todayStartMs,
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
            try {
                return db.insertOrThrow("transactions", null, values)
            } catch (e: android.database.sqlite.SQLiteException) {
                val msg = e.message ?: ""
                // 兼容 v30 之前没有 currency_code / native_amount 列的旧库：去掉两列重试一次
                if (msg.contains("no column", ignoreCase = true) ||
                    msg.contains("has no column", ignoreCase = true)
                ) {
                    values.remove("currency_code")
                    values.remove("native_amount")
                    return db.insertOrThrow("transactions", null, values)
                }
                throw e
            }
        } finally {
            try {
                db?.close()
            } catch (_: Exception) {
            }
        }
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