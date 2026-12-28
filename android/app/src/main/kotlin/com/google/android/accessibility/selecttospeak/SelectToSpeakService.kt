package com.google.android.accessibility.selecttospeak

import com.tntlikely.beecount.payment.PaymentWatchService

/**
 * 兼容入口：微信部分版本/账号会对第三方自动化无障碍服务做应用层节点清空
 * （MMAccessibilityDelegateWrap / AccExptService，参考钱迹等厂商公开说明），
 * 而系统自带的“选择朗读”组件名在部分真机上仍能读到完整节点树。
 *
 * 这里只做一个空壳，所有识别逻辑都在 [PaymentWatchService] 中；
 * 系统设置、授权检查、MainActivity 组件跳转统一使用本类全名。
 *
 * 仅用于侧载/非 Google Play 构建；不包含任何 Google 代码或朗读能力。
 */
class SelectToSpeakService : PaymentWatchService()
