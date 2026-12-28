import 'package:beecount_business_ui/beecount_business_ui.dart';
import 'package:beecount_ui/beecount_ui.dart';
import 'package:flutter/material.dart';
import 'package:intl/intl.dart';
import 'package:table_calendar/table_calendar.dart';
import '../../../utils/chinese_lunar_calendar.dart';

String calendarDateKey(DateTime d) =>
    '${d.year}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';

// Preserve the original integer/k/w labels; raw totals remain in semantics.
String calendarCompactAmount(double amount, String sign) => amount >= 10000
    ? '$sign${(amount / 10000).toStringAsFixed(1)}w'
    : amount >= 1000
        ? '$sign${(amount / 1000).toStringAsFixed(1)}k'
        : '$sign${amount.toStringAsFixed(2)}';

class CalendarMonthView extends StatelessWidget {
  const CalendarMonthView(
      {super.key,
      required this.focusedMonth,
      required this.firstDay,
      required this.lastDay,
      required this.selectedDay,
      required this.totals,
      required this.onSelect,
      required this.onPage,
      required this.onMonth,
      required this.onJump,
      this.incomeColor,
      this.expenseColor,
      this.incomeLabel = '+',
      this.expenseLabel = '-'});
  final DateTime focusedMonth, firstDay, lastDay;
  final DateTime? selectedDay;
  final Map<String, (double, double)> totals;
  final void Function(DateTime, DateTime) onSelect;
  final ValueChanged<DateTime> onPage, onJump;
  final VoidCallback onMonth;
  final Color? incomeColor, expenseColor;
  final String incomeLabel, expenseLabel;
  @override
  Widget build(BuildContext context) {
    final locale = Localizations.localeOf(context).toString();
    final previous = DateTime(focusedMonth.year, focusedMonth.month - 1);
    final next = DateTime(focusedMonth.year, focusedMonth.month + 1);
    Widget cell(BuildContext context, DateTime day, DateTime month,
        {bool outside = false}) {
      final (income, expense) = totals[calendarDateKey(day)] ?? (0.0, 0.0);
      final hasAmount = income > 0 || expense > 0;
      final lunarLabel = ChineseLunarCalendar.dayLabel(day);
      final semanticLabel = hasAmount
          ? '${DateFormat.yMd(locale).format(day)} +${income.toStringAsFixed(2)} -${expense.toStringAsFixed(2)}'
          : '${DateFormat.yMd(locale).format(day)}${lunarLabel.isEmpty ? '' : ' $lunarLabel'}';
      return BeeCalendarDayCell(
          day: '${day.day}',
          semanticLabel: semanticLabel,
          expenseColor: expenseColor ??
              beeTransactionColor(context, BeeTransactionKind.expense),
          incomeColor: incomeColor ??
              beeTransactionColor(context, BeeTransactionKind.income),
          expense: expense > 0 ? calendarCompactAmount(expense, '-') : null,
          income: income > 0 ? calendarCompactAmount(income, '+') : null,
          subLabel: !hasAmount && lunarLabel.isNotEmpty ? lunarLabel : null,
          selected: isSameDay(day, selectedDay),
          today: isSameDay(day, DateTime.now()),
          outside: outside);
    }

    final scaler = MediaQuery.textScalerOf(context);
    final theme = Theme.of(context);
    final isZh = Localizations.localeOf(context).languageCode == 'zh';
    const zhWeekdays = ['一', '二', '三', '四', '五', '六', '日'];
    final weekdayStyle = TextStyle(
        fontSize: 12, fontWeight: FontWeight.w600, color: theme.hintColor);
    return BeeSurface(
        padding: const EdgeInsets.fromLTRB(10, 10, 10, 14),
        child: Column(children: [
          BeeCalendarMonthHeading(
              title: DateFormat.yMMMM(locale).format(focusedMonth),
              previousLabel: DateFormat.yMMMM(locale).format(previous),
              nextLabel: DateFormat.yMMMM(locale).format(next),
              onMonth: onMonth,
              onPrevious:
                  previous.isBefore(DateTime(firstDay.year, firstDay.month))
                      ? null
                      : () => onJump(previous),
              onNext: next.isAfter(lastDay) ? null : () => onJump(next)),
          TableCalendar<void>(
              locale: locale,
              firstDay: firstDay,
              lastDay: lastDay,
              focusedDay: focusedMonth,
              headerVisible: false,
              pageAnimationEnabled: TickerMode.of(context) &&
                  !MediaQuery.disableAnimationsOf(context),
              startingDayOfWeek: StartingDayOfWeek.monday,
              calendarFormat: CalendarFormat.month,
              availableGestures: AvailableGestures.horizontalSwipe,
              selectedDayPredicate: (day) => isSameDay(day, selectedDay),
              onDaySelected: onSelect,
              onPageChanged: onPage,
              rowHeight: 72 * scaler.scale(1).clamp(1, 2),
              daysOfWeekHeight: 32 + (scaler.scale(12) - 12).clamp(0, 12),
              daysOfWeekStyle: DaysOfWeekStyle(
                  weekdayStyle: weekdayStyle, weekendStyle: weekdayStyle),
              calendarBuilders: CalendarBuilders<void>(
                  dowBuilder: (context, day) => Center(
                      child: Text(
                          isZh
                              ? zhWeekdays[day.weekday - 1]
                              : DateFormat.E(locale).format(day),
                          style: weekdayStyle)),
                  markerBuilder: (context, day, events) {
                    final value = totals[calendarDateKey(day)];
                    if (value == null ||
                        day.month != focusedMonth.month ||
                        day.year != focusedMonth.year) {
                      return null;
                    }
                    return IgnorePointer(
                        child: Semantics(
                            label:
                                '${DateFormat.yMd(locale).format(day)} $incomeLabel ${value.$1.toStringAsFixed(2)} $expenseLabel ${value.$2.toStringAsFixed(2)}',
                            child: const SizedBox.expand()));
                  },
                  defaultBuilder: cell,
                  todayBuilder: cell,
                  selectedBuilder: cell,
                  outsideBuilder: (c, d, m) => cell(c, d, m, outside: true),
                  disabledBuilder: (c, d, m) => cell(c, d, m, outside: true)))
        ]));
  }
}
