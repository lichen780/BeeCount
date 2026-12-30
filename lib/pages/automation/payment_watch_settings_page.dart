import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:permission_handler/permission_handler.dart';

import '../../services/platform/payment_watch_service.dart';

/// 付款页自动记账设置（Android 无障碍服务）。
///
/// 开关本身由系统无障碍设置控制：本页只负责跳转系统设置、回显授权状态、
/// 展示监听的应用列表与注意事项，以及调试模式（悬浮日志窗 + 日志查看/复制/分享）。
class PaymentWatchSettingsPage extends StatefulWidget {
  const PaymentWatchSettingsPage({super.key});

  @override
  State<PaymentWatchSettingsPage> createState() =>
      _PaymentWatchSettingsPageState();
}

class _PaymentWatchSettingsPageState extends State<PaymentWatchSettingsPage>
    with WidgetsBindingObserver {
  bool _loading = true;
  bool _enabled = false;
  bool _connected = false;
  bool _notificationAccess = false;
  List<PaymentWatchedApp> _apps = const [];
  final Set<String> _updatingApps = {};

  bool _debugEnabled = false;
  List<String> _debugLogs = const [];
  Timer? _debugTimer;
  bool _togglingDebug = false;
  final ScrollController _logScroll = ScrollController();

  bool _batteryIgnored = false;
  Map<String, dynamic> _batteryInfo = const {};
  bool _keepAliveNotification = true;
  bool _keepAliveRunning = false;
  bool _togglingKeepAlive = false;

  Map<String, dynamic> _rulesStatus = const {};
  final TextEditingController _rulesUrlController = TextEditingController();
  bool _rulesUpdating = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _stopDebugTimer();
    _logScroll.dispose();
    _rulesUrlController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _refresh() async {
    final service = PaymentWatchService.instance;
    final enabled = await service.isEnabled();
    final connected = await service.isServiceConnected();
    final notificationAccess = await service.isNotificationAccessEnabled();
    final apps = await service.watchedApps();
    final debugEnabled = await service.isDebugEnabled();
    final debugLogs = await service.debugLogs();
    final batteryIgnored = await service.isIgnoringBatteryOptimizations();
    final batteryInfo = await service.batteryInfo();
    final keepAliveNotification =
        await service.isKeepAliveNotificationEnabled();
    final keepAliveRunning = await service.isKeepAliveNotificationRunning();
    final rulesStatus = await service.paymentRulesStatus();
    if (_rulesUrlController.text.trim().isEmpty) {
      _rulesUrlController.text = (rulesStatus['url'] ?? '').toString();
    }
    if (!mounted) return;
    setState(() {
      _enabled = enabled;
      _connected = connected;
      _notificationAccess = notificationAccess;
      _apps = apps;
      _debugEnabled = debugEnabled;
      _debugLogs = debugLogs;
      _batteryIgnored = batteryIgnored;
      _batteryInfo = batteryInfo;
      _keepAliveNotification = keepAliveNotification;
      _keepAliveRunning = keepAliveRunning;
      _rulesStatus = rulesStatus;
      _loading = false;
    });
    if (debugEnabled) {
      _startDebugTimer();
    } else {
      _stopDebugTimer();
    }
    _scrollLogsToBottom();
  }

  void _startDebugTimer() {
    _debugTimer ??= Timer.periodic(
      const Duration(seconds: 1),
      (_) => _pollDebugLogs(),
    );
  }

  void _stopDebugTimer() {
    _debugTimer?.cancel();
    _debugTimer = null;
  }

  Future<void> _pollDebugLogs({bool force = false}) async {
    final service = PaymentWatchService.instance;
    final enabled = await service.isDebugEnabled();
    final logs = await service.debugLogs();
    if (!mounted) return;
    final changed = force ||
        enabled != _debugEnabled ||
        logs.length != _debugLogs.length ||
        (logs.isNotEmpty &&
            _debugLogs.isNotEmpty &&
            logs.last != _debugLogs.last);
    if (!changed) return;
    setState(() {
      _debugEnabled = enabled;
      _debugLogs = logs;
    });
    if (!enabled) _stopDebugTimer();
    _scrollLogsToBottom();
  }

  void _scrollLogsToBottom() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!_logScroll.hasClients) return;
      _logScroll.jumpTo(_logScroll.position.maxScrollExtent);
    });
  }

  Future<void> _openSettings() async {
    await PaymentWatchService.instance.openAccessibilitySettings();
  }

  Future<void> _openNotificationAccess() async {
    await PaymentWatchService.instance.openNotificationAccessSettings();
  }

  Future<void> _requestBatteryIgnore() async {
    await PaymentWatchService.instance.requestIgnoreBatteryOptimizations();
    // 系统弹窗返回后刷新状态（部分机型需要回到页面才更新）
    await Future.delayed(const Duration(milliseconds: 600));
    await _refresh();
  }

  Future<void> _openAppDetails() async {
    await PaymentWatchService.instance.openAppDetails();
  }

  Future<void> _onKeepAliveToggle(bool value) async {
    if (_togglingKeepAlive) return;
    _togglingKeepAlive = true;
    if (value) {
      // Android 13+ 常驻通知需要通知权限，否则系统会隐藏通知（前台服务仍在跑但看不到）
      try {
        final status = await Permission.notification.status;
        if (!status.isGranted) {
          await Permission.notification.request();
        }
      } catch (_) {}
    }
    setState(() => _keepAliveNotification = value);
    await PaymentWatchService.instance.setKeepAliveNotificationEnabled(value);
    _togglingKeepAlive = false;
    await Future.delayed(const Duration(milliseconds: 300));
    await _refresh();
    if (!mounted) return;
    if (value && !_connected) {
      _showSnack('通知栏保活已开启；无障碍服务连接后常驻通知才会提示运行中');
    } else if (value && _keepAliveNotification && !_keepAliveRunning) {
      _showSnack('常驻通知未能启动：请确认已允许通知权限，或到系统设置允许后台运行');
    }
  }

  Future<void> _onDebugToggle(bool value) async {
    if (_togglingDebug) return;
    _togglingDebug = true;
    setState(() => _debugEnabled = value);
    await PaymentWatchService.instance.setDebugEnabled(value);
    _togglingDebug = false;
    if (value) {
      _startDebugTimer();
    } else {
      _stopDebugTimer();
    }
    await _pollDebugLogs(force: true);
    if (!mounted) return;
    final zh = Localizations.localeOf(context).languageCode == 'zh';
    if (value && !_enabled) {
      _showSnack(zh
          ? '调试模式已开启，但无障碍服务还没开；开启后屏幕下方才会出现日志小窗'
          : 'Debug mode is on, but the accessibility service is not enabled yet.');
    } else if (value && !_connected) {
      _showSnack(zh
          ? '调试模式已开启，但服务尚未连接（可关闭再重开无障碍授权）'
          : 'Debug mode is on, but the service is not connected yet.');
    }
  }

  Future<void> _copyReport() async {
    final zh = Localizations.localeOf(context).languageCode == 'zh';
    final report = await PaymentWatchService.instance.debugReport();
    if (!mounted) return;
    if (report.isEmpty) {
      _showSnack(zh ? '暂无可复制的日志' : 'No logs to copy');
      return;
    }
    await Clipboard.setData(ClipboardData(text: report));
    if (!mounted) return;
    _showSnack(zh ? '已复制调试日志，可粘贴发送给开发者' : 'Debug log copied');
  }

  Future<void> _shareReport() async {
    final ok = await PaymentWatchService.instance.shareDebugReport();
    if (!mounted) return;
    if (!ok) {
      // 没有可用的分享面板时退回复制
      await _copyReport();
    }
  }

  Future<void> _clearLogs() async {
    await PaymentWatchService.instance.clearDebugLogs();
    await _pollDebugLogs(force: true);
  }

  void _showSnack(String message) {
    if (!mounted) return;
    ScaffoldMessenger.maybeOf(context)?.showSnackBar(
      SnackBar(content: Text(message), duration: const Duration(seconds: 2)),
    );
  }

  Future<void> _updatePaymentRules() async {
    if (_rulesUpdating) return;
    final zh = Localizations.localeOf(context).languageCode == 'zh';
    final url = _rulesUrlController.text.trim();
    setState(() => _rulesUpdating = true);
    try {
      await PaymentWatchService.instance.setPaymentRulesUrl(url);
      final status = await PaymentWatchService.instance.refreshPaymentRules();
      if (!mounted) return;
      setState(() {
        _rulesStatus = status;
        _rulesUpdating = false;
        if ((status['url'] ?? '').toString().isNotEmpty) {
          _rulesUrlController.text = status['url'].toString();
        }
      });
      final ok = status['ok'] == true;
      final msg = (status['message'] ?? '').toString();
      _showSnack(ok
          ? (zh ? (msg.isEmpty ? '云端规则已更新' : msg) : 'Cloud rules updated')
          : (zh ? (msg.isEmpty ? '云端规则更新失败，继续使用已有规则' : msg) : 'Update failed; keeping current rules'));
    } catch (e) {
      if (!mounted) return;
      setState(() => _rulesUpdating = false);
      _showSnack(zh ? '云端规则更新失败：$e' : 'Update failed: $e');
    }
  }

  Future<void> _resetPaymentRulesUrl() async {
    if (_rulesUpdating) return;
    final zh = Localizations.localeOf(context).languageCode == 'zh';
    setState(() => _rulesUpdating = true);
    await PaymentWatchService.instance.resetPaymentRulesUrl();
    final status = await PaymentWatchService.instance.refreshPaymentRules();
    if (!mounted) return;
    setState(() {
      _rulesStatus = status;
      _rulesUpdating = false;
      final defaultUrl = (status['defaultUrl'] ?? '').toString();
      if (defaultUrl.isNotEmpty) _rulesUrlController.text = defaultUrl;
    });
    final ok = status['ok'] == true;
    final msg = (status['message'] ?? '').toString();
    _showSnack(ok
        ? (zh ? '已恢复默认地址并更新云端规则' : 'Default URL restored and rules updated')
        : (zh ? '已恢复默认地址，但云端规则更新失败' : 'Default URL restored, update failed: $msg'));
  }

  Future<void> _onToggleApp(PaymentWatchedApp app, bool enabled) async {
    if (_updatingApps.contains(app.packageName)) return;
    final zh = Localizations.localeOf(context).languageCode == 'zh';
    if (!enabled && _apps.where((a) => a.enabled).length <= 1) {
      _showSnack(zh ? '至少保留一个识别应用' : 'Keep at least one watched app');
      return;
    }
    setState(() => _updatingApps.add(app.packageName));
    final updated = await PaymentWatchService.instance
        .setWatchedApp(app.packageName, enabled);
    if (!mounted) return;
    setState(() {
      _updatingApps.remove(app.packageName);
      if (updated != null) _apps = updated;
    });
    if (updated == null) {
      _showSnack(zh ? '保存失败，请重试' : 'Failed to save, please retry');
    }
  }

  Widget _buildAppIcon(PaymentWatchedApp app, ThemeData theme) {
    final asset = app.iconAsset;
    final fallback = SizedBox(
      width: 28,
      height: 28,
      child: Icon(
        Icons.apps_outlined,
        size: 24,
        color: theme.colorScheme.onSurfaceVariant,
      ),
    );
    if (asset == null) return fallback;
    return ClipRRect(
      borderRadius: BorderRadius.circular(6),
      child: Image.asset(
        asset,
        width: 28,
        height: 28,
        fit: BoxFit.contain,
        gaplessPlayback: true,
        errorBuilder: (_, __, ___) => fallback,
      ),
    );
  }

  Widget _buildCloudRulesCard(ThemeData theme, ColorScheme scheme, bool zh) {
    String t(String cn, String en) => zh ? cn : en;
    final source = (_rulesStatus['source'] ?? 'none').toString();
    final version = (_rulesStatus['version'] as num?)?.toInt() ?? 0;
    final fetchedAt = (_rulesStatus['fetchedAt'] as num?)?.toInt() ?? 0;
    final message = (_rulesStatus['message'] ?? '').toString();
    final updatedText = fetchedAt > 0
        ? DateTime.fromMillisecondsSinceEpoch(fetchedAt).toString().substring(0, 19)
        : t('尚未从云端更新', 'Not fetched yet');
    final sourceText = source == 'cloud'
        ? t('云端缓存', 'cloud cache')
        : t('未加载', 'not loaded');
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.cloud_sync_outlined, color: scheme.primary),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    t('云端识别规则', 'Cloud recognition rules'),
                    style: theme.textTheme.titleMedium,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            Text(
              t(
                '所有识别规则（成功词、拒绝词、金额标签、组合规则、OCR 状态前缀、金额噪声词、商户标签/黑名单、交易号标签、自动分类规则）都只从云端 JSON 获取，'
                'APK 不内置任何本地规则。首次使用或更换地址后需联网更新一次；断网时继续使用上次成功获取的云端缓存。'
                '下方地址可换成你自己的固定地址（如 GitHub Raw）。',
                'All recognition rules (success/reject markers, amount labels, composite rules, OCR status prefixes, '
                'amount noise words, merchant labels/blacklist, trade-number labels and auto-category rules) are fetched only from a cloud JSON file; the APK contains no built-in rules. '
                'An initial online update is required; offline use keeps the last successfully fetched cloud cache. '
                'You can replace the URL below with your own stable URL (e.g. GitHub Raw).',
              ),
              style: theme.textTheme.bodySmall,
            ),
            const SizedBox(height: 8),
            Text(
              '${t('当前规则', 'Current rules')} ${version > 0 ? 'v$version' : t('未加载', 'not loaded')} · '
              '$sourceText · '
              '${t('成功词', 'success')} ${_rulesStatus['successMarkerCount'] ?? '-'} · '
              '${t('拒绝词', 'reject')} ${_rulesStatus['rejectMarkerCount'] ?? '-'} · '
              '${t('组合规则', 'composite')} ${_rulesStatus['compositeRuleCount'] ?? '-'} · '
              '${t('分类规则', 'category')} ${_rulesStatus['categoryRuleCount'] ?? '-'}',
              style: theme.textTheme.bodySmall?.copyWith(fontWeight: FontWeight.w500),
            ),
            Text(
              '${t('更新时间', 'Updated')}: $updatedText'
              '${message.isNotEmpty ? ' · $message' : ''}',
              style: theme.textTheme.bodySmall?.copyWith(
                color: message.startsWith('更新失败') ? scheme.error : null,
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: _rulesUrlController,
              enabled: !_rulesUpdating,
              keyboardType: TextInputType.url,
              decoration: InputDecoration(
                labelText: t('规则 JSON 地址', 'Rules JSON URL'),
                hintText: (_rulesStatus['defaultUrl'] ?? '').toString(),
                border: const OutlineInputBorder(),
                isDense: true,
              ),
            ),
            const SizedBox(height: 10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                FilledButton.tonalIcon(
                  onPressed: _rulesUpdating ? null : _updatePaymentRules,
                  icon: _rulesUpdating
                      ? const SizedBox(
                          width: 16,
                          height: 16,
                          child: CircularProgressIndicator(strokeWidth: 2),
                        )
                      : const Icon(Icons.sync, size: 18),
                  label: Text(_rulesUpdating
                      ? t('更新中…', 'Updating…')
                      : t('保存地址并更新', 'Save & update')),
                ),
                OutlinedButton.icon(
                  onPressed: _rulesUpdating ? null : _resetPaymentRulesUrl,
                  icon: const Icon(Icons.restore, size: 18),
                  label: Text(t('恢复默认地址并更新', 'Default URL & update')),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildAccessCard(ThemeData theme, ColorScheme scheme, bool zh) {
    String t(String cn, String en) => zh ? cn : en;
    final supported = PaymentWatchService.instance.supported;
    final manufacturer =
        (_batteryInfo['manufacturer']?.toString() ?? '').toLowerCase();
    final isXiaomi = manufacturer.contains('xiaomi') ||
        manufacturer.contains('redmi') ||
        manufacturer.contains('poco');

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  _enabled ? Icons.check_circle : Icons.radio_button_unchecked,
                  color: _enabled ? Colors.green : scheme.outline,
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    t('无障碍与后台保活', 'Accessibility & keep-alive'),
                    style: theme.textTheme.titleMedium,
                  ),
                ),
                if (!_loading)
                  Text(
                    _enabled ? t('已开启', 'Enabled') : t('未开启', 'Disabled'),
                    style: theme.textTheme.labelMedium?.copyWith(
                      color: _enabled ? Colors.green : scheme.outline,
                    ),
                  ),
              ],
            ),
            const SizedBox(height: 8),
            Text(
              t(
                '开启后在支持的 App 付款成功页弹出记账面板；开启后台保活可减少漏记。',
                'Shows the quick-record sheet on payment-success pages; keep-alive reduces missed records.',
              ),
              style: theme.textTheme.bodySmall,
            ),
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: FilledButton(
                onPressed: supported ? _openSettings : null,
                child: Text(
                  _enabled
                      ? t('修改无障碍授权', 'Change accessibility permission')
                      : t('开启无障碍服务', 'Enable accessibility service'),
                ),
              ),
            ),
            if (_enabled && !_connected) ...[
              const SizedBox(height: 8),
              Text(
                t(
                  '系统已授权但服务未连接，请在系统设置里关闭后重新开启。',
                  'Permission is granted but the service is not connected. Toggle it off and on in system settings.',
                ),
                style: TextStyle(color: scheme.error, fontSize: 12),
              ),
            ],
            const SizedBox(height: 12),
            Row(
              children: [
                Icon(
                  _notificationAccess
                      ? Icons.mark_email_read_outlined
                      : Icons.notifications_paused_outlined,
                  size: 20,
                  color: _notificationAccess ? Colors.green : scheme.outline,
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    t(
                      '通知读取（补充通道）：${_notificationAccess ? '已开启' : '未开启'}',
                      'Notification access (supplement): ${_notificationAccess ? 'Enabled' : 'Disabled'}',
                    ),
                    style: theme.textTheme.bodySmall?.copyWith(
                      fontWeight: FontWeight.w500,
                    ),
                  ),
                ),
                TextButton(
                  onPressed: supported ? _openNotificationAccess : null,
                  child: Text(
                    _notificationAccess
                        ? t('修改授权', 'Change')
                        : t('开启', 'Enable'),
                  ),
                ),
              ],
            ),
            Text(
              t(
                '只读取微信/支付宝等上方已勾选支付 App 的已完成消费通知，不读取短信。'
                '通知会触发一次无障碍截图确认；需要同时开启无障碍服务。',
                'Only reads completed purchase notifications from the selected payment apps above — never SMS. '
                'A notification triggers one accessibility screenshot check; accessibility service must also be enabled.',
              ),
              style: theme.textTheme.bodySmall,
            ),
            const Divider(height: 24),
            SwitchListTile.adaptive(
              contentPadding: EdgeInsets.zero,
              value: _keepAliveNotification,
              onChanged: _togglingKeepAlive ? null : _onKeepAliveToggle,
              secondary: const Icon(Icons.notifications_active_outlined),
              title: Row(
                children: [
                  Expanded(child: Text(t('后台保活', 'Background keep-alive'))),
                  if (_keepAliveNotification && _keepAliveRunning)
                    Padding(
                      padding: const EdgeInsets.only(left: 6),
                      child: Text(
                        t('运行中', 'Running'),
                        style: theme.textTheme.labelSmall
                            ?.copyWith(color: Colors.green),
                      ),
                    ),
                ],
              ),
              subtitle: Text(
                t(
                  '常驻通知保持后台运行，可在通知上停止保活；不能替代电池白名单和自启动。',
                  'Ongoing notification keeps the service alive; stop it from the notification. It does not replace battery whitelist/autostart.',
                ),
                style: theme.textTheme.bodySmall,
              ),
            ),
            if (_keepAliveNotification && !_connected)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Text(
                  t(
                    '无障碍服务连接后常驻通知才会显示运行中。',
                    'The notification starts running once the accessibility service connects.',
                  ),
                  style: theme.textTheme.bodySmall
                      ?.copyWith(color: Colors.orange.shade800),
                ),
              ),
            const SizedBox(height: 8),
            Row(
              children: [
                Icon(
                  _batteryIgnored
                      ? Icons.battery_charging_full
                      : Icons.battery_alert,
                  size: 20,
                  color: _batteryIgnored ? Colors.green : Colors.orange,
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    _batteryIgnored
                        ? t('电池优化：已忽略', 'Battery optimization: ignored')
                        : t('电池优化：未忽略', 'Battery optimization: not ignored'),
                    style: theme.textTheme.bodySmall?.copyWith(
                      color: _batteryIgnored ? null : Colors.orange.shade800,
                    ),
                  ),
                ),
                TextButton(
                  onPressed: _batteryIgnored ? null : _requestBatteryIgnore,
                  style: TextButton.styleFrom(
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                    minimumSize: const Size(0, 36),
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                  child: Text(_batteryIgnored
                      ? t('已忽略', 'Ignored')
                      : t('去忽略', 'Ignore')),
                ),
                TextButton(
                  onPressed: _openAppDetails,
                  style: TextButton.styleFrom(
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                    minimumSize: const Size(0, 36),
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                  child: Text(t('应用设置', 'Settings')),
                ),
              ],
            ),
            if (isXiaomi)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Text(
                  t(
                    '小米 / Redmi / POCO 建议在应用设置中允许自启动、后台无限制，并锁定后台。',
                    'On Xiaomi/Redmi/POCO, allow autostart and background activity, and lock the app in recents.',
                  ),
                  style: theme.textTheme.bodySmall?.copyWith(
                    color: theme.hintColor,
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final scheme = theme.colorScheme;
    final zh = Localizations.localeOf(context).languageCode == 'zh';
    String t(String cn, String en) => zh ? cn : en;
    final supported = PaymentWatchService.instance.supported;

    return Scaffold(
      appBar: AppBar(title: Text(t('付款页自动记账', 'Payment page watcher'))),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          _buildAccessCard(theme, scheme, zh),
          const SizedBox(height: 12),
          _buildCloudRulesCard(theme, scheme, zh),
          const SizedBox(height: 12),
          if (_apps.isNotEmpty)
            Card(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      t('识别的应用', 'Watched apps'),
                      style: theme.textTheme.titleSmall,
                    ),
                    const SizedBox(height: 4),
                    Text(
                      t(
                        '左侧开关控制应用识别，至少保留一个；修改后立即生效。',
                        'Use the switch on the left to toggle detection; keep at least one. Changes apply immediately.',
                      ),
                      style: theme.textTheme.bodySmall,
                    ),
                    const SizedBox(height: 6),
                    for (var i = 0; i < _apps.length; i++) ...[
                      if (i > 0) const Divider(height: 1),
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 4),
                        child: Row(
                          children: [
                            Switch.adaptive(
                              value: _apps[i].enabled,
                              onChanged: _updatingApps
                                      .contains(_apps[i].packageName)
                                  ? null
                                  : (enabled) =>
                                      _onToggleApp(_apps[i], enabled),
                            ),
                            const SizedBox(width: 12),
                            _buildAppIcon(_apps[i], theme),
                            const SizedBox(width: 10),
                            Expanded(
                              child: Text(
                                _apps[i].label,
                                style: theme.textTheme.bodyMedium,
                              ),
                            ),
                            if (_updatingApps
                                .contains(_apps[i].packageName))
                              const SizedBox(
                                width: 18,
                                height: 18,
                                child: CircularProgressIndicator(strokeWidth: 2),
                              ),
                          ],
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          const SizedBox(height: 12),
          Card(
            clipBehavior: Clip.antiAlias,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                SwitchListTile.adaptive(
                  value: _debugEnabled,
                  onChanged: supported ? _onDebugToggle : null,
                  secondary: const Icon(Icons.bug_report_outlined),
                  title: Text(t('调试模式', 'Debug mode')),
                  subtitle: Text(
                    t(
                      '开启后，屏幕下方会出现一个实时日志小窗，显示无障碍读到的页面文字（或微信/支付宝的 OCR 识别文字）和识别结果。'
                      '遇到“不弹窗 / 识别错金额或商户”时开启，复现一次付款后把日志发给开发者即可定位修复。',
                      'When on, a live log window appears at the bottom of the screen showing the page '
                      'text read by accessibility and the detection result. Turn it on when a payment '
                      'is missed or recognized wrongly, reproduce once, then send the log to the developer.',
                    ),
                    style: theme.textTheme.bodySmall,
                  ),
                ),
                if (_debugEnabled && !_connected)
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
                    child: Text(
                      t(
                        '调试模式已开启，但无障碍服务未连接：日志小窗要等服务连接后才会出现（开启无障碍授权或重启手机）。',
                        'Debug mode is on, but the accessibility service is not connected; the log '
                        'window appears once the service connects.',
                      ),
                      style: TextStyle(color: scheme.error, fontSize: 12),
                    ),
                  ),
                if (_debugEnabled || _debugLogs.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 14),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          t('识别日志（最近 ${_debugLogs.length} 条）',
                              'Detection logs (${_debugLogs.length})'),
                          style: theme.textTheme.titleSmall,
                        ),
                        const SizedBox(height: 8),
                        Container(
                          width: double.infinity,
                          height: 220,
                          padding: const EdgeInsets.all(10),
                          decoration: BoxDecoration(
                            color: const Color(0xFF16171A),
                            borderRadius: BorderRadius.circular(10),
                          ),
                          child: _debugLogs.isEmpty
                              ? Center(
                                  child: Text(
                                    t(
                                      '暂无日志：保持调试模式开启，到微信 / 支付宝等 App 走一次付款流程，再回到这里查看。',
                                      'No logs yet. Keep debug mode on, complete a payment in a supported '
                                      'app, then come back here.',
                                    ),
                                    textAlign: TextAlign.center,
                                    style: const TextStyle(
                                      color: Color(0xFFA7ACB4),
                                      fontSize: 12,
                                      height: 1.5,
                                    ),
                                  ),
                                )
                              : SingleChildScrollView(
                                  controller: _logScroll,
                                  child: Text(
                                    _debugLogs.join('\n'),
                                    style: const TextStyle(
                                      color: Color(0xFFD0D5DD),
                                      fontSize: 11,
                                      height: 1.45,
                                      fontFamily: 'monospace',
                                    ),
                                  ),
                                ),
                        ),
                        const SizedBox(height: 10),
                        Wrap(
                          spacing: 8,
                          runSpacing: 8,
                          crossAxisAlignment: WrapCrossAlignment.center,
                          children: [
                            OutlinedButton.icon(
                              onPressed: _copyReport,
                              icon: const Icon(Icons.copy, size: 16),
                              label: Text(t('复制日志', 'Copy')),
                            ),
                            FilledButton.tonalIcon(
                              onPressed: _shareReport,
                              icon: const Icon(Icons.share, size: 16),
                              label: Text(t('发送给开发者', 'Share')),
                            ),
                            TextButton(
                              onPressed: _clearLogs,
                              child: Text(t('清空', 'Clear')),
                            ),
                          ],
                        ),
                        const SizedBox(height: 8),
                        Text(
                          t(
                            '• 日志只保存在本机，点「复制」或「发送给开发者」才会带出 App。\n'
                            '• 屏幕下方的小窗可由原生无障碍服务直接显示（无需悬浮窗权限）：拖动标题栏移动，拖右下角手柄缩放，点「收起」折叠，按钮同样是复制 / 分享 / 清空。\n'
                            '• 日志内容包含读到的页面文字（不含输入框、密码框），请只发给可信的开发者。',
                            '• Logs stay on this device until you tap Copy or Share.\n'
                            '• The floating window is drawn by the accessibility service (no overlay '
                            'permission needed): drag the title to move, tap “Collapse”, and use its '
                            'Copy / Share / Clear buttons.\n'
                            '• Logs contain page text (never input or password fields); share only with '
                            'the developer you trust.',
                          ),
                          style: theme.textTheme.bodySmall?.copyWith(height: 1.5),
                        ),
                      ],
                    ),
                  ),
              ],
            ),
          ),
          const SizedBox(height: 12),
          Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(t('提示', 'Notes'), style: theme.textTheme.titleSmall),
                  const SizedBox(height: 6),
                  Text(
                    t(
                      '• 只识别“支付成功 / 付款成功 / 交易成功 / 转账成功 / 充值成功”等页面；失败、待支付、收款、退款页面不会弹窗。\n'
                      '• 历史订单详情里的“交易成功”也可能被识别，若不想被打扰可点“忽略”，或在日志中反馈给开发者收紧规则。\n'
                      '• 同一笔付款 90 秒内只弹一次；点“忽略”/关闭或 2 分钟不操作后，10 分钟内不再打扰。\n'
                      '• Android 13 及以上从 APK 安装时，若无障碍开关是灰色的，请到 应用信息 → 右上角菜单 → 允许受限设置。\n'
                      '• 只在本机读取当前页面文字；微信直接截屏一次并用本地 OCR 识别，支付宝在节点读不到或未命中时自动截屏 OCR 兜底（不保存截图），不模拟点击。仅「云端识别规则」会发起 GET 请求下载规则 JSON，页面文字和截图不会上传。',
                      '• Only payment-success pages trigger the card; failed / pending / income / refund pages are ignored.\n'
                      '• The same payment pops up once per 90 seconds; “Ignore” or no action for 20 seconds silences it for 10 minutes.\n'
                      '• On Android 13+, if the accessibility toggle is greyed out for a sideloaded APK, allow restricted settings in App info → ⋮.\n'
                      '• Page text is processed on-device only; WeChat screens are OCR-ed locally from one screenshot (never saved). Only the cloud-rules URL is fetched over HTTP GET; page text and screenshots are never uploaded. No simulated taps.',
                    ),
                    style: theme.textTheme.bodySmall?.copyWith(height: 1.5),
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }
}