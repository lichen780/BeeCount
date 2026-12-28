/// 公历转农历与常用节日标签，用于日历格子里的副标题。
///
/// 使用常见的 1900–2100 农历数据表，不依赖第三方插件。
class ChineseLunarCalendar {
  const ChineseLunarCalendar._();

  static const List<int> _lunarInfo = [
    0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2,
    0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977,
    0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970,
    0x06566, 0x0d4a0, 0x0ea50, 0x06e95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950,
    0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557,
    0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0,
    0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0,
    0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6,
    0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570,
    0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x055c0, 0x0ab60, 0x096d5, 0x092e0,
    0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5,
    0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930,
    0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530,
    0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45,
    0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0,
    0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0,
    0x0a2e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4,
    0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0,
    0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160,
    0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252,
    0x0d520,
  ];

  static const List<String> _dayNames = [
    '初一', '初二', '初三', '初四', '初五', '初六', '初七', '初八', '初九', '初十',
    '十一', '十二', '十三', '十四', '十五', '十六', '十七', '十八', '十九', '二十',
    '廿一', '廿二', '廿三', '廿四', '廿五', '廿六', '廿七', '廿八', '廿九', '三十',
  ];

  static final DateTime _baseDate = DateTime.utc(1900, 1, 31);
  static final Map<int, String> _cache = <int, String>{};

  /// 返回日期下方的农历/节日文案；不在支持范围时返回空字符串。
  static String dayLabel(DateTime date) {
    final key = date.year * 10000 + date.month * 100 + date.day;
    final cached = _cache[key];
    if (cached != null) return cached;
    final label = _computeLabel(date);
    _cache[key] = label;
    return label;
  }

  static String _computeLabel(DateTime date) {
    final day = DateTime(date.year, date.month, date.day);
    final solar = _solarFestival(day);
    if (solar != null) return solar;
    final lunar = _toLunar(day);
    if (lunar == null) return '';
    if (!lunar.isLeap) {
      final lunarFestival = _lunarFestival(lunar.month, lunar.day);
      if (lunarFestival != null) return lunarFestival;
    }
    // 除夕：明天是正月初一
    final tomorrow = _toLunar(DateTime(day.year, day.month, day.day + 1));
    if (tomorrow != null &&
        tomorrow.year == lunar.year &&
        tomorrow.month == 1 &&
        tomorrow.day == 1) {
      return '除夕';
    }
    return _dayNames[lunar.day - 1];
  }

  static String? _solarFestival(DateTime date) => switch ('${date.month}-${date.day}') {
        '1-1' => '元旦节',
        '2-14' => '情人节',
        '3-8' => '妇女节',
        '4-1' => '愚人节',
        '5-1' => '劳动节',
        '5-4' => '青年节',
        '6-1' => '儿童节',
        '9-10' => '教师节',
        '10-1' => '国庆节',
        '12-24' => '平安夜',
        '12-25' => '圣诞节',
        _ => null,
      };

  static String? _lunarFestival(int month, int day) => switch ('$month-$day') {
        '1-1' => '春节',
        '1-15' => '元宵节',
        '2-2' => '龙抬头',
        '5-5' => '端午节',
        '7-7' => '七夕节',
        '7-15' => '中元节',
        '8-15' => '中秋节',
        '9-9' => '重阳节',
        '12-8' => '腊八节',
        '12-23' => '小年',
        _ => null,
      };

  static int _leapMonth(int year) => _lunarInfo[year - 1900] & 0xf;

  static int _leapDays(int year) {
    if (_leapMonth(year) == 0) return 0;
    return (_lunarInfo[year - 1900] & 0x10000) != 0 ? 30 : 29;
  }

  static int _monthDays(int year, int month) =>
      (_lunarInfo[year - 1900] & (0x10000 >> month)) != 0 ? 30 : 29;

  static int _yearDays(int year) {
    var sum = 0;
    for (var month = 1; month <= 12; month++) {
      sum += _monthDays(year, month);
    }
    return sum + _leapDays(year);
  }

  static ({int year, int month, int day, bool isLeap})? _toLunar(
      DateTime date) {
    final target = DateTime.utc(date.year, date.month, date.day);
    var offset = target.difference(_baseDate).inDays;
    if (offset < 0) return null;

    var year = 1900;
    while (year <= 2100) {
      if (year == 2100) {
        // 2100 年数据只有 0x0d520，按该年实际天数兜底
        break;
      }
      final days = _yearDays(year);
      if (offset < days) break;
      offset -= days;
      year++;
    }
    if (year > 2100) return null;

    final leapMonth = _leapMonth(year);
    for (var month = 1; month <= 12; month++) {
      final days = _monthDays(year, month);
      if (offset < days) {
        return (year: year, month: month, day: offset + 1, isLeap: false);
      }
      offset -= days;
      if (leapMonth == month) {
        final leapDays = _leapDays(year);
        if (offset < leapDays) {
          return (year: year, month: month, day: offset + 1, isLeap: true);
        }
        offset -= leapDays;
      }
    }
    return null;
  }
}