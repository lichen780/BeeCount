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

/// 洞察页日视图日历：展示当前选中月份每天的收入/支出合计。
/// 与「日历」页共用 [CalendarMonthView] 和每日统计 Provider，样式保持一致。
class AnalyticsMonthCalendar extends ConsumerStatefulWidget {
  const AnalyticsMonthCalendar(
      {super.key,
      required this.month,
      required this.selectedDay,
      required this.onDaySelected});

  final DateTime month;
  final DateTime selectedDay;
  final ValueChanged<DateTime> onDaySelected;

  @override
  ConsumerState<AnalyticsMonthCalendar> createState() =>
      _AnalyticsMonthCalendarState();
}

class _AnalyticsMonthCalendarState
    extends ConsumerState<AnalyticsMonthCalendar> {
  static final DateTime _firstDay = DateTime(2000, 1, 1);

  final GlobalKey _transactionsKey = GlobalKey();

  DateTime get _lastDay {
    final now = DateTime.now();
    return DateTime(now.year, now.month, now.day)
        .add(const Duration(days: 365));
  }

  DateTime get _monthStart => DateTime(widget.month.year, widget.month.month);

  DateTime _defaultDayFor(DateTime target) {
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    if (target.year == today.year && target.month == today.month) {
      return today;
    }
    return DateTime(target.year, target.month, 1);
  }

  void _setMonth(DateTime target, {DateTime? selectDay}) {
    final month = DateTime(target.year, target.month);
    if (month.year == _monthStart.year && month.month == _monthStart.month) {
      return;
    }
    final day = selectDay ?? _defaultDayFor(month);
    widget.onDaySelected(DateUtils.dateOnly(day));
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
    final base = widget.selectedDay;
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
    final selectedDay = DateUtils.dateOnly(widget.selectedDay);

    final calendar = totals.when(
      skipLoadingOnReload: true,
      loading: () => const BeeSurface(
        child: SizedBox(
          height: 410,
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
        onSelect: (day, focusedDay) {
          widget.onDaySelected(DateUtils.dateOnly(day));
          if (focusedDay.year != month.year ||
              focusedDay.month != month.month) {
            _setMonth(focusedDay, selectDay: day);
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
        if (DateUtils.isSameMonth(selectedDay, month)) ...[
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