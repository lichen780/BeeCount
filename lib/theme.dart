import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart';
import 'styles/tokens.dart';

/// BeeCount 全局主题。
///
/// 视觉语言借鉴 compose-miuix-ui (Miuix / HyperOS)：浅灰画布、纯白大圆角卡片、
/// 胶囊按钮/输入框、克制的分割线与大号左对齐标题。BeeCount 是 Flutter 项目，
/// 无法直接引入 Compose 的 Miuix 库，因此在 Flutter ThemeData 与 beecount_ui
/// 公共组件层做全局仿制；用户的主题色、付费皮肤与云端同步机制保持不变。
class BeeTheme {
  // Brand colors - Light Mode
  static const Color honeyGold = Color(0xFFF8C91C); // 品牌主色（皮肤绑定色）
  static const Color hiveBrown = Color(0xFF8D6E63); // 辅助色
  static const Color energyOrange = Color(0xFFEF6C00); // 点缀色
  static const Color paperIvory = Color(0xFFFFF8E1); // 旧版背景（保留兼容）
  static const Color textDark = Color(0xFF1C1C1E); // 文字

  // Miuix-inspired neutral palette
  static const Color miuixBlue = Color(0xFF3482FF); // 默认强调色
  static const Color miuixCanvas = Color(0xFFF5F5F5); // 亮色画布
  static const Color miuixSoft = Color(0xFFEFEFEF); // 亮色次级面/输入框
  static const Color miuixDivider = Color(0xFFE8E8E8);
  static const Color miuixMuted = Color(0xFF85868C);
  static const Color miuixSurfaceDark = Color(0xFF1C1C1E);
  static const Color miuixSoftDark = Color(0xFF2C2C2E);
  static const Color miuixDividerDark = Color(0xFF38383A);
  static const Color miuixMutedDark = Color(0xFF9A9AA1);
  static const Color miuixTextDark = Color(0xFFF5F5F7);

  // Brand colors - Dark Mode ⭐ 改为与亮色模式相同（不减弱）
  static const Color honeyGoldDark = honeyGold; // 主色（暗黑模式 - 使用亮色）
  static const Color hiveBrownDark = hiveBrown; // 辅助色（暗黑模式 - 使用亮色）
  static const Color energyOrangeDark = energyOrange; // 点缀色（暗黑模式 - 使用亮色）

  static ThemeData lightTheme({TargetPlatform? platform, Color? primary}) {
    final base = ThemeData.light();
    final pf = platform ?? defaultTargetPlatform;
    final isIOS = pf == TargetPlatform.iOS || pf == TargetPlatform.macOS;
    final accent = primary ?? miuixBlue;
    final onAccent =
        ThemeData.estimateBrightnessForColor(accent) == Brightness.light
            ? const Color(0xFF15171A)
            : Colors.white;
    final scheme = ColorScheme.fromSeed(
      seedColor: accent,
      brightness: Brightness.light,
    ).copyWith(
      primary: accent,
      onPrimary: onAccent,
      secondary: accent,
      surface: Colors.white,
      onSurface: textDark,
      onSurfaceVariant: miuixMuted,
      surfaceTint: Colors.transparent,
      outlineVariant: miuixDivider,
      outline: miuixDivider,
      secondaryContainer: miuixSoft,
      onSecondaryContainer: textDark,
    );
    final adjustedTextTheme =
        BeeTypography.buildBase(base.textTheme, isIOS: isIOS)
            .apply(bodyColor: textDark, displayColor: textDark)
            .copyWith(
              titleLarge: TextStyle(
                  fontSize: 22,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -.3,
                  height: 1.25,
                  color: textDark),
              bodyMedium: TextStyle(
                  fontSize: 14.5, height: 1.45, color: textDark),
              bodyLarge: TextStyle(
                  fontSize: 15.5, height: 1.4, color: textDark),
            );
    const radiusCard = BorderRadius.all(Radius.circular(24));
    final inputBorder = OutlineInputBorder(
      borderRadius: BorderRadius.circular(18),
      borderSide: BorderSide.none,
    );

    return base.copyWith(
      colorScheme: scheme,
      primaryColor: accent,
      scaffoldBackgroundColor: miuixCanvas,
      canvasColor: miuixCanvas,
      cardColor: Colors.white,
      dividerColor: miuixDivider,
      hintColor: miuixMuted,
      iconTheme: const IconThemeData(color: textDark, size: 24),
      appBarTheme: const AppBarTheme(
        backgroundColor: miuixCanvas,
        foregroundColor: textDark,
        surfaceTintColor: Colors.transparent,
        elevation: 0.0,
        scrolledUnderElevation: 0.0,
        centerTitle: false,
        iconTheme: IconThemeData(color: textDark, size: 24),
        titleTextStyle: TextStyle(
            fontSize: 22,
            fontWeight: FontWeight.w700,
            letterSpacing: -.3,
            color: textDark),
      ),
      floatingActionButtonTheme: FloatingActionButtonThemeData(
        backgroundColor: accent,
        foregroundColor: onAccent,
        elevation: 0,
        focusElevation: 0,
        hoverElevation: 0,
        highlightElevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
      ),
      bottomNavigationBarTheme: BottomNavigationBarThemeData(
        selectedItemColor: accent,
        unselectedItemColor: miuixMuted,
        showUnselectedLabels: true,
        backgroundColor: Colors.transparent, // 悬浮胶囊样式，外层透明
        elevation: 0,
      ),
      cardTheme: const CardTheme(
        color: Colors.white,
        elevation: 0,
        margin: EdgeInsets.zero,
        surfaceTintColor: Colors.transparent,
        shape: RoundedRectangleBorder(borderRadius: radiusCard),
      ),
      dialogTheme: DialogTheme(
        backgroundColor: Colors.white,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(28)),
        titleTextStyle: const TextStyle(
            fontSize: 19,
            fontWeight: FontWeight.w700,
            letterSpacing: -.2,
            color: textDark),
        contentTextStyle: const TextStyle(
            fontSize: 14.5, height: 1.55, color: miuixMuted),
      ),
      dividerTheme: const DividerThemeData(
          color: miuixDivider, thickness: 0.8, space: 0.8),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: miuixSoft,
        contentPadding:
            const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
        hintStyle: const TextStyle(fontSize: 15, color: miuixMuted),
        labelStyle: const TextStyle(fontSize: 13, color: miuixMuted),
        floatingLabelStyle: const TextStyle(
            fontSize: 12, fontWeight: FontWeight.w500, color: miuixMuted),
        prefixIconColor: miuixMuted,
        suffixIconColor: miuixMuted,
        border: inputBorder,
        enabledBorder: inputBorder,
        disabledBorder: inputBorder,
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(18),
          borderSide: BorderSide(color: accent, width: 1.5),
        ),
      ),
      listTileTheme: ListTileThemeData(
        contentPadding: const EdgeInsets.symmetric(horizontal: 16),
        minVerticalPadding: 10,
        horizontalTitleGap: 12,
        minLeadingWidth: 24,
        iconColor: textDark,
        textColor: textDark,
        titleTextStyle: const TextStyle(
            fontSize: 15.5,
            fontWeight: FontWeight.w500,
            height: 1.3,
            color: textDark),
        subtitleTextStyle: const TextStyle(
            fontSize: 12.5, height: 1.4, color: miuixMuted),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18)),
      ),
      textTheme: adjustedTextTheme,
    );
  }

  static ThemeData darkTheme({TargetPlatform? platform, Color? primary}) {
    final base = ThemeData.dark();
    final pf = platform ?? defaultTargetPlatform;
    final isIOS = pf == TargetPlatform.iOS || pf == TargetPlatform.macOS;
    final accent = primary ?? miuixBlue;
    final onAccent =
        ThemeData.estimateBrightnessForColor(accent) == Brightness.light
            ? const Color(0xFF15171A)
            : Colors.white;
    final scheme = ColorScheme.fromSeed(
      seedColor: accent,
      brightness: Brightness.dark,
    ).copyWith(
      primary: accent,
      onPrimary: onAccent,
      secondary: accent,
      surface: miuixSurfaceDark,
      onSurface: miuixTextDark,
      onSurfaceVariant: miuixMutedDark,
      surfaceTint: Colors.transparent,
      outlineVariant: miuixDividerDark,
      outline: miuixDividerDark,
      secondaryContainer: miuixSoftDark,
      onSecondaryContainer: miuixTextDark,
    );
    final adjusted = BeeTypography.buildBase(base.textTheme, isIOS: isIOS)
        .apply(bodyColor: miuixTextDark, displayColor: miuixTextDark)
        .copyWith(
          titleLarge: const TextStyle(
              fontSize: 22,
              fontWeight: FontWeight.w700,
              letterSpacing: -.3,
              height: 1.25,
              color: miuixTextDark),
          bodyMedium: const TextStyle(
              fontSize: 14.5, height: 1.45, color: miuixTextDark),
          bodyLarge: const TextStyle(
              fontSize: 15.5, height: 1.4, color: miuixTextDark),
        );
    final inputBorder = OutlineInputBorder(
      borderRadius: BorderRadius.circular(18),
      borderSide: BorderSide.none,
    );

    return base.copyWith(
      brightness: Brightness.dark,
      colorScheme: scheme,
      primaryColor: accent,
      scaffoldBackgroundColor: Colors.black, // ⭐ 纯黑背景（OLED 友好）
      canvasColor: Colors.black,
      cardColor: miuixSurfaceDark,
      dividerColor: miuixDividerDark,
      hintColor: miuixMutedDark,
      appBarTheme: const AppBarTheme(
        backgroundColor: Colors.black,
        foregroundColor: miuixTextDark,
        surfaceTintColor: Colors.transparent,
        elevation: 0.0,
        scrolledUnderElevation: 0.0,
        centerTitle: false,
        iconTheme: IconThemeData(color: miuixTextDark, size: 24),
        titleTextStyle: TextStyle(
            fontSize: 22,
            fontWeight: FontWeight.w700,
            letterSpacing: -.3,
            color: miuixTextDark),
      ),
      floatingActionButtonTheme: FloatingActionButtonThemeData(
        backgroundColor: accent,
        foregroundColor: onAccent,
        elevation: 0,
        focusElevation: 0,
        hoverElevation: 0,
        highlightElevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
      ),
      bottomNavigationBarTheme: BottomNavigationBarThemeData(
        selectedItemColor: accent,
        unselectedItemColor: miuixMutedDark,
        showUnselectedLabels: true,
        backgroundColor: Colors.transparent, // 悬浮胶囊样式，外层透明
        elevation: 0,
      ),
      cardTheme: CardTheme(
        color: miuixSurfaceDark,
        elevation: 0,
        margin: EdgeInsets.zero,
        surfaceTintColor: Colors.transparent,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
      ),
      dialogTheme: DialogTheme(
        backgroundColor: miuixSurfaceDark,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(28)),
        titleTextStyle: const TextStyle(
            fontSize: 19,
            fontWeight: FontWeight.w700,
            letterSpacing: -.2,
            color: miuixTextDark),
        contentTextStyle: const TextStyle(
            fontSize: 14.5, height: 1.55, color: miuixMutedDark),
      ),
      dividerTheme: const DividerThemeData(
          color: miuixDividerDark, thickness: 0.8, space: 0.8),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: miuixSoftDark,
        contentPadding:
            const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
        hintStyle: const TextStyle(fontSize: 15, color: miuixMutedDark),
        labelStyle: const TextStyle(fontSize: 13, color: miuixMutedDark),
        floatingLabelStyle: const TextStyle(
            fontSize: 12, fontWeight: FontWeight.w500, color: miuixMutedDark),
        prefixIconColor: miuixMutedDark,
        suffixIconColor: miuixMutedDark,
        border: inputBorder,
        enabledBorder: inputBorder,
        disabledBorder: inputBorder,
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(18),
          borderSide: BorderSide(color: accent, width: 1.5),
        ),
      ),
      listTileTheme: ListTileThemeData(
        contentPadding: const EdgeInsets.symmetric(horizontal: 16),
        minVerticalPadding: 10,
        horizontalTitleGap: 12,
        minLeadingWidth: 24,
        iconColor: miuixTextDark,
        textColor: miuixTextDark,
        titleTextStyle: const TextStyle(
            fontSize: 15.5,
            fontWeight: FontWeight.w500,
            height: 1.3,
            color: miuixTextDark),
        subtitleTextStyle: const TextStyle(
            fontSize: 12.5, height: 1.4, color: miuixMutedDark),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18)),
      ),
      iconTheme: const IconThemeData(color: miuixTextDark, size: 24),
      textTheme: adjusted,
    );
  }
}