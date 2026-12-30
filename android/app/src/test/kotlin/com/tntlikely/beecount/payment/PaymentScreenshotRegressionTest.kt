package com.tntlikely.beecount.payment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 24 张真实支付截图的回归测试（对应 docs/payment-recognition-regression.md）。
 * 每次改动 PaymentPageAnalyzer / PaymentScreenOcr / 识别规则后都必须跑本类，保证这 24 张图识别结果不退化。
 */
class PaymentScreenshotRegressionTest {
    private val rules = PaymentRules(
        version = 11,
        successMarkers = listOf(
            "支付成功", "付款成功", "转账成功", "扣款成功", "支付完成", "付款完成",
            "缴费成功", "交易成功", "交易完成", "充值成功", "代付成功"
        ),
        rejectMarkers = listOf(
            "支付失败", "付款失败", "交易失败", "扣款失败", "支付超时", "交易关闭", "已取消", "待支付", "待付款",
            "等待付款", "未支付", "收款成功", "已收款", "已收钱", "已存入零钱", "退款成功", "已退款", "已全额退款",
            "退款到账", "退款中"
        ),
        compositeRules = emptyList(),
        strongAmountLabels = setOf("实付款", "实付", "付款金额", "支付金额", "扣款金额", "交易金额"),
        otherAmountLabels = setOf("订单金额", "应付金额", "合计", "总计"),
        ocrStatusPrefixes = listOf("当前状态", "交易状态", "支付状态", "付款状态", "订单状态", "当前进度", "状态"),
        noiseAmountWords = listOf(
            "优惠", "立减", "已减", "减免", "折扣", "红包", "积分", "原价", "节省", "抵扣",
            "返现", "奖励", "余额", "额度", "券"
        ),
        originalLabels = listOf("原价", "商品原价", "商品总价", "商品金额", "订单金额", "门市价"),
        discountLabels = listOf(
            "已优惠", "优惠", "立减", "已减", "减免", "折扣", "红包", "抵扣", "节省", "立减券", "优惠券"
        ),
        merchantLabels = listOf(
            "收款方全称", "收款方名称", "商户全称", "商户名称", "商家名称", "对方全称", "对方名称", "收款方",
            "付款方", "对方账户", "交易对象", "收款人", "商家", "店铺名称", "店铺", "卖家", "商品", "商品名称"
        ),
        merchantBlacklist = setOf(
            "完成", "返回", "查看详情", "查看账单", "账单详情", "账单", "支付方式", "付款方式", "支付奖励", "积分",
            "查看订单", "订单详情", "我知道了", "确定", "确认", "取消", "再逛逛", "继续购物", "首页", "我的", "分享",
            "领取", "去评价", "评价", "更多", "收起", "展开", "客服", "帮助", "优惠", "立减", "原价", "已优惠", "已省",
            "实付款", "支付成功", "付款成功", "交易成功", "已支付", "微信支付", "支付宝", "银行卡", "零钱", "余额",
            "花呗", "信用卡", "关闭", "重试", "下载", "打开", "复制", "去完成", "查看凭证", "发票", "记一笔", "返回商家",
            "完成支付", "支付详情", "查看支付结果", "支付凭证", "收货地址", "收货人", "收货信息", "配送方式", "运费",
            "订单信息", "查看物流", "提醒发货", "确认收货", "联系客服", "商品总价", "商品金额", "订单编号", "当前状态",
            "支付状态", "交易状态", "订单状态", "商品", "收单机构", "商户单号", "交易单号", "支付时间", "付款时间", "付款方式",
            "支付凭证", "账单详情", "交易详情", "主页", "小票", "交易服务"
        ),
        merchantBadSubstrings = listOf(
            "¥", "￥", "成功", "失败", "优惠", "支付方式", "付款方式", "订单号", "单号", "交易号", "时间", "二维码",
            "条形码", "验证码", "密码", "返回", "完成", "查看", "评价", "客服", "发票", "积分", "奖励", "原价", "立减",
            "折扣", "能量", "葵花籽", "领取", "碰友节", "银行"
        ),
        tradeNoLabels = listOf("交易单号", "商户单号", "订单编号", "订单号", "交易号", "支付订单号", "流水号"),
        categoryRules = emptyList(),
        timeCategoryRules = emptyList(),
    ).withTestExtras()

    private fun analyze(pkg: String, lines: List<String>): PaymentCandidate? =
        PaymentPageAnalyzer.analyze(pkg, lines, rules)

    // 图1 支付宝：扫二维码付款-给示例收款人，历史账单
    @Test
    fun image01_alipayQrTransfer_merchantFromTitle() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "扫二维码付款-给示例收款人", "-240.00", "当前状态 支付成功", "收款方备注", "二维码收款",
                "付款方留言", "四人保单", "支付方式", "中国银行储蓄卡(0001)",
                "转账时间 2024年1月1日 12:00:00", "转账单号", "10000000002024010100000000000001", "账单服务"
            )
        )
        assertNotNull(c)
        assertEquals(240.00, c!!.amount, 0.001)
        assertEquals("示例收款人", c.merchant)
        assertNull(c.originalAmount)
        assertNull(c.discountAmount)
    }

    // 图2 支付宝：银盛国际旅行社账单详情，历史账单
    @Test
    fun image02_alipayTravelBillDetail() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "账单详情", "银盛国际旅行社（北京）有限公司", "-4,220.00", "交易成功",
                "支付时间 2024-01-01 12:00:00", "付款方式", "余额宝", "商品说明", "银盛国际旅行社（北京）有限公司",
                "支付奖励", "立即领取100积分，去换生活好物", "收单机构", "上海富友支付服务股份有限公司",
                "清算机构", "中国银联股份有限公司", "收款方全称", "银盛国际旅行社（北京）有限公司", "更多"
            )
        )
        assertNotNull(c)
        assertEquals(4220.00, c!!.amount, 0.001)
        assertEquals("银盛国际旅行社（北京）有限公司", c.merchant)
        assertNull(c.originalAmount)
        assertNull(c.discountAmount)
    }

    // 图3 微信：示例好友（**安），金额下方有公益链接噪声
    @Test
    fun image03_wechatLiangge_merchantAboveAmount() {
        val c = analyze(
            "com.tencent.mm",
            listOf("支付成功", "示例好友（**安）", "¥38.00", "关爱亚洲黑熊", "完成")
        )
        assertNotNull(c)
        assertEquals(38.00, c!!.amount, 0.001)
        assertEquals("示例好友（**安）", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图4 云闪付：暖气缴费，实付/原价/优惠正确，无商户时不要抓“云闪付App”
    @Test
    fun image04_unionpayHeating() {
        val c = analyze(
            "com.unionpay",
            listOf(
                "支付成功", "完成", "¥2502.23", "¥2532.23", "手机闪付暖气缴费满500元...", "- ¥30.00",
                "订单信息", "云闪付App", "付款方式"
            )
        )
        assertNotNull(c)
        assertEquals(2502.23, c!!.amount, 0.001)
        assertEquals(2532.23, c.originalAmount!!, 0.001)
        assertEquals(30.00, c.discountAmount!!, 0.001)
        assertNull(c.merchant)
    }

    // 图5 支付宝：嘉华教育账单详情，有“商品”字段时优先用商品名当备注
    @Test
    fun image05_alipayJiahua_prefersProductField() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "嘉华教育", "-7300.00", "当前状态 支付成功", "商品", "嘉华教育", "商户全称",
                "北京嘉华前程教育科技有限责任公司", "收单机构", "中国工商银行股份有限公司牡丹卡中心",
                "清算机构", "中国银联股份有限公司", "支付时间 2022年11月9日 16:40:08", "支付方式",
                "交易单号", "42000000000000000000001", "商户单号", "0007279", "账单服务"
            )
        )
        assertNotNull(c)
        assertEquals(7300.00, c!!.amount, 0.001)
        assertEquals("嘉华教育", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图6 支付宝：日照市强盛商城
    @Test
    fun image06_alipayRizhaoMall() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "支付成功", "¥1999.86", "日照市强盛商城", "¥2000.00", "现金抵价券", "-¥0.14",
                "付款方式", "中信银行信用卡(0002)", "支付有福利", "+100 支付宝积分", "30元 全场原价商品券"
            )
        )
        assertNotNull(c)
        assertEquals(1999.86, c!!.amount, 0.001)
        assertEquals(2000.00, c.originalAmount!!, 0.001)
        assertEquals(0.14, c.discountAmount!!, 0.001)
        assertEquals("日照市强盛商城", c.merchant)
    }

    // 图7 微信：收款到账通知列表，不识别
    @Test
    fun image07_wechatReceiptList_rejected() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "收款金额", "¥17.00", "汇总 今日第198笔收款，共计 ¥11954.50",
                "备注 收款成功，已存入零钱。点击可查看详情", "查看详情", "16:27", "个人收款服务",
                "收款到账通知", "02月09日 16:27", "收款金额", "¥62.00", "汇总 今日第199笔收款，共计¥12016.50",
                "备注 收款成功，已存入零钱。点击可查看详情"
            )
        )
        assertNull(c)
    }

    // 图8 支付宝：当当网
    @Test
    fun image08_alipayDangdang() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "支付成功", "¥8.90", "当当网", "¥15.90", "小程序专享优惠券", "¥2.00",
                "商家单品优惠抵扣", "¥5.00", "交易方式", "花呗", "支付有福利", "获得2.00元现金奖励",
                "到店支付得现金,攒5.00元可提现", "1.5元", "话费券", "淘宝充值中心", "满100元可用",
                "0.18元", "生活缴费红包", "生活缴费", "缴费立减"
            )
        )
        assertNotNull(c)
        assertEquals(8.90, c!!.amount, 0.001)
        assertEquals(15.90, c.originalAmount!!, 0.001)
        assertEquals(7.00, c.discountAmount!!, 0.001)
        assertEquals("当当网", c.merchant)
    }

    // 图9 微信：京东，金额下方有“抢京东神券”广告
    @Test
    fun image09_wechatJd_merchantAboveAmount() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "支付成功", "京东", "¥11179.00", "2.79元抢500g东北大米", "抢京东神券", "领取",
                "1分钱 做好事 >", "返回商家"
            )
        )
        assertNotNull(c)
        assertEquals(11179.00, c!!.amount, 0.001)
        assertEquals("京东", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图10 支付宝：消息盒子“支付消息”列表，不识别
    @Test
    fun image10_alipayPaymentMessageList_skipped() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "服务消息", "支付消息", "备用金", "21:54", "付款成功", "¥501.99", "查看详情",
                "付款方式 账户余额，建设银行储蓄卡(0003)", "交易对象 备用金", "支付奖励", "限时领12积分",
                "转账", "21:52", "收到一笔转账", "¥500.00", "查看详情"
            )
        )
        assertNull(c)
    }

    // 图11 支付宝：瑞锦黄金
    @Test
    fun image11_alipayRuijinGold() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "支付成功", "¥2503.00", "瑞锦黄金", "¥2503.00", "交易方式", "余额宝(转出资金付款)",
                "支付有福利", "+40 支付宝积分", "限时领5倍积分，0元兑好礼", "2元 全场券", "茶百道", "满25元可用"
            )
        )
        assertNotNull(c)
        assertEquals(2503.00, c!!.amount, 0.001)
        assertEquals("瑞锦黄金", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图12 支付宝：大润发优鲜
    @Test
    fun image12_alipayRtdFresh() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "支付成功", "¥61.34", "大润发优鲜", "¥81.34", "杭州暑期数字消费券", "¥20.00",
                "交易方式", "余额宝(转出资金付款)", "本店有优惠", "5元", "全场券", "满39元可用", "去使用",
                "支付有福利", "+5 支付宝积分"
            )
        )
        assertNotNull(c)
        assertEquals(61.34, c!!.amount, 0.001)
        assertEquals(81.34, c.originalAmount!!, 0.001)
        assertEquals(20.00, c.discountAmount!!, 0.001)
        assertEquals("大润发优鲜", c.merchant)
    }

    // 图13 微信：盛达贸易账单详情，不能被“全部账单”误判成列表页，且优先“商品”字段
    @Test
    fun image13_wechatBillDetailShengda() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "全部账单", "盛达贸易", "-299.00", "当前状态 支付成功", "支付时间 2025年2月20日 17:02:22",
                "商品", "盛达贸易", "商户全称", "新化县盛达贸易有限公司", "收单机构", "财付通支付科技有限公司",
                "支付方式", "零钱", "交易单号", "4200000000000000000000000002", "商户单号",
                "17000000000000000001sampleM", "商家小程序", "对外收款", "账单服务"
            )
        )
        assertNotNull(c)
        assertEquals(299.00, c!!.amount, 0.001)
        assertEquals("盛达贸易", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图14 支付宝：麦当劳，优惠行“消费券/红包”不能盖过真实商户
    @Test
    fun image14_alipayMcdonalds() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "支付成功", "¥139.70", "麦当劳", "¥200.00", "深圳宝安区消费券", "¥60.00",
                "暖冬消费节红包", "¥0.30", "交易方式", "花呗", "本店有优惠", "麦当劳", "优惠券礼包"
            )
        )
        assertNotNull(c)
        assertEquals(139.70, c!!.amount, 0.001)
        assertEquals(200.00, c.originalAmount!!, 0.001)
        assertEquals(60.30, c.discountAmount!!, 0.001)
        assertEquals("麦当劳", c.merchant)
    }

    // 图15 支付宝：转账成功，收款方名称跨列
    @Test
    fun image15_alipayTransferSuccess_toYuhui() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "转账成功", "¥20000.00", "收款方", "付款方式", "示例对象(**慧)", "账户余额",
                "示例对象（**慧）备注", "通知对方", "+3 支付宝积分", "支付宝小荷包",
                "2元 无金额门槛红包", "免费领"
            )
        )
        assertNotNull(c)
        assertEquals(20000.00, c!!.amount, 0.001)
        assertEquals("示例对象(**慧)", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图16 微信：中百仓储超市，原价/优惠左右分栏多行
    @Test
    fun image16_wechatZhongbai_originalAndMultiLineDiscount() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "支付成功", "中百仓储超市有限公司", "¥2.62", "原价", "¥10.62", "优惠",
                "工商银行5元立减金", "¥5.00", "工行储蓄卡立减金", "¥2.00", "工行储蓄卡立减金", "¥1.00", "完成"
            )
        )
        assertNotNull(c)
        assertEquals(2.62, c!!.amount, 0.001)
        assertEquals(10.62, c.originalAmount!!, 0.001)
        assertEquals(8.00, c.discountAmount!!, 0.001)
        assertEquals("中百仓储超市有限公司", c.merchant)
    }

    // 图17 微信账单详情：京东商城平台商户，商品是订单号时回退到标题商户
    @Test
    fun image17_wechatJdBillDetail_skuIsOrderNo() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "全部账单", "京东商城平台商户", "-0.01", "当前状态 支付成功", "支付时间 2023年12月16日 21:31:29",
                "商品", "京东-订单编号286977524546", "收单机构", "财付通支付科技有限公司", "支付方式", "零钱通",
                "由网联清算有限公司提供付款清算服务", "交易单号", "4200000000000000000000000003",
                "商户单号", "7100000000000000000000000004", "商家订单中心", "京喜", "账单服务"
            )
        )
        assertNotNull(c)
        assertEquals(0.01, c!!.amount, 0.001)
        assertEquals("京东商城平台商户", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图18 支付宝：海底捞，多个大于实付的优惠行，原价=实付+所有优惠
    @Test
    fun image18_alipayHaidilao_sumDiscountsToOriginal() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "支付成功", "¥47.28", "海底捞火锅(东方夏哈顿店)", "¥212.00", "商家专享券", "¥99.00",
                "商家折扣", "¥65.72", "交易方式", "余额宝(转出资金付款)", "本店有优惠", "9元",
                "点餐优惠周卡", "1.99购3次满减优惠", "支付有福利"
            )
        )
        assertNotNull(c)
        assertEquals(47.28, c!!.amount, 0.001)
        assertEquals(212.00, c.originalAmount!!, 0.001)
        assertEquals(164.72, c.discountAmount!!, 0.001)
        assertEquals("海底捞火锅(东方夏哈顿店)", c.merchant)
    }

    // 图19 微信账单详情：美团平台商户，商品是订单号时回退到标题商户
    @Test
    fun image19_wechatMeituanBillDetail_skuIsOrderNo() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "美团平台商户", "-12.90", "当前状态 支付成功", "支付时间 2023年2月17日 15:52:14",
                "商品", "美团订单-23000000000000000000000000000006", "收单机构", "北京钱袋宝支付技术有限公司",
                "由中国银联股份有限公司提供收款清算服务", "支付方式", "零钱", "交易单号",
                "4200000000000000000000000005", "商户单号", "23000000000000000000000000000006",
                "商家小程序", "美团｜外卖美食买菜", "酒店电影购物"
            )
        )
        assertNotNull(c)
        assertEquals(12.90, c!!.amount, 0.001)
        assertEquals("美团平台商户", c.merchant)
        assertNull(c.discountAmount)
    }

    // 图20 支付宝：奖励选择页“收款方”与“收款方金额”两列并存
    @Test
    fun image20_alipayRewardPage_recipientAcrossColumns() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "支付成功", "¥200.00", "收款方", "收款金额", "*明", "¥210.00", "长春消费券", "¥10.00",
                "付款方式", "浦发银行信用卡(0004)", "到店付款有奖励", "以下奖励任选一个",
                "支付宝积分", "6个", "饿了么红包", "15元", "3元公交券", "1份", "选我"
            )
        )
        assertNotNull(c)
        assertEquals(200.00, c!!.amount, 0.001)
        assertEquals(210.00, c.originalAmount!!, 0.001)
        assertEquals(10.00, c.discountAmount!!, 0.001)
        assertEquals("*明", c.merchant)
    }

    // 图21 其他支付成功页（截图中无 App 标识，测试按云闪付包名）：无商户名
    @Test
    fun image21_greenSuccessPage_noMerchant() {
        val c = analyze(
            "com.unionpay",
            listOf(
                "支付成功", "¥18.89", "¥29.89", "优惠券", "-¥1.00", "银行卡优惠", "-¥10.00",
                "支付方式", "银行卡支付", "完成"
            )
        )
        assertNotNull(c)
        assertEquals(18.89, c!!.amount, 0.001)
        assertEquals(29.89, c.originalAmount!!, 0.001)
        assertEquals(11.00, c.discountAmount!!, 0.001)
        assertNull(c.merchant)
    }

    // 图22 支付宝账单列表：多笔记录，无成功标记，不识别
    @Test
    fun image22_alipayBillList_notRecognized() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "*示例", "开具证明", "1月", "支出 ¥580.00 收入 ¥0.00",
                "扫收钱码付款-给*示例", "-80.00", "商业服务", "01-07 13:23",
                "扫收钱码付款-给*示例", "-100.00", "商业服务", "01-07 13:23",
                "扫收钱码付款-给*示例", "-100.00", "商业服务", "01-07 13:22",
                "扫收钱码付款-给*示例", "-100.00", "商业服务", "01-07 13:21"
            )
        )
        assertNull(c)
    }

    // 图23 支付宝账单详情：代付成功，商品说明优先作为备注
    @Test
    fun image23_alipayDaifuSuccess_productDescription() {
        val c = analyze(
            "com.eg.android.AlipayGphone",
            listOf(
                "账单详情", "示例代付人", "-158.00", "代付成功", "支付时间 2024-01-02 12:00:00",
                "付款方式", "账户余额", "商品说明", "担保交易--【国药健康】医用退热凝胶", "申请人", "示例代付人",
                "138******00", "支付奖励", "支付获45积分(已翻3倍)", "订单号", "20240000000000000000000000000007",
                "账单管理", "账单分类", "亲友代付", "标签和备注", "添加", "计入收支"
            )
        )
        assertNotNull(c)
        assertEquals(158.00, c!!.amount, 0.001)
        assertEquals("担保交易--【国药健康】医用退热凝胶", c.merchant)
        assertNull(c.discountAmount)
    }
    // 图24 微信账单详情：页面顶部有「主页 / 交易详情」页签，不能把「交易详情」当商户或备注
    @Test
    fun image24_wechatBillDetail_sampleMerchant_ignoresTradeDetailTab() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "23:38", "示例商户", "留言", "主页", "交易详情", "-6.00", "示例商户",
                "当前状态 支付成功", "收单机构 财付通支付科技有限公司",
                "支付时间 2026年01月01日 12:00:00", "支付方式 广州农商银行储蓄卡(0000)",
                "交易单号 4500000000202612290000000001", "经营单号 10370000002026122900000000000001",
                "小票", "交易服务", "对订单有疑惑", "发起群收款", "本服务由财付通提供"
            )
        )
        assertNotNull(c)
        assertEquals(6.00, c!!.amount, 0.001)
        assertEquals("示例商户", c.merchant)
        assertEquals("4500000000202612290000000001", c.tradeNo)
        assertNotNull(c.occurredAtMs)
        assertNull(c.originalAmount)
        assertNull(c.discountAmount)
    }

    // 图26 微信账单详情（从钱包账单页进入的 WebView）：示例商户 -6.00，2026-12-30 08:57:03
    @Test
    fun image26_wechatBillDetail_sampleMerchant_dec30() {
        val c = analyze(
            "com.tencent.mm",
            listOf(
                "11:16", "示例商户", "-6.00", "当前状态 支付成功",
                "收单机构 财付通支付科技有限公司",
                "支付时间 2026年01月02日 12:00:00",
                "支付方式 广州农商银行储蓄卡(0000)",
                "交易单号 4500000000202612300000000002",
                "经营单号 10370000002026123000000000000002",
                "小票", "账单服务", "对订单有疑惑", "发起群收款",
                "申请电子凭证", "收款方服务",
            )
        )
        assertNotNull(c)
        assertEquals(6.00, c!!.amount, 0.001)
        assertEquals("示例商户", c.merchant)
        assertEquals("4500000000202612300000000002", c.tradeNo)
        assertNotNull(c.occurredAtMs)
        assertNull(c.originalAmount)
        assertNull(c.discountAmount)
    }
}
