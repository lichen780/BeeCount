import 'dart:convert';
import 'dart:io' show Platform;

import 'package:flutter/services.dart';

/// 原生无障碍服务识别出的一笔「付款成功」草稿。
class PaymentDraft {
  const PaymentDraft({
    required this.id,
    required this.packageName,
    required this.appName,
    required this.amount,
    this.merchant,
    this.tradeNo,
    required this.detectedAt,
    this.rawText,
  });

  final String id;
  final String packageName;
  final String appName;
  final double amount;
  final String? merchant;
  final String? tradeNo;
  final DateTime detectedAt;
  final String? rawText;

  factory PaymentDraft.fromJson(Map<String, dynamic> json) {
    final amount = (json['amount'] as num?)?.toDouble() ?? 0;
    final ts = (json['detectedAt'] as num?)?.toInt() ?? 0;
    final merchant = json['merchant']?.toString();
    final tradeNo = json['tradeNo']?.toString();
    return PaymentDraft(
      id: (json['id'] ?? '').toString(),
      packageName: (json['packageName'] ?? '').toString(),
      appName: (json['appName'] ?? '').toString(),
      amount: amount,
      merchant: (merchant == null || merchant.isEmpty) ? null : merchant,
      tradeNo: (tradeNo == null || tradeNo.isEmpty) ? null : tradeNo,
      detectedAt:
          ts > 0 ? DateTime.fromMillisecondsSinceEpoch(ts) : DateTime.now(),
      rawText: json['rawText']?.toString(),
    );
  }

  /// 写进记账页备注：如「微信 · 瑞幸咖啡」；没有商户时只写 App 名。
  String get note {
    final m = merchant?.trim();
    if (m != null && m.isNotEmpty) return '$appName · $m';
    return appName.isEmpty ? '付款' : appName;
  }
}

/// 付款页监听支持的单个 App 及其开关状态。
class PaymentWatchedApp {
  const PaymentWatchedApp({
    required this.packageName,
    required this.label,
    required this.enabled,
  });

  final String packageName;
  final String label;
  final bool enabled;

  /// 随 APK 内置的 App 图标资源，不依赖本机安装包或系统图标读取。
  String? get iconAsset => _builtinAppIcons[packageName];

  static const Map<String, String> _builtinAppIcons = {
    'com.tencent.mm': 'assets/payment_apps/wechat.png',
    'com.eg.android.AlipayGphone': 'assets/payment_apps/alipay.png',
    'com.ss.android.ugc.aweme': 'assets/payment_apps/douyin.png',
    'com.ss.android.ugc.aweme.lite': 'assets/payment_apps/douyin_lite.png',
    'com.taobao.taobao': 'assets/payment_apps/taobao.png',
    'com.tmall.wireless': 'assets/payment_apps/tmall.png',
    'com.jingdong.app.mall': 'assets/payment_apps/jd.png',
    'com.xunmeng.pinduoduo': 'assets/payment_apps/pinduoduo.png',
    'com.sankuai.meituan': 'assets/payment_apps/meituan.png',
    'com.unionpay': 'assets/payment_apps/unionpay.png',
    'com.sdu.didi.psnger': 'assets/payment_apps/didi.png',
  };

  factory PaymentWatchedApp.fromJson(Map<String, dynamic> json) {
    return PaymentWatchedApp(
      packageName: (json['packageName'] ?? '').toString(),
      label: (json['label'] ?? '').toString(),
      enabled: json['enabled'] == true,
    );
  }
}

/// 原生底部快记面板「保存账单」直接写入数据库后记录的一条事件。
/// 回到 App 时取回，用于刷新首页/统计并提示用户。
class NativeSavedBill {
  const NativeSavedBill({
    required this.summary,
    required this.appName,
    required this.amount,
    required this.time,
  });

  final String summary;
  final String appName;
  final double amount;
  final DateTime time;

  factory NativeSavedBill.fromJson(Map<String, dynamic> json) {
    final ts = (json['time'] as num?)?.toInt() ?? 0;
    return NativeSavedBill(
      summary: (json['summary'] ?? '').toString(),
      appName: (json['app'] ?? '').toString(),
      amount: (json['amount'] as num?)?.toDouble() ?? 0,
      time: ts > 0 ? DateTime.fromMillisecondsSinceEpoch(ts) : DateTime.now(),
    );
  }
}

/// 付款完成页监听（Android 无障碍服务）的 Dart 侧桥接。
///
/// 原生服务检测到「支付成功 / 付款成功」页（无障碍节点，微信无节点时用截图 OCR）后，
/// 直接在付款页底部弹出「记得记账」快记面板，保存时由原生侧写入 BeeCount 的 SQLite，
/// 不跳转 App；只有数据库不可用时才退回旧流程：存草稿 + 拉起 MainActivity，
/// 再通过本通道的 `onPaymentDetected` 唤醒 Dart 去 [consumePending] 取草稿。
class PaymentWatchService {
  PaymentWatchService._();

  static final PaymentWatchService instance = PaymentWatchService._();

  static const MethodChannel _channel =
      MethodChannel('com.tntlikely.beecount/payment_watch');

  /// 与截图自动记账一致：Google Play 版本不包含无障碍监听能力。
  static const bool _isGooglePlayBuild =
      bool.fromEnvironment('GOOGLE_PLAY', defaultValue: false);

  bool get supported => Platform.isAndroid && !_isGooglePlayBuild;

  Future<void> Function()? _onDetected;
  bool _handlerInstalled = false;

  /// 注册原生唤醒回调。回调里自己调用 [consumePending] 并检查 App 是否在前台、
  /// 初始化是否完成，未就绪就等下一次 resume 再取（草稿仍在原生侧）。
  void init({required Future<void> Function() onDetected}) {
    _onDetected = onDetected;
    if (!supported || _handlerInstalled) return;
    _handlerInstalled = true;
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'onPaymentDetected') {
        try {
          await _onDetected?.call();
        } catch (_) {}
      }
      return null;
    });
  }

  /// 系统无障碍设置里是否已勾选「蜜蜂记账 · 付款页监听」。
  Future<bool> isEnabled() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>('isAccessibilityEnabled') ??
          false;
    } catch (_) {
      return false;
    }
  }

  /// 无障碍服务当前是否已连接（授权后系统 bind 成功）。
  Future<bool> isServiceConnected() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>('isServiceConnected') ?? false;
    } catch (_) {
      return false;
    }
  }

  Future<void> openAccessibilitySettings() async {
    if (!supported) return;
    try {
      await _channel.invokeMethod('openAccessibilitySettings');
    } catch (_) {}
  }

  /// 是否已授予系统「通知使用权」（支付通知作为无障碍识屏的补充通道，不读取短信）。
  Future<bool> isNotificationAccessEnabled() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>(
            'isNotificationAccessEnabled',
          ) ??
          false;
    } catch (_) {
      return false;
    }
  }

  Future<void> openNotificationAccessSettings() async {
    if (!supported) return;
    try {
      await _channel.invokeMethod('openNotificationAccessSettings');
    } catch (_) {}
  }

  /// 取走待确认草稿（取走即清空，原生侧 15 分钟过期）。
  Future<PaymentDraft?> consumePending() async {
    if (!supported) return null;
    try {
      final raw = await _channel.invokeMethod<String>('consumePendingPayment');
      if (raw == null || raw.isEmpty) return null;
      final map = jsonDecode(raw) as Map<String, dynamic>;
      final draft = PaymentDraft.fromJson(map);
      if (draft.id.isEmpty || draft.amount <= 0) return null;
      return draft;
    } catch (_) {
      return null;
    }
  }

  /// 取走「原地快记面板已直接写入数据库」的账单事件（取走即清空）。
  /// 原生侧直接写 SQLite 不会触发 Drift 的 watch 流，回到 App 时需要靠这里刷新。
  Future<List<NativeSavedBill>> consumeNativeSaved() async {
    if (!supported) return const [];
    try {
      final raw = await _channel.invokeMethod<String>('consumeNativeSaved');
      if (raw == null || raw.isEmpty) return const [];
      final decoded = jsonDecode(raw);
      if (decoded is! List) return const [];
      return decoded
          .whereType<Map>()
          .map((e) => NativeSavedBill.fromJson(Map<String, dynamic>.from(e)))
          .toList();
    } catch (_) {
      return const [];
    }
  }

  /// 当前支持监听的 App 列表及各自开关状态（用于设置页自定义）。
  Future<List<PaymentWatchedApp>> watchedApps() async {
    if (!supported) return const [];
    try {
      final raw = await _channel.invokeMethod<List<dynamic>>('getWatchedApps');
      return _parseWatchedApps(raw);
    } catch (_) {
      return const [];
    }
  }

  /// 开关某个 App 的付款页识别；至少保留一个 App。
  /// 返回更新后的完整列表；操作被拒绝或失败时返回 null。
  Future<List<PaymentWatchedApp>?> setWatchedApp(
    String packageName,
    bool enabled,
  ) async {
    if (!supported) return null;
    try {
      final res = await _channel.invokeMapMethod<String, dynamic>(
        'setWatchedApp',
        {'packageName': packageName, 'enabled': enabled},
      );
      if (res == null || res['ok'] != true) return null;
      return _parseWatchedApps(res['apps']);
    } catch (_) {
      return null;
    }
  }

  List<PaymentWatchedApp> _parseWatchedApps(Object? raw) {
    if (raw is! List) return const [];
    return raw
        .whereType<Map>()
        .map((e) => PaymentWatchedApp.fromJson(Map<String, dynamic>.from(e)))
        .where((e) => e.packageName.isNotEmpty && e.label.isNotEmpty)
        .toList();
  }

  // ---- 调试模式：原生侧悬浮日志窗 + 设置页查看/复制/分享识别日志 ----

  Future<bool> isDebugEnabled() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>('isDebugEnabled') ?? false;
    } catch (_) {
      return false;
    }
  }

  Future<void> setDebugEnabled(bool enabled) async {
    if (!supported) return;
    try {
      await _channel.invokeMethod('setDebugEnabled', {'enabled': enabled});
    } catch (_) {}
  }

  Future<List<String>> debugLogs() async {
    if (!supported) return const [];
    try {
      final raw = await _channel.invokeMethod<List<dynamic>>('getDebugLogs');
      return (raw ?? const []).map((e) => e.toString()).toList();
    } catch (_) {
      return const [];
    }
  }

  /// 带设备/系统/App 信息的完整日志报告（与原生悬浮窗「复制」的内容一致）。
  Future<String> debugReport() async {
    if (!supported) return '';
    try {
      return await _channel.invokeMethod<String>('getDebugReport') ?? '';
    } catch (_) {
      return '';
    }
  }

  Future<void> clearDebugLogs() async {
    if (!supported) return;
    try {
      await _channel.invokeMethod('clearDebugLogs');
    } catch (_) {}
  }

  /// 拉起系统分享面板发送调试日志；返回 false 表示分享没起来（调用方可退回复制）。
  Future<bool> shareDebugReport() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>('shareDebugReport') ?? false;
    } catch (_) {
      return false;
    }
  }

  /// 把 Dart 侧的处理进度也写进同一条调试日志（调试模式关闭时原生侧忽略）。
  Future<void> appendDebugLog(String tag, String message) async {
    if (!supported) return;
    try {
      await _channel.invokeMethod(
        'appendDebugLog',
        {'tag': tag, 'message': message},
      );
    } catch (_) {}
  }

  // ---- 后台保活：电池优化白名单 / 应用详情 / 通知栏保活（常驻通知前台服务） ----

  /// 是否已忽略电池优化（国产 ROM 还需另外允许自启动、后台活动）。
  Future<bool> isIgnoringBatteryOptimizations() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>(
            'isIgnoringBatteryOptimizations',
          ) ??
          false;
    } catch (_) {
      return false;
    }
  }

  /// 拉起系统「忽略电池优化」授权弹窗；已忽略时无动作。
  Future<void> requestIgnoreBatteryOptimizations() async {
    if (!supported) return;
    try {
      await _channel.invokeMethod('requestIgnoreBatteryOptimizations');
    } catch (_) {}
  }

  /// 打开本 App 的系统应用详情页（用于设置自启动、省电策略、后台锁定）。
  Future<void> openAppDetails() async {
    if (!supported) return;
    try {
      await _channel.invokeMethod('openAppDetails');
    } catch (_) {}
  }

  /// 设备/厂商/Android 版本与电池优化状态（用于设置页提示）。
  Future<Map<String, dynamic>> batteryInfo() async {
    if (!supported) return const {};
    try {
      final raw = await _channel.invokeMapMethod<String, dynamic>('getBatteryInfo');
      return raw ?? const {};
    } catch (_) {
      return const {};
    }
  }

  /// 是否开启「通知栏保活」（常驻前台服务通知）。
  Future<bool> isKeepAliveNotificationEnabled() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>(
            'isKeepAliveNotificationEnabled',
          ) ??
          false;
    } catch (_) {
      return false;
    }
  }

  /// 常驻通知的前台服务当前是否在运行。
  Future<bool> isKeepAliveNotificationRunning() async {
    if (!supported) return false;
    try {
      return await _channel.invokeMethod<bool>(
            'isKeepAliveNotificationRunning',
          ) ??
          false;
    } catch (_) {
      return false;
    }
  }

  Future<void> setKeepAliveNotificationEnabled(bool enabled) async {
    if (!supported) return;
    try {
      await _channel.invokeMethod(
        'setKeepAliveNotificationEnabled',
        {'enabled': enabled},
      );
    } catch (_) {}
  }

  // ---- 云端识别规则：更新关键词/金额标签/组合规则，无需重新安装 APK ----

  Future<Map<String, dynamic>> paymentRulesStatus() async {
    if (!supported) return const {};
    try {
      return await _channel.invokeMapMethod<String, dynamic>(
            'getPaymentRulesStatus',
          ) ??
          const {};
    } catch (_) {
      return const {};
    }
  }

  Future<Map<String, dynamic>> setPaymentRulesUrl(String url) async {
    if (!supported) return const {};
    try {
      return await _channel.invokeMapMethod<String, dynamic>(
            'setPaymentRulesUrl',
            {'url': url},
          ) ??
          const {};
    } catch (_) {
      return const {};
    }
  }

  Future<Map<String, dynamic>> refreshPaymentRules({String? url}) async {
    if (!supported) return const {};
    try {
      final args = <String, dynamic>{};
      if (url != null) args['url'] = url;
      return await _channel.invokeMapMethod<String, dynamic>(
            'refreshPaymentRules',
            args.isEmpty ? null : args,
          ) ??
          const {};
    } catch (e) {
      return {'ok': false, 'message': '更新失败：$e'};
    }
  }

  Future<Map<String, dynamic>> resetPaymentRulesUrl() async {
    if (!supported) return const {};
    try {
      return await _channel.invokeMapMethod<String, dynamic>(
            'resetPaymentRulesUrl',
          ) ??
          const {};
    } catch (_) {
      return const {};
    }
  }
}
