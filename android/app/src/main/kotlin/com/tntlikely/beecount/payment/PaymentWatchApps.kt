package com.tntlikely.beecount.payment

/**
 * 付款页监听白名单：只有这些包名的事件才会被处理，其余 App 的事件直接丢弃。
 *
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
        WatchedApp("com.smile.gifmaker", "快手"),
        WatchedApp("com.xingin.xhs", "小红书"),
        WatchedApp("com.unionpay", "云闪付"),
        WatchedApp("com.tencent.mobileqq", "QQ"),
        WatchedApp("com.sdu.didi.psnger", "滴滴出行"),
    )

    private val byPackage: Map<String, WatchedApp> = ALL.associateBy { it.packageName }

    val packageNames: Array<String> = ALL.map { it.packageName }.toTypedArray()

    fun find(packageName: String): WatchedApp? = byPackage[packageName]
}