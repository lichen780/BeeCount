import 'package:beecount_business_ui/beecount_business_ui.dart';
import 'package:beecount_ui/beecount_ui.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import '../../../../l10n/app_localizations.dart';
import '../../../../providers.dart';
import '../../../../providers/calendar_providers.dart';
import '../../../calendar/bindings/calendar_transactions.dart';
import '../../../calendar/widgets/calendar_month_view.dart';
import '../../../shared/pickers/wheel_date_picker.dart';
import '../../../transaction/transaction_editor_page.dart';

/// 洞察页月度日历：展示当前选中月份每天的收入/支出合计。
/// 与「日历」页共用 [CalendarMonthView] 和每日统计 Provider，样式保持一致。
class AnalyticsMonthCalendar extends ConsumerStatefulWidget {
  const AnalyticsMonthCalendar({super.key, required this.month});

  final DateTime month;

  @override
  ConsumerState<AnalyticsMonthCalendar> createState() =>
      _AnalyticsMonthCalendarState();
}

class _AnalyticsMonthCalendarState
    extends ConsumerState<AnalyticsMonthCalendar> {
  static final DateTime _firstDay = DateTime(2000, 1, 1);

  DateTime? _selectedDay;
  final GlobalKey _transactionsKey = GlobalKey();

  DateTime get _lastDay {
    final now = DateTime.now();
    return DateTime(now.year, now.month, now.day)
        .add(const Duration(days: 365));
  }

  DateTime get _monthStart => DateTime(widget.month.year, widget.month.month);

  @override
  void initState() {
    super.initState();
    final now = DateTime.now();
    if (now.year == widget.month.year && now.month == widget.month.month) {
      _selectedDay = now;
    }
  }

  @override
  void didUpdateWidget(covariant AnalyticsMonthCalendar oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.month.year != widget.month.year ||
        oldWidget.month.month != widget.month.month) {
      final selected = _selectedDay;
      if (selected != null &&
          (selected.year != widget.month.year ||
              selected.month != widget.month.month)) {
        _selectedDay = null;
      }
    }
  }

  void _setMonth(DateTime target) {
    final month = DateTime(target.year, target.month);
    if (month.year == _monthStart.year && month.month == _monthStart.month) {
      return;
    }
    setState(() => _selectedDay = null);
    ref.read(selectedMonthProvider.notifier).state = month;
  }

  Future<void> _showMonthPicker() async {
    final picked = await showWheelDatePicker(
      context,
      initial: _monthStart,
      mode: WheelDatePickerMode.ym,
      minDate: _firstDay,
      maxDate: _lastDay,
    );
    if (picked == null || !mounted) return;
    _setMonth(picked);
  }

  Future<void> _addTransactionForSelectedDate() async {
    final base = _selectedDay ?? DateTime.now();
    final initialDate = DateTime(base.year, base.month, base.day, 12);
    await Navigator.push(
      context,
      MaterialPageRoute(
        builder: (_) => TransactionEditorPage(
          initialKind: 'expense',
          quickAdd: true,
          initialDate: initialDate,
        ),
      ),
    );
    if (mounted) {
      ref.read(calendarRefreshProvider.notifier).state++;
      ref.read(statsRefreshProvider.notifier).state++;
    }
  }

  void _revealTransactions() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final target = _transactionsKey.currentContext;
      if (target == null || !mounted) return;
      Scrollable.ensureVisible(
        target,
        duration: const Duration(milliseconds: 220),
        curve: Curves.easeOut,
        alignmentPolicy: ScrollPositionAlignmentPolicy.keepVisibleAtEnd,
      );
    });
  }

  @override
  Widget build(BuildContext context) {
    final l = AppLocalizations.of(context);
    final ledgerId = ref.watch(currentLedgerIdProvider);
    final month = _monthStart;
    final params = (ledgerId: ledgerId, month: month);
    final totals = ref.watch(dailyTotalsByMonthProvider(params));
    final incomeIsRed = ref.watch(incomeExpenseColorSchemeProvider);
    final selectedDay = _selectedDay;

    final calendar = totals.when(
      skipLoadingOnReload: true,
      loading: () => const BeeSurface(
        child: SizedBox(
          height: 360,
          child: Center(child: CircularProgressIndicator()),
        ),
      ),
      error: (error, _) => BeeSurface(
        child: BeeEmptyState(
          title: '${l.commonError}: $error',
          action: BeeButton(
            label: l.v4RecordingRetry,
            onPressed: () =>
                ref.invalidate(dailyTotalsByMonthProvider(params)),
          ),
        ),
      ),
      data: (values) => CalendarMonthView(
        incomeLabel: l.homeIncome,
        expenseLabel: l.homeExpense,
        incomeColor: beeTransactionColor(
          context,
          BeeTransactionKind.income,
          incomeIsRed: incomeIsRed,
        ),
        expenseColor: beeTransactionColor(
          context,
          BeeTransactionKind.expense,
          incomeIsRed: incomeIsRed,
        ),
        focusedMonth: month,
        firstDay: _firstDay,
        lastDay: _lastDay,
        selectedDay: selectedDay,
        totals: values,
        onSelect: (selectedDay, focusedDay) {
          setState(() => _selectedDay = selectedDay);
          if (focusedDay.year != month.year ||
              focusedDay.month != month.month) {
            _setMonth(focusedDay);
          }
          _revealTransactions();
        },
        onPage: _setMonth,
        onMonth: _showMonthPicker,
        onJump: _setMonth,
      ),
    );

    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        calendar,
        if (selectedDay != null) ...[
          const SizedBox(height: 16),
          KeyedSubtree(
            key: _transactionsKey,
            child: CalendarTransactions(
              ledgerId: ledgerId,
              date: selectedDay,
              onAdd: _addTransactionForSelectedDate,
              onTransactionChanged: () =>
                  ref.read(statsRefreshProvider.notifier).state++,
            ),
          ),
        ],
      ],
    );
  }
}