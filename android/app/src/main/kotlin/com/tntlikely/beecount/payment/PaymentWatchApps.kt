package com.tntlikely.beecount.payment

/**
 * 付款页监听支持的 App 列表。
 *
 * 默认全部启用，用户可在设置页「识别的应用」里逐项开关；
 * 选中结果保存在 [PaymentWatchStore] 的本地 SharedPreferences 中。
 * 新增 App 只需要在这里加一行（同时按需在
 * res/xml/payment_watch_accessibility.xml 的 packageNames 里补上包名）。
 */
data class WatchedApp(
    val packageName: String,
    val label: String,
)

object PaymentWatchApps {
    val ALL: List<WatchedApp> = listOf(
        WatchedApp("com.tencent.mm", "微信"),
        WatchedApp("com.eg.android.AlipayGphone", "支付宝"),
        WatchedApp("com.ss.android.ugc.aweme", "抖音"),
        WatchedApp("com.ss.android.ugc.aweme.lite", "抖音极速版"),
        WatchedApp("com.taobao.taobao", "淘宝"),
        WatchedApp("com.tmall.wireless", "天猫"),
        WatchedApp("com.jingdong.app.mall", "京东"),
        WatchedApp("com.xunmeng.pinduoduo", "拼多多"),
        WatchedApp("com.sankuai.meituan", "美团"),
        WatchedApp("com.unionpay", "云闪付"),
        WatchedApp("com.sdu.didi.psnger", "滴滴出行"),
    )

    private val byPackage: Map<String, WatchedApp> = ALL.associateBy { it.packageName }

    /** 记账备注里展示的支付渠道名；设置页仍使用 App 名「微信」。 */
    private val paymentChannelNames: Map<String, String> = mapOf(
        "com.tencent.mm" to "微信支付",
    )

    /** 全部支持包的默认集合；未自定义时监听这些 App。 */
    val defaultPackages: Set<String> = ALL.map { it.packageName }.toSet()

    val packageNames: Array<String> = ALL.map { it.packageName }.toTypedArray()

    fun find(packageName: String): WatchedApp? = byPackage[packageName]

    fun paymentDisplayName(packageName: String, fallback: String): String =
        paymentChannelNames[packageName] ?: fallback

    /** 快记面板的默认备注：「支付渠道 · 商户」，无商户时只有支付渠道。 */
    fun defaultNote(packageName: String, appLabel: String, merchant: String?): String {
        val name = merchant?.trim().orEmpty()
        val channel = paymentDisplayName(packageName, appLabel)
        return if (name.isNotEmpty()) "$channel · $name" else channel
    }
}