import 'package:flutter/cupertino.dart';
import 'package:flutter/services.dart';
import 'package:flutter/material.dart';
import '../beecount_ui.dart';

/// Miuix-inspired geometry: soft large-radius cards, pill controls and flat surfaces.
abstract final class BeeUiTokens {
  static const pageInset = 16.0;
  static const cardRadius = 24.0;
  static const controlRadius = 18.0;
  static const buttonRadius = 22.0;
  static const sheetRadius = 30.0;
  static const touchTarget = 46.0;
  static const spaces = [4.0, 6.0, 8.0, 12.0, 16.0, 20.0, 24.0, 32.0];
}

/// Theme is assembled by the host; semantic tag/finance colors stay independent.
ThemeData beeTheme(
    {Brightness brightness = Brightness.light,
    Color accent = const Color(0xff3482ff)}) {
  final scheme = ColorScheme.fromSeed(seedColor: accent, brightness: brightness)
      .copyWith(
          primary: accent,
          onPrimary:
              ThemeData.estimateBrightnessForColor(accent) == Brightness.light
                  ? const Color(0xff15171a)
                  : Colors.white);
  final base = ThemeData(useMaterial3: true, brightness: brightness);
  final text = base.textTheme.apply(
      bodyColor: scheme.onSurface, displayColor: scheme.onSurface);
  return applyBeeCardTheme(base.copyWith(colorScheme: scheme, textTheme: text));
}

enum BeeButtonKind { primary, secondary, quiet, danger }

class BeeButton extends StatelessWidget {
  const BeeButton(
      {super.key,
      required this.label,
      required this.onPressed,
      this.icon,
      this.kind = BeeButtonKind.primary,
      this.loading = false,
      this.compact = false});
  final String label;
  final VoidCallback? onPressed;
  final Widget? icon;
  final BeeButtonKind kind;
  final bool loading, compact;
  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final bg = switch (kind) {
      BeeButtonKind.primary => scheme.primary,
      BeeButtonKind.secondary => BeeCardTheme.of(context).soft,
      BeeButtonKind.quiet => Colors.transparent,
      BeeButtonKind.danger => scheme.errorContainer
    };
    final fg = switch (kind) {
      BeeButtonKind.primary => scheme.onPrimary,
      BeeButtonKind.danger => scheme.onErrorContainer,
      _ => scheme.onSurface
    };
    return Semantics(
        liveRegion: loading,
        child: FilledButton(
            onPressed: loading ? null : onPressed,
            style: FilledButton.styleFrom(
                backgroundColor: bg,
                foregroundColor: fg,
                iconColor: fg,
                disabledIconColor:
                    loading ? fg : scheme.onSurface.withValues(alpha: .35),
                minimumSize: const Size(46, 46),
                disabledBackgroundColor:
                    loading ? bg : BeeCardTheme.of(context).soft,
                disabledForegroundColor:
                    loading ? fg : scheme.onSurface.withValues(alpha: .35),
                textStyle: Theme.of(context).textTheme.labelLarge?.copyWith(
                    fontSize: compact ? 12 : 14, fontWeight: FontWeight.w600),
                padding:
                    const EdgeInsets.symmetric(horizontal: 18, vertical: 12),
                shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(BeeUiTokens.buttonRadius))),
            child: Row(mainAxisSize: MainAxisSize.min, children: [
              if (loading)
                SizedBox(
                    width: 16,
                    height: 16,
                    child: CircularProgressIndicator(strokeWidth: 2, color: fg))
              else if (icon != null)
                icon!,
              if (loading || icon != null) const SizedBox(width: 7),
              Flexible(child: Text(label, textAlign: TextAlign.center)),
            ])));
  }
}

class BeeField extends StatelessWidget {
  const BeeField(
      {super.key,
      required this.label,
      this.showLabel = true,
      this.controller,
      this.hint,
      this.helper,
      this.error,
      this.enabled = true,
      this.obscure = false,
      this.onChanged,
      this.keyboardType,
      this.maxLength,
      this.maxLines = 1,
      this.minLines,
      this.textStyle,
      this.readOnly = false,
      this.focusNode,
      this.prefixIcon,
      this.suffixIcon,
      this.validator,
      this.onSaved,
      this.onSubmitted,
      this.textInputAction,
      this.inputFormatters,
      this.autovalidateMode = AutovalidateMode.disabled});
  final String label;
  final TextEditingController? controller;
  final String? hint, helper, error;
  final bool enabled, obscure, showLabel;
  final ValueChanged<String>? onChanged;
  final TextInputType? keyboardType;
  final int? maxLength;
  final int maxLines;
  final int? minLines;
  final TextStyle? textStyle;
  final bool readOnly;
  final FocusNode? focusNode;
  final Widget? prefixIcon, suffixIcon;
  final FormFieldValidator<String>? validator;
  final FormFieldSetter<String>? onSaved;
  final ValueChanged<String>? onSubmitted;
  final TextInputAction? textInputAction;
  final List<TextInputFormatter>? inputFormatters;
  final AutovalidateMode autovalidateMode;
  @override
  Widget build(BuildContext context) => Semantics(
      container: true,
      label: showLabel ? null : label,
      child: TextFormField(
          controller: controller,
          readOnly: readOnly,
          focusNode: focusNode,
          validator: validator,
          onSaved: onSaved,
          onFieldSubmitted: onSubmitted,
          textInputAction: textInputAction,
          inputFormatters: inputFormatters,
          autovalidateMode: autovalidateMode,
          enabled: enabled,
          obscureText: obscure,
          onChanged: onChanged,
          keyboardType: keyboardType,
          maxLength: maxLength,
          maxLines: maxLines,
          minLines: minLines,
          style: textStyle ?? const TextStyle(fontSize: 15),
          decoration: InputDecoration(
              prefixIcon: prefixIcon,
              suffixIcon: suffixIcon,
              labelText: showLabel ? label : null,
              floatingLabelBehavior: FloatingLabelBehavior.always,
              labelStyle: TextStyle(
                  fontSize: 13,
                  color: Theme.of(context).colorScheme.onSurfaceVariant),
              floatingLabelStyle: TextStyle(
                  fontSize: 12,
                  fontWeight: FontWeight.w500,
                  color: Theme.of(context).colorScheme.onSurfaceVariant),
              contentPadding:
                  const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
              hintText: hint,
              helperText: helper,
              errorText: error,
              filled: true,
              fillColor: BeeCardTheme.of(context).soft,
              enabledBorder: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(BeeUiTokens.controlRadius),
                  borderSide: BorderSide.none),
              disabledBorder: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(BeeUiTokens.controlRadius),
                  borderSide: BorderSide.none),
              focusedBorder: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(BeeUiTokens.controlRadius),
                  borderSide: BorderSide(
                      color: Theme.of(context).colorScheme.primary,
                      width: 1.5)))));
}

class BeeSegment<T> {
  const BeeSegment(this.value, this.label, {this.enabled = true});
  final bool enabled;
  final T value;
  final String label;
}

class BeeSegmented<T> extends StatelessWidget {
  const BeeSegmented(
      {super.key,
      required this.items,
      required this.value,
      required this.onChanged,
      this.dense = false,
      this.scrollController});
  final List<BeeSegment<T>> items;
  final T value;
  final ValueChanged<T>? onChanged;

  /// Compact editor toolbars keep the same selection style in a 42px track.
  final bool dense;
  final ScrollController? scrollController;
  @override
  Widget build(BuildContext context) =>
      LayoutBuilder(builder: (context, bounds) {
        final style =
            Theme.of(context).textTheme.bodyMedium!.copyWith(fontSize: 13);
        double widest = 0;
        for (final item in items) {
          final painter = TextPainter(
              text: TextSpan(text: item.label, style: style),
              textDirection: Directionality.of(context),
              textScaler: MediaQuery.textScalerOf(context))
            ..layout();
          if (painter.width > widest) widest = painter.width;
          painter.dispose();
        }
        final compactEqual = items.length >= 4 &&
            bounds.hasBoundedWidth &&
            (widest + 24) * items.length + 8 > bounds.maxWidth &&
            (widest + 12) * items.length + 8 <= bounds.maxWidth;
        final horizontalPad = compactEqual ? 6.0 : 12.0;
        final equal = bounds.hasBoundedWidth &&
            (widest + horizontalPad * 2) * items.length + 8 <= bounds.maxWidth;
        Widget segment(BeeSegment<T> item) {
          final enabled = onChanged != null && item.enabled;
          return Semantics(
              selected: item.value == value,
              enabled: enabled,
              inMutuallyExclusiveGroup: true,
              child: Opacity(
                  opacity: enabled ? 1 : .45,
                  child: Material(
                      color: item.value == value
                          ? BeeCardTheme.of(context).surface
                          : Colors.transparent,
                      elevation: dense && item.value == value ? 1 : 0,
                      shadowColor: Colors.black12,
                      borderRadius: BorderRadius.circular(15),
                      child: InkWell(
                          splashFactory: NoSplash.splashFactory,
                          highlightColor: Colors.transparent,
                          onTap: enabled ? () => onChanged!(item.value) : null,
                          borderRadius: BorderRadius.circular(15),
                          child: ConstrainedBox(
                              constraints:
                                  BoxConstraints(minHeight: dense ? 34 : 44),
                              child: Center(
                                  child: Padding(
                                      padding: EdgeInsets.symmetric(
                                          horizontal: horizontalPad,
                                          vertical: dense ? 0 : 8),
                                      child: Text(item.label,
                                          style: dense
                                              ? style.copyWith(
                                                  fontWeight:
                                                      item.value == value
                                                          ? FontWeight.w500
                                                          : FontWeight.w400,
                                                  color: item.value == value
                                                      ? Theme.of(context)
                                                          .colorScheme
                                                          .onSurface
                                                      : Theme.of(context)
                                                          .hintColor)
                                              : style,
                                          maxLines: 1,
                                          overflow:
                                              TextOverflow.ellipsis))))))));
        }

        final row = Row(
            mainAxisSize: equal ? MainAxisSize.max : MainAxisSize.min,
            children: items
                .map((item) => equal
                    ? Expanded(child: segment(item))
                    : ConstrainedBox(
                        constraints: BoxConstraints(
                            maxWidth: bounds.hasBoundedWidth
                                ? bounds.maxWidth - 8
                                : double.infinity),
                        child: IntrinsicWidth(child: segment(item))))
                .toList());
        return DecoratedBox(
            decoration: BoxDecoration(
                color: BeeCardTheme.of(context).soft,
                borderRadius: BorderRadius.circular(18)),
            child: Padding(
                padding: const EdgeInsets.all(4),
                child: equal
                    ? row
                    : SingleChildScrollView(
                        controller: scrollController,
                        scrollDirection: Axis.horizontal,
                        child: row)));
      });
}

class BeeMenuRow extends StatelessWidget {
  const BeeMenuRow(
      {super.key,
      required this.title,
      this.subtitle,
      this.leading,
      this.trailing,
      this.onTap,
      this.onLongPress,
      this.selected = false,
      this.danger = false,
      this.divider = false});
  final String title;
  final String? subtitle;
  final Widget? leading, trailing;
  final VoidCallback? onTap, onLongPress;
  final bool selected, danger, divider;
  @override
  Widget build(BuildContext context) => Semantics(
      container: true,
      selected: selected,
      child: InkWell(
          onTap: onTap,
          onLongPress: onLongPress,
          child: Container(
              constraints: const BoxConstraints(minHeight: 58),
              decoration: BoxDecoration(
                  color: selected ? BeeCardTheme.of(context).soft : null,
                  borderRadius: BorderRadius.circular(16),
                  border: divider
                      ? Border(
                          bottom: BorderSide(
                              color: Theme.of(context).dividerColor, width: .8))
                      : null),
              padding: const EdgeInsets.symmetric(vertical: 12, horizontal: 14),
              child: Row(children: [
                if (leading != null) ...[
                  SizedBox(width: 28, child: leading!),
                  const SizedBox(width: 12)
                ],
                Expanded(
                    child: Column(
                        mainAxisSize: MainAxisSize.min,
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                      Text(title,
                          style: TextStyle(
                              fontSize: 15.5,
                              fontWeight: FontWeight.w500,
                              height: 1.3,
                              color: danger
                                  ? Theme.of(context).colorScheme.error
                                  : Theme.of(context).colorScheme.onSurface)),
                      if (subtitle != null) ...[
                        const SizedBox(height: 2),
                        Text(subtitle!,
                            style: TextStyle(
                                fontSize: 12,
                                height: 1.35,
                                color: Theme.of(context)
                                    .colorScheme
                                    .onSurfaceVariant)),
                      ]
                    ])),
                const SizedBox(width: 8),
                if (trailing != null)
                  trailing!
                else if (selected)
                  const BeeLineIcon('Check', size: 18)
                else if (onTap != null)
                  const BeeLineIcon('ChevronRight',
                      size: 17,
                      color: Color(0xff9a9aa0)),
              ]))));
}

/// Quiet label above a settings or information group.
class BeeSectionLabel extends StatelessWidget {
  const BeeSectionLabel(this.label, {super.key});
  final String label;
  @override
  Widget build(BuildContext context) => Padding(
      padding: const EdgeInsets.fromLTRB(6, 16, 6, 8),
      child: Text(label,
          style: TextStyle(
              fontSize: 13,
              fontWeight: FontWeight.w600,
              letterSpacing: .1,
              color: Theme.of(context).brightness == Brightness.dark
                  ? const Color(0xff8e93a8)
                  : const Color(0xff7d849c))));
}

class BeeSection extends StatelessWidget {
  const BeeSection(
      {super.key, required this.title, required this.child, this.action});
  final String title;
  final Widget child;
  final Widget? action;
  @override
  Widget build(BuildContext context) =>
      Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
        Padding(
            padding: const EdgeInsets.fromLTRB(4, 16, 4, 10),
            child: Row(children: [
              Expanded(
                  child: Text(title,
                      style: const TextStyle(
                          fontSize: 16, fontWeight: FontWeight.w600))),
              if (action != null) action!
            ])),
        child,
      ]);
}

enum BeeTone { neutral, success, warning, error, busy }

Color beeToneColor(BuildContext context, BeeTone tone) {
  final dark = Theme.of(context).brightness == Brightness.dark;
  return switch (tone) {
    BeeTone.success => dark ? const Color(0xff8bd4aa) : const Color(0xff38845c),
    BeeTone.warning => dark ? const Color(0xfff5d580) : const Color(0xff88620c),
    BeeTone.error => dark ? const Color(0xffffb3b3) : const Color(0xffb54242),
    _ => Theme.of(context).colorScheme.onSurface
  };
}

class BeeStatus extends StatelessWidget {
  const BeeStatus(
      {super.key,
      required this.label,
      this.detail,
      this.tone = BeeTone.neutral,
      this.action,
      this.icon,
      this.onDismiss,
      this.dismissLabel,
      this.detailMaxLines,
      this.detailOverflow});
  final String label;
  final String? detail;

  /// Detail line limit; null keeps the existing wrapping behavior.
  final int? detailMaxLines;
  final TextOverflow? detailOverflow;
  final BeeTone tone;
  final Widget? action, icon;
  final VoidCallback? onDismiss;
  final String? dismissLabel;
  @override
  Widget build(BuildContext context) {
    final color = beeToneColor(context, tone);
    return Semantics(
        liveRegion: true,
        child: Row(children: [
          if (icon != null)
            icon!
          else if (tone == BeeTone.busy)
            const SizedBox(
                width: 20,
                height: 20,
                child: CircularProgressIndicator(strokeWidth: 2))
          else
            BeeLineIcon(
                switch (tone) {
                  BeeTone.success => 'CircleCheck',
                  BeeTone.error => 'CircleAlert',
                  _ => 'Info'
                },
                color: color,
                size: 20),
          const SizedBox(width: 10),
          Expanded(
              child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                Text(label,
                    style: TextStyle(
                        color: Theme.of(context).colorScheme.onSurface,
                        fontSize: 13,
                        height: 1.5)),
                if (detail != null)
                  Text(detail!,
                      maxLines: detailMaxLines,
                      overflow: detailOverflow,
                      style: TextStyle(
                          fontSize: 11, color: Theme.of(context).hintColor))
              ])),
          if (action != null) action!,
          if (onDismiss != null)
            BeeIconButton(
                label: dismissLabel ??
                    MaterialLocalizations.of(context).closeButtonTooltip,
                icon: const BeeLineIcon('X', size: 16),
                onPressed: onDismiss),
        ]));
  }
}

class BeeEmptyState extends StatelessWidget {
  const BeeEmptyState(
      {super.key, required this.title, this.message, this.icon, this.action});
  final String title;
  final String? message;
  final Widget? icon, action;
  @override
  Widget build(BuildContext context) {
    final content = Padding(
        padding: const EdgeInsets.all(24),
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          icon ?? const BeeLineIcon('ReceiptText', size: 36),
          const SizedBox(height: 12),
          Text(title, style: const TextStyle(fontSize: 16)),
          if (message != null) ...[
            const SizedBox(height: 6),
            Text(message!,
                textAlign: TextAlign.center,
                style:
                    TextStyle(color: Theme.of(context).hintColor, fontSize: 12))
          ],
          if (action != null) ...[const SizedBox(height: 12), action!],
        ]));
    return LayoutBuilder(builder: (context, constraints) {
      if (!constraints.hasBoundedHeight) return content;
      return SingleChildScrollView(
          child: ConstrainedBox(
              constraints: BoxConstraints(minHeight: constraints.maxHeight),
              child: Center(child: content)));
    });
  }
}

class BeeProgress extends StatelessWidget {
  const BeeProgress(
      {super.key,
      required this.value,
      required this.label,
      this.trailing,
      this.semanticsLabel});
  final double? value;
  final String label;
  final String? trailing;
  final String? semanticsLabel;
  @override
  Widget build(BuildContext context) => Column(children: [
        Row(children: [
          Expanded(child: Text(label, style: const TextStyle(fontSize: 12))),
          if (trailing != null)
            Text(trailing!, style: const TextStyle(fontSize: 12))
        ]),
        const SizedBox(height: 8),
        LinearProgressIndicator(
            color: Theme.of(context).colorScheme.primary,
            backgroundColor: BeeCardTheme.of(context).soft,
            value: value == null
                ? null
                : value!.isFinite
                    ? value!.clamp(0, 1)
                    : 0,
            semanticsLabel: semanticsLabel ?? label,
            borderRadius: BorderRadius.circular(999),
            minHeight: 6)
      ]);
}

class BeeSheet extends StatelessWidget {
  const BeeSheet(
      {super.key,
      required this.title,
      required this.child,
      this.footer,
      this.onClose});
  final String title;
  final Widget child;
  final Widget? footer;
  final VoidCallback? onClose;
  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final currentCards = BeeCardTheme.ofTheme(theme);
    final cards = currentCards.surface.a < 1 || currentCards.soft.a < 1
        ? BeeCardTheme.fromBrightness(theme.brightness)
        : currentCards;
    final sheetTheme = identical(cards, currentCards)
        ? theme
        : theme.copyWith(
            dividerColor: cards.divider,
            dividerTheme: theme.dividerTheme.copyWith(color: cards.divider),
            extensions: [
              ...theme.extensions.values.where((e) => e is! BeeCardTheme),
              cards,
            ],
          );
    return Theme(
        data: sheetTheme,
        child: SafeArea(
            top: false,
            child: Padding(
                padding: EdgeInsets.fromLTRB(
                    20, 10, 20, 12 + MediaQuery.viewInsetsOf(context).bottom),
                child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Center(
                          child: Container(
                              width: 36,
                              height: 4,
                              decoration: BoxDecoration(
                                  color: sheetTheme.dividerColor,
                                  borderRadius: BorderRadius.circular(999)))),
                      Row(children: [
                        Expanded(
                            child: Text(title,
                                style: const TextStyle(
                                    fontSize: 20,
                                    fontWeight: FontWeight.w700,
                                    letterSpacing: -.2))),
                        CloseButton(
                            style: IconButton.styleFrom(
                                backgroundColor: cards.soft,
                                minimumSize: const Size(36, 36),
                                maximumSize: const Size(36, 36),
                                padding: EdgeInsets.zero),
                            onPressed: onClose)
                      ]),
                      Flexible(child: child),
                      if (footer != null) ...[
                        const SizedBox(height: 12),
                        footer!
                      ],
                    ]))));
  }
}

Future<T?> showBeeSheet<T>(BuildContext context,
    {required String title, required Widget child, Widget? footer}) {
  FocusManager.instance.primaryFocus?.unfocus();
  const shape = RoundedRectangleBorder(
      borderRadius: BorderRadius.vertical(top: Radius.circular(30)));
  return showModalBottomSheet<T>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      backgroundColor: BeeCardTheme.of(context).overlay,
      constraints:
          BoxConstraints(maxHeight: MediaQuery.sizeOf(context).height * .9),
      shape: shape,
      // The route keeps its opening color. Paint the current surface on its
      // Material so an already visible sheet follows the theme of its contents.
      builder: (sheetContext) => Ink(
          decoration: ShapeDecoration(
              shape: shape, color: BeeCardTheme.of(sheetContext).overlay),
          child: BeeSheet(title: title, footer: footer, child: child)));
}

/// The host keeps the selected value; a sheet can hold a draft until Confirm.
class BeeWheel<T> extends StatefulWidget {
  const BeeWheel(
      {super.key,
      required this.values,
      required this.value,
      required this.label,
      required this.onChanged});
  final List<T> values;
  final T value;
  final String Function(T) label;
  final ValueChanged<T> onChanged;
  @override
  State<BeeWheel<T>> createState() => _BeeWheelState<T>();
}

class _BeeWheelState<T> extends State<BeeWheel<T>> {
  late FixedExtentScrollController controller;
  int get index => widget.values.isEmpty
      ? 0
      : widget.values.indexOf(widget.value).clamp(0, widget.values.length - 1);
  @override
  void initState() {
    super.initState();
    controller = FixedExtentScrollController(initialItem: index);
  }

  bool _syncing = false;
  @override
  void didUpdateWidget(covariant BeeWheel<T> old) {
    super.didUpdateWidget(old);
    if (widget.values.isNotEmpty &&
        controller.hasClients &&
        controller.selectedItem != index) {
      _syncing = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        if (controller.hasClients) controller.jumpToItem(index);
        _syncing = false;
      });
    }
  }

  @override
  void dispose() {
    controller.dispose();
    super.dispose();
  }

  void _move(int delta) {
    if (!controller.hasClients || widget.values.isEmpty) return;
    final target =
        (controller.selectedItem + delta).clamp(0, widget.values.length - 1);
    controller.animateToItem(target,
        duration: MediaQuery.disableAnimationsOf(context)
            ? Duration.zero
            : const Duration(milliseconds: 150),
        curve: Curves.easeOut);
  }

  @override
  Widget build(BuildContext context) => widget.values.isEmpty
      ? const SizedBox.shrink()
      : SizedBox(
          height: 220,
          child: Focus(
              onKeyEvent: (_, event) {
                if (event is KeyDownEvent) {
                  if (event.logicalKey == LogicalKeyboardKey.arrowDown) {
                    _move(1);
                    return KeyEventResult.handled;
                  }
                  if (event.logicalKey == LogicalKeyboardKey.arrowUp) {
                    _move(-1);
                    return KeyEventResult.handled;
                  }
                }
                return KeyEventResult.ignored;
              },
              child: CupertinoPicker(
                  scrollController: controller,
                  itemExtent: 44,
                  onSelectedItemChanged: (i) {
                    if (!_syncing && widget.values[i] != widget.value) {
                      widget.onChanged(widget.values[i]);
                    }
                  },
                  children: widget.values
                      .asMap()
                      .entries
                      .map((e) => GestureDetector(
                          onTap: () => controller.animateToItem(e.key,
                              duration: MediaQuery.disableAnimationsOf(context)
                                  ? Duration.zero
                                  : const Duration(milliseconds: 150),
                              curve: Curves.easeOut),
                          child: Center(
                              child: Text(widget.label(e.value),
                                  style: TextStyle(
                                      fontSize: 16,
                                      color: Theme.of(context)
                                          .colorScheme
                                          .onSurface)))))
                      .toList())));
}

class BeeNavItem {
  const BeeNavItem({required this.label, required this.icon});
  final String label;
  final Widget icon;
}

class BeeBottomBar extends StatelessWidget {
  const BeeBottomBar(
      {super.key,
      required this.items,
      required this.index,
      required this.onChanged,
      this.onRecordLongPress});
  final List<BeeNavItem> items;
  final int index;
  final ValueChanged<int> onChanged;
  final VoidCallback? onRecordLongPress;
  @override
  Widget build(BuildContext context) => SafeArea(
      top: false,
      child: Padding(
          padding: const EdgeInsets.fromLTRB(17, 6, 17, 8),
          child: Material(
              color: BeeCardTheme.of(context).surface,
              borderRadius: BorderRadius.circular(30),
              child: Row(
                  children: items
                      .asMap()
                      .entries
                      .map((e) => Expanded(
                          child: Semantics(
                              selected: e.key == index,
                              child: InkWell(
                                  splashFactory: NoSplash.splashFactory,
                                  highlightColor: Colors.transparent,
                                  onTap: () => onChanged(e.key),
                                  onLongPress: e.key == items.length ~/ 2
                                      ? onRecordLongPress
                                      : null,
                                  borderRadius: BorderRadius.circular(28),
                                  child: Padding(
                                      padding: const EdgeInsets.symmetric(
                                          vertical: 8),
                                      child: Column(
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            e.value.icon,
                                            const SizedBox(height: 2),
                                            Text(e.value.label,
                                                style: TextStyle(
                                                    fontSize: 10,
                                                    color: e.key == index
                                                        ? Theme.of(context)
                                                            .colorScheme
                                                            .primary
                                                        : null))
                                          ]))))))
                      .toList()))));
}

/// Shared by the real App and component previews; the source keeps platform typography.
/// Applies the global Miuix / HyperOS-inspired visual language: neutral canvas,
/// flat super-rounded cards, pill controls, soft inputs and large left titles.
ThemeData applyBeeCardTheme(ThemeData source) {
  final dark = source.brightness == Brightness.dark;
  final cards = BeeCardTheme.fromBrightness(source.brightness);
  final accent = source.colorScheme.primary;
  final contrast =
      ThemeData.estimateBrightnessForColor(accent) == Brightness.light
          ? const Color(0xff15171a)
          : Colors.white;
  final onSurface = dark ? const Color(0xfff5f5f7) : const Color(0xff1c1c1e);
  final onSurfaceVariant =
      dark ? const Color(0xff9a9aa1) : const Color(0xff85868c);
  final disabledSurface = dark ? const Color(0xff2c2c2e) : const Color(0xffe5e5ea);
  final textTheme = source.textTheme
      .apply(bodyColor: onSurface, displayColor: onSurface)
      .copyWith(
        titleLarge: source.textTheme.titleLarge?.copyWith(
            fontWeight: FontWeight.w700,
            letterSpacing: -.3,
            color: onSurface),
        titleMedium: source.textTheme.titleMedium
            ?.copyWith(fontWeight: FontWeight.w600, color: onSurface),
        bodyMedium: source.textTheme.bodyMedium
            ?.copyWith(fontSize: 14.5, height: 1.45, color: onSurface),
        bodyLarge: source.textTheme.bodyLarge
            ?.copyWith(fontSize: 15.5, height: 1.4, color: onSurface),
      );
  final buttonShape = RoundedRectangleBorder(
      borderRadius: BorderRadius.circular(BeeUiTokens.buttonRadius));
  final inputBorder = OutlineInputBorder(
      borderRadius: BorderRadius.circular(BeeUiTokens.controlRadius),
      borderSide: BorderSide.none);

  return source.copyWith(
    brightness: source.brightness,
    scaffoldBackgroundColor: cards.canvas,
    canvasColor: cards.canvas,
    cardColor: cards.surface,
    dividerColor: cards.divider,
    hintColor: onSurfaceVariant,
    disabledColor: onSurface.withValues(alpha: .35),
    primaryColor: accent,
    iconTheme: IconThemeData(color: onSurface, size: 24),
    textTheme: textTheme,
    dividerTheme: source.dividerTheme.copyWith(
        color: cards.divider, thickness: 0.8, space: 0.8),
    extensions: [
      ...source.extensions.values.where((e) => e is! BeeCardTheme),
      cards
    ],
    colorScheme: source.colorScheme.copyWith(
        primary: accent,
        onPrimary: contrast,
        secondary: accent,
        surface: cards.surface,
        onSurface: onSurface,
        onSurfaceVariant: onSurfaceVariant,
        secondaryContainer: cards.soft,
        onSecondaryContainer: onSurface,
        surfaceTint: Colors.transparent,
        outlineVariant: cards.divider,
        outline: cards.divider),
    progressIndicatorTheme: source.progressIndicatorTheme.copyWith(
        color: accent,
        linearTrackColor: cards.soft,
        circularTrackColor: cards.soft,
        refreshBackgroundColor: cards.surface),
    appBarTheme: source.appBarTheme.copyWith(
        backgroundColor: cards.canvas,
        foregroundColor: onSurface,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        scrolledUnderElevation: 0,
        centerTitle: false,
        iconTheme: IconThemeData(color: onSurface, size: 24),
        titleTextStyle: TextStyle(
            fontSize: 22,
            fontWeight: FontWeight.w700,
            letterSpacing: -.3,
            color: onSurface),
        toolbarHeight: 56),
    cardTheme: source.cardTheme.copyWith(
        color: cards.surface,
        elevation: 0,
        margin: EdgeInsets.zero,
        shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(BeeUiTokens.cardRadius))),
    filledButtonTheme: FilledButtonThemeData(
        style: FilledButton.styleFrom(
            backgroundColor: accent,
            foregroundColor: contrast,
            disabledBackgroundColor: accent.withValues(alpha: .35),
            disabledForegroundColor: contrast.withValues(alpha: .85),
            elevation: 0,
            minimumSize: const Size(46, 46),
            padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 12),
            textStyle: const TextStyle(
                fontSize: 15, fontWeight: FontWeight.w600, letterSpacing: .1),
            shape: buttonShape)),
    elevatedButtonTheme: ElevatedButtonThemeData(
        style: ElevatedButton.styleFrom(
            backgroundColor: cards.surface,
            foregroundColor: onSurface,
            elevation: 0,
            shadowColor: Colors.transparent,
            minimumSize: const Size(46, 46),
            padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 12),
            textStyle: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
            shape: buttonShape)),
    outlinedButtonTheme: OutlinedButtonThemeData(
        style: OutlinedButton.styleFrom(
            foregroundColor: onSurface,
            backgroundColor: cards.surface,
            side: BorderSide(color: cards.divider),
            minimumSize: const Size(46, 46),
            padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 12),
            textStyle: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
            shape: buttonShape)),
    textButtonTheme: TextButtonThemeData(
        style: TextButton.styleFrom(
            foregroundColor: accent,
            minimumSize: const Size(44, 44),
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
            textStyle:
                const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
            shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(18)))),
    inputDecorationTheme: source.inputDecorationTheme.copyWith(
        filled: true,
        fillColor: cards.soft,
        contentPadding:
            const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
        hintStyle: TextStyle(fontSize: 15, color: onSurfaceVariant),
        labelStyle: TextStyle(fontSize: 13, color: onSurfaceVariant),
        floatingLabelStyle: TextStyle(
            fontSize: 12,
            fontWeight: FontWeight.w500,
            color: onSurfaceVariant),
        prefixIconColor: onSurfaceVariant,
        suffixIconColor: onSurfaceVariant,
        border: inputBorder,
        enabledBorder: inputBorder,
        disabledBorder: inputBorder,
        errorBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(BeeUiTokens.controlRadius),
            borderSide: BorderSide(color: source.colorScheme.error, width: 1.2)),
        focusedBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(BeeUiTokens.controlRadius),
            borderSide: BorderSide(color: accent, width: 1.5)),
        focusedErrorBorder: OutlineInputBorder(
            borderRadius: BorderRadius.circular(BeeUiTokens.controlRadius),
            borderSide: BorderSide(color: source.colorScheme.error, width: 1.5))),
    switchTheme: SwitchThemeData(
        trackColor: WidgetStateProperty.resolveWith<Color?>((states) {
          if (states.contains(WidgetState.disabled)) {
            return states.contains(WidgetState.selected)
                ? accent.withValues(alpha: .35)
                : disabledSurface;
          }
          return states.contains(WidgetState.selected)
              ? accent
              : (dark ? const Color(0xff5a5a5e) : const Color(0xffe5e5e7));
        }),
        thumbColor: WidgetStateProperty.resolveWith<Color?>((states) {
          if (states.contains(WidgetState.disabled)) {
            return Colors.white.withValues(alpha: .7);
          }
          return Colors.white;
        }),
        trackOutlineColor: const WidgetStatePropertyAll(Colors.transparent),
        overlayColor: WidgetStatePropertyAll(accent.withValues(alpha: .12))),
    checkboxTheme: CheckboxThemeData(
        shape: const CircleBorder(),
        fillColor: WidgetStateProperty.resolveWith<Color?>((states) {
          if (states.contains(WidgetState.disabled)) {
            return states.contains(WidgetState.selected)
                ? accent.withValues(alpha: .35)
                : disabledSurface;
          }
          return states.contains(WidgetState.selected)
              ? accent
              : (dark ? const Color(0xff5a5a5e) : const Color(0xffd9d9de));
        }),
        checkColor: const WidgetStatePropertyAll(Colors.white),
        overlayColor: WidgetStatePropertyAll(accent.withValues(alpha: .12))),
    chipTheme: source.chipTheme.copyWith(
        brightness: source.brightness,
        backgroundColor: cards.soft,
        disabledColor: disabledSurface,
        selectedColor: accent.withValues(alpha: .14),
        secondarySelectedColor: accent.withValues(alpha: .14),
        checkmarkColor: accent,
        showCheckmark: false,
        side: BorderSide.none,
        shape: const StadiumBorder(),
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        labelPadding: const EdgeInsets.symmetric(horizontal: 4),
        labelStyle: TextStyle(fontSize: 13, fontWeight: FontWeight.w500, color: onSurface)),
    dialogTheme: source.dialogTheme.copyWith(
        backgroundColor: cards.surface,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(28)),
        titleTextStyle: TextStyle(
            fontSize: 19,
            fontWeight: FontWeight.w700,
            letterSpacing: -.2,
            color: onSurface),
        contentTextStyle: TextStyle(
            fontSize: 14.5, height: 1.55, color: onSurfaceVariant)),
    bottomSheetTheme: source.bottomSheetTheme.copyWith(
        backgroundColor: cards.surface,
        modalBackgroundColor: cards.surface,
        surfaceTintColor: Colors.transparent,
        elevation: 0,
        modalElevation: 0,
        shape: const RoundedRectangleBorder(
            borderRadius: BorderRadius.vertical(top: Radius.circular(30)))),
    listTileTheme: ListTileThemeData(
        contentPadding: const EdgeInsets.symmetric(horizontal: 16),
        minVerticalPadding: 10,
        horizontalTitleGap: 12,
        minLeadingWidth: 24,
        iconColor: onSurface,
        textColor: onSurface,
        titleTextStyle: TextStyle(
            fontSize: 15.5, fontWeight: FontWeight.w500, height: 1.3, color: onSurface),
        subtitleTextStyle: TextStyle(
            fontSize: 12.5, height: 1.4, color: onSurfaceVariant),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18))),
    bottomNavigationBarTheme: source.bottomNavigationBarTheme.copyWith(
        backgroundColor: Colors.transparent,
        selectedItemColor: accent,
        unselectedItemColor: onSurfaceVariant,
        showUnselectedLabels: true,
        elevation: 0),
    navigationBarTheme: NavigationBarThemeData(
        backgroundColor: cards.surface,
        surfaceTintColor: Colors.transparent,
        indicatorColor: accent.withValues(alpha: .14),
        elevation: 0,
        labelTextStyle: WidgetStateProperty.resolveWith<TextStyle?>((states) {
          final selected = states.contains(WidgetState.selected);
          return TextStyle(
              fontSize: 11.5,
              fontWeight: selected ? FontWeight.w600 : FontWeight.w500,
              color: selected ? accent : onSurfaceVariant);
        }),
        iconTheme: WidgetStateProperty.resolveWith<IconThemeData?>((states) {
          final selected = states.contains(WidgetState.selected);
          return IconThemeData(
              size: 23, color: selected ? accent : onSurfaceVariant);
        })),
    floatingActionButtonTheme: source.floatingActionButtonTheme.copyWith(
        backgroundColor: accent,
        foregroundColor: contrast,
        elevation: 0,
        focusElevation: 0,
        hoverElevation: 0,
        highlightElevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20))),
    tabBarTheme: source.tabBarTheme.copyWith(
        labelColor: accent,
        unselectedLabelColor: onSurfaceVariant,
        indicatorColor: accent,
        dividerColor: Colors.transparent,
        indicatorSize: TabBarIndicatorSize.label,
        labelStyle: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
        unselectedLabelStyle:
            const TextStyle(fontSize: 15, fontWeight: FontWeight.w500)),
    sliderTheme: source.sliderTheme.copyWith(
        activeTrackColor: accent,
        inactiveTrackColor: cards.soft,
        thumbColor: accent,
        overlayColor: accent.withValues(alpha: .12),
        trackHeight: 6,
        thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 9),
        overlayShape: const RoundSliderOverlayShape(overlayRadius: 18)),
    popupMenuTheme: source.popupMenuTheme.copyWith(
        color: cards.surface,
        surfaceTintColor: Colors.transparent,
        elevation: 8,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20))),
    snackBarTheme: source.snackBarTheme.copyWith(
        backgroundColor: dark ? const Color(0xfff2f2f5) : const Color(0xff1c1c1e),
        actionTextColor: accent,
        behavior: SnackBarBehavior.floating,
        elevation: 0,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
        contentTextStyle: TextStyle(
            fontSize: 14, height: 1.4, color: dark ? onSurface : Colors.white)),
    textSelectionTheme: source.textSelectionTheme.copyWith(
        cursorColor: accent,
        selectionColor: accent.withValues(alpha: .25),
        selectionHandleColor: accent),
  );
}
