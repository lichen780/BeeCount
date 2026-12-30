# 上游同步与定制改动指南（Fork of TNT-Likely/BeeCount）

本仓库是 **[TNT-Likely/BeeCount](https://github.com/TNT-Likely/BeeCount) 4.3.1** 的定制分支，主要增加了 **Android 自动记账**、**优惠金额记录与展示**、**洞察页日视图日历**、**全局 Miuix/HyperOS 风格 UI** 以及自定义发布工作流。

> 给 AI 助手的硬性要求：用户要求「跟进上游 / 合并新版本」时，先读本文件，再动代码。**不要用上游文件整体覆盖本仓库的定制文件**；冲突时按「保留定制功能 + 移植上游修复」的原则手工合并。未经用户明确要求，不要自动 `git commit` / `git push`。

---

## 一、合并上游前的检查步骤

1. 备份当前分支（新建分支或打 tag），确认工作区干净。
2. 拉取上游：`git fetch https://github.com/TNT-Likely/BeeCount.git`（或配置 upstream remote），对比 `HEAD` 与上游新 tag / `main`。
3. 先看上游改了哪些文件：`git diff --name-only HEAD...upstream/main`，重点看是否触碰下面「需重点保护的文件」。
4. 合并（`git merge upstream/main` 或上游 tag），按下方优先级解决冲突。
5. 合并后按「验证清单」跑静态检查、Kotlin 单测和至少一次 Android 构建。
6. 检查 `android/app/src/main/AndroidManifest.xml`、`MainActivity.kt`、`android/app/build.gradle`、`lib/data/db.dart`、本地化文件和发布工作流是否被上游冲突覆盖。

---

## 二、必须保留的定制功能与对应文件

### 1. Android 自动记账（最核心，优先级最高）

目录：`android/app/src/main/kotlin/com/tntlikely/beecount/payment/`

| 文件 | 作用 | 合并注意 |
|---|---|---|
| `PaymentWatchService.kt` | 无障碍服务主流程：监听目标 App 页面事件、读无障碍节点、截屏 OCR、通知回退、调用分析器、去重、数据库查重、弹快记/重复确认窗 | 核心文件，尽量保留本仓库版本；只移植上游独立的兼容修复 |
| `PaymentPageAnalyzer.kt` | 识别规则：支付成功页判定、收银台待支付嗅探、金额/原价/优惠/商户/支付方式/交易号/支付时间解析、内部划转过滤、历史账单判断 | 规则相关改动优先保留；修改后同步补 `PaymentPageAnalyzerTest` |
| `PaymentRecognitionPolicy.kt` / `PaymentPageGate.kt` / `PaymentOcrGuard.kt` | 按 App 选择节点/OCR 优先级；微信 OCR 前页面来源门禁；微信 OCR 后媒体内容与支付页面字段校验 | 修改后同步补对应单测 |
| `PaymentPending.kt` | 收银台待支付缓存（TTL 120 秒，结果页金额冲突时丢弃） | 保留 |
| `PaymentQuickRecordStore.kt` | 直接读写 BeeCount SQLite：读账本/分类/账户、写入交易、按交易单号/OCR 指纹/商户查询相关支出（元数据表 `payment_capture_meta` 持久化，个人备份表） | 上游若改数据库结构需同步表名/字段 |
| `PaymentQuickRecordOverlay.kt` | 原地底部快记面板：金额、分类宫格、二级分类、优惠展示、保存/保存并存下一笔 | 保留并兼容上游 UI 组件 |
| `PaymentDuplicateConfirmOverlay.kt` | 隔天重复订单确认全屏浮窗：「已有相关记录的确认」（交易单号/OCR 指纹/商户匹配）→ 取消 / 是，继续记录 | 保留 |
| `PaymentWatchStore.kt` | 事件去重：交易号 / 金额 / 商户 / 页面指纹，5 秒无记录关闭冷却、90 秒已有记录冷却、5 分钟同页冷却、跨通道 120 秒合并 | 保留 |
| `PaymentNotificationListenerService.kt` / `PaymentNotificationParser.kt` | 通知监听补充通道：只监听用户勾选的支付 App，离线严格解析已完成消费通知，过滤待支付/失败/退款/收款/转账/提现/还款/验证码/营销 | 不读取短信；保留 |
| `PaymentRules.kt` / `PaymentRulesStore.kt` | 云端规则模型、拉取、缓存、代理回退、合并 | 规则结构变更需兼容旧缓存并保持 `payment_rules.json` 紧凑 |
| `PaymentWatchApps.kt` / `PaymentWatchDebug.kt` / `PaymentKeepAliveService.kt` | 目标 App 配置、调试日志浮窗、前台保活常驻通知 | 保留；通知栏文案在 `res/values/strings.xml` 与 `values-en/strings.xml` |
| `PaymentCategoryMatcher.kt` / `PaymentCategoryIcons.kt` / `PaymentCategoryIconRenderer.kt` | 云端规则关键词匹配分类、读取 App 真实分类图标并渲染 | 保留 |
| `PaymentScreenOcr.kt` | PP-OCRv6 Tiny 本地截屏 OCR | 保留 |
| `PaymentDebugOverlay.kt` / `CurrencySymbols.kt` | 调试浮窗、货币符号 | 保留 |

配套原生/资源文件也要保留：

- `android/app/src/main/java/com/paddle/ocr/**`：PaddleOCR Android SDK 精简源码
- `android/app/src/main/assets/models/v6/**`：PP-OCRv6 Tiny 模型
- `android/app/src/main/assets/licenses/*Paddle*`、`*ONNX*`、`*OpenCV*`：第三方许可
- `android/app/libs/onnxruntime-reduced-arm64-v8a.aar`、`opencv-minimal-arm64-v8a.aar`
- `android/app/src/main/kotlin/com/google/android/accessibility/selecttospeak/SelectToSpeakService.kt`：无障碍服务壳（部分机型需要）
- `android/app/src/main/res/xml/payment_watch_accessibility.xml`
- `android/app/src/test/kotlin/com/tntlikely/beecount/payment/PaymentPageAnalyzerTest.kt`、`PaymentNotificationParserTest.kt`
- 根目录 `payment_rules.json`：云端规则（v14，紧凑 JSON，**不要塞注释/说明字段**）

核心行为约定（改代码时不得破坏）：

1. **不识别短信**；通知读取只针对设置页里已勾选的支付 App。
2. 识别来源：无障碍节点文本 + 截屏 OCR（微信 8.0.81+ 节点被清空，页面切换时直接 OCR + 一次短延迟补拍；OCR 前用窗口结构门禁拦截聊天页/图片查看器/视频播放器，OCR 后过媒体特征与支付页面字段校验；支付宝可正常读节点，节点优先，仅节点为空或节点未命中成功页时回退 OCR）+ 通知补充通道，三路统一走 `PaymentPageAnalyzer` 和 `PaymentWatchService.showCandidate`。
3. 持久判重：**以 BeeCount 数据库 `transactions` 为准，永久有效**，条件为 `type='expense'` 且 `ABS(amount - 候选金额) <= 0.005` 且同一本地自然日（候选的 `occurredAtMs`，缺省为当前时间）。不再使用 30 天偏好账本。
4. 当天重复打开：查重命中且 `isToday` → 静默跳过。
5. 隔天重复打开：查重命中且非今天 → 弹 `PaymentDuplicateConfirmOverlay`；点「是」走 `confirmedDuplicate=true` 正常弹快记面板；点「取消」不写库，登记 90 秒已有记录冷却。
6. 数据库无相关记录（交易单号 / OCR 页面指纹 / 同应用同商户 / 旧备注商户均不匹配）→ 无论当天还是历史账单都弹快记面板；未保存关闭只保留 5 秒短冷却，切页会清掉该短冷却，重新显示页面仍弹窗。有当天相关记录则登记 90 秒冷却并静默跳过，有历史相关记录弹重复确认。
7. 收银台待支付缓存 TTL 120 秒；跨通道 120 秒合并；同签名 90 秒展示/已有记录冷却；同页 5 分钟冷却。
8. 原地快记直写 SQLite 时同时写入 `amount`、`native_amount`、`original_amount`、`discount_amount` 等字段，并刷新统计/预算/同步。

### 可参考的同类开源实现（仅借鉴思路）

后续增强自动记账识别时，可参考以下仓库的识别/去重思路，但保持本仓库离线、不读短信的原则：

- `entercs/automatic-accounting-app`：通知监听为主、无障碍截屏补充、跨通道去重
- `FuShengDuoBuYu/AutoBookKeepingBeta`：通知正则预筛；其云端大模型方案不采用
- `huanghhcri/SmartLedger`：多来源通知模板解析、金额/余额过滤、去重与确认解耦
- `qa13202177612-wq/jianji`：无障碍 + OCR、历史订单日期闸、状态/金额距离校验
- `JinTao26/dingzhang`：收银台待支付缓存、页面指纹去重、内部划转/退款过滤
- `GT-l/bookkeeper-app`：收银台门禁、OCR 前台校验与稳定性等待、重复入账冷却

### 2. 原生接入点（合并时最容易被上游冲掉，需逐项核对）

- `android/app/src/main/AndroidManifest.xml`
  - 无障碍服务 `com.google.android.accessibility.selecttospeak.SelectToSpeakService`，配置指向 `@xml/payment_watch_accessibility`，label `@string/payment_watch_service_label`
  - 通知监听服务 `.payment.PaymentNotificationListenerService`，权限 `BIND_NOTIFICATION_LISTENER_SERVICE`
  - 前台保活服务 `.payment.PaymentKeepAliveService`（`foregroundServiceType` 按当前文件保留）
- `android/app/src/main/kotlin/com/tntlikely/beecount/MainActivity.kt`
  - 保留设置页/授权相关 MethodChannel 方法：无障碍与通知读取权限检测、跳转系统设置等（Flutter 侧通过 `payment_watch_service.dart` 调用）
- `android/app/build.gradle`
  - 保留 `PAYMENT_RULES_URL` BuildConfig 字段（支持 `PAYMENT_RULES_URL` 环境变量覆盖，默认值见文件）
  - 保留 PaddleOCR / ONNX Runtime / OpenCV 本地 AAR 依赖、模型 assets 配置、`testImplementation 'junit:junit:4.13.2'`
  - 保留固定签名读取逻辑与 arm64-only 构建参数（如上游也改这块，手工合并不要丢）
- Flutter 侧：
  - `lib/services/platform/payment_watch_service.dart`
  - `lib/pages/automation/payment_watch_settings_page.dart`
  - 设置页为 Miuix 风格：识别应用列表一行一个、左侧胶囊开关、通知读取（补充通道）状态与系统授权入口

### 3. 优惠金额（数据库 + UI）

- `lib/data/db.dart` / `lib/data/db.g.dart`
  - `transactions` 表新增并保留 `original_amount`、`discount_amount` 两列及迁移逻辑（当前 `schemaVersion = 41`；上游若升级版本号，**保留两列迁移并合并到新版本迁移路径，再重新生成 `db.g.dart`**）
- 涉及展示/编辑的文件（合并 UI 冲突时保留优惠逻辑）：
  - `lib/pages/shared/transactions/transaction_list_item.dart`
  - `lib/pages/shared/transactions/bindings/transaction_row_labels.dart`、`transaction_tile.dart`
  - `lib/pages/transaction/detail/bindings/transaction_detail_controls.dart`
  - `packages/beecount_business_ui/lib/src/transactions/transaction_fields.dart`、`transaction_row.dart`、`transaction_row_layout.dart`
  - `lib/pages/main/analytics/**`（优惠统计/排行）
  - `payment/` 原生侧 `PaymentPageAnalyzer`、`PaymentQuickRecordOverlay`、`PaymentQuickRecordStore`、`PaymentRules`、`PaymentRulesStore`
- 本地化：`lib/l10n/app_en.arb`、`app_zh.arb`、`app_zh_TW.arb` 与生成文件；新增文案按根 `AGENTS.md` 规则同时更新简体、繁体中文、英文，韩/俄仅在用户明确要求时补

### 4. 洞察页「日」视图日历 + 账单删除

- `lib/pages/main/analytics_page.dart`：新增「日」标签（排在月/年/全部前），承载月历与当日账单
- `lib/pages/main/analytics/widgets/analytics_calendar.dart`（定制新增）：洞察页内嵌月历，支持农历与每日收支
- `lib/utils/chinese_lunar_calendar.dart`（定制新增）：农历计算
- `lib/pages/main/analytics/bindings/analytics_data.dart`、`analytics_actions.dart`、`widgets/analytics_content.dart`、`analytics_ranking.dart`：日维度数据、分享海报等
- `lib/pages/main/analytics/widgets/analytics_calendar.dart` 内嵌 `CalendarTransactions`
- `lib/pages/calendar/bindings/calendar_transactions.dart`：日账单卡片，支持左滑删除（确认后删库并刷新 `countsForLedgerProvider` / `statsRefreshProvider` / `budgetRefreshProvider` / `calendarRefreshProvider`，调用 `PostProcessor.sync`）
- `lib/pages/calendar/calendar_page.dart`、`lib/pages/calendar/widgets/calendar_month_view.dart`、`packages/beecount_business_ui/lib/src/transactions/calendar_components.dart`：月历农历与样式定制

### 5. 全局 Miuix / HyperOS 风格 UI

- `lib/theme.dart`、`lib/styles/tokens.dart`、`lib/providers/theme_providers.dart`、`lib/main.dart`
- `lib/pages/main/home/widgets/home_header.dart`、`lib/pages/shared/appearance/primary_header.dart`、`lib/pages/shared/navigation/ledger_tab_bar.dart`
- `packages/beecount_ui/lib/beecount_ui.dart` 及 `src/` 下：`compact_tabs.dart`、`controls.dart`、`dialogs.dart`、`form_components.dart`、`foundations.dart`、`layout_components.dart`、`local_sheet.dart`、`page_components.dart`
- 同步迁移上游新加的组件时：保留本仓库的圆角、间距、配色/字体 token，不要把 `packages/beecount_ui` 整体回退为上游版本

### 6. 发布工作流

- `.github/workflows/beta-release.yml`、`.github/workflows/release.yml`：本仓库自定义，使用 GitHub Secrets 固定 Android 签名（`ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`），arm64 Release APK，规则地址默认取仓库 Raw 并通过 `gh-proxy.com` / `ghproxy.com` 代理回退
- `.github/workflows/manual-build.yml` 已删除；不要因为合并上游而恢复（除非用户要求）
- 合并上游时工作流一般保留本仓库版本；只在用户明确要求升级 CI 时才参考上游改动

---

## 三、推荐冲突处理顺序

1. **原生 payment 目录与 OCR 资源**：冲突时保留本仓库实现，只把上游对接口/编译的改动手工适配进来。
2. **Manifest / MainActivity / build.gradle**：以本仓库为底，补上游新增的权限、组件、依赖；逐项核对第二节第 2 点。
3. **数据库与生成文件**：先合并 `lib/data/db.dart` 的表定义与迁移，再执行代码生成更新 `db.g.dart`；禁止手改生成文件或直接采用上游版本覆盖。
4. **Flutter 页面/组件**：若上游重构了页面结构，保留本仓库的业务入口（自动记账设置、洞察日标签、日历删除、优惠展示、Miuix 主题），把上游修复/新功能重新接入。
5. **本地化**：以 `.arb` 为准重新生成 `app_localizations*.dart`，保留定制文案 key，同时遵守根 `AGENTS.md` 的简体/繁体/英文要求。
6. **工作流**：保留本仓库发布配置，不自动恢复已删除的 manual-build。

---

## 四、合并后验证清单

```bash
# Flutter 静态检查
flutter analyze lib/services/platform/payment_watch_service.dart \
  lib/pages/automation/payment_watch_settings_page.dart \
  lib/pages/calendar/bindings/calendar_transactions.dart \
  lib/pages/main/analytics_page.dart

# Kotlin 单元测试（至少 12 个：PageAnalyzer 8 + NotificationParser 4）
cd android && ./gradlew :app:testDevDebugUnitTest --offline

# 原生编译
./gradlew :app:compileDevDebugKotlin --offline
```

真机回归关注点：

- 微信/支付宝支付成功页能识别金额、商户、原价、优惠并弹出原地快记面板
- 微信支付成功页商户在金额上方、银行名不误当商户
- 收银台待支付页先缓存，结果页缺失商户/金额时能补全
- 同一订单当天再次打开始终静默；隔天再打开弹「已有相关记录」确认窗；点「是」弹快记面板，点「取消」不写库
- 通知监听只对已勾选 App 生效，不读短信；通知与 OCR 同一笔只弹一次
- 快记保存后数据库写入 `original_amount` / `discount_amount`；在首页或洞察页删除该笔后，再次打开同一支付页会重新识别
- 重复记录确认窗显示在屏幕下方，文案精简为金额、日期、商户和记录数量
- 微信聊天页内嵌支付截图/视频画面不会触发 OCR 弹窗；微信仅对门禁明确识别为支付页的窗口做 OCR，未知页面默认不自动识别
- 停留在支付成功页后直接息屏/锁屏，不再延迟 OCR 或弹出快记面板
- 洞察页「日」标签月历、农历、当日账单左滑删除、统计刷新正常
- 发布工作流仍能读取固定签名并通过 `PAYMENT_RULES_URL` 拉取 `payment_rules.json`

---

## 五、给后续 AI 的一句话总结

这是一个以 **BeeCount 4.3.1** 为上游的自动记账增强分支：**跟进上游时，`payment/` 原生自动记账链路、数据库优惠字段与迁移、洞察日视图日历、Miuix 主题、自定义发布工作流属于必须保留的定制；其余上游功能与修复尽量跟进。**