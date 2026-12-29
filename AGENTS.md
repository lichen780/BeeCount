# Agent Instructions

## Localization

- When adding or changing source strings, update the corresponding Traditional Chinese entries (`app_zh_TW.arb`) in the same change.
- Add or change Korean (`app_ko.arb`) and Russian (`app_ru.arb`) translations only when the user explicitly asks.
- Default localization verification covers Simplified Chinese, Traditional Chinese, and English. Run Korean or Russian localization checks only when the user explicitly asks. This applies to automated tests, manual QA, and screenshots.
- These instructions apply to agent work. Follow the project's localization generator and fallback behavior for untranslated entries.

## Git Workflow

- Commit messages must follow the project's Conventional Commits format and use Chinese for the subject and body.
- Pull request titles and descriptions must use Chinese. PR titles must follow the same Conventional Commits format as commit messages.
- Merge pull requests using **Squash Merge** (`method: "squash"` / `gh pr merge --squash`) by default to keep a clean single-commit linear history on `main`, unless the user explicitly asks to preserve individual commits.

## Local Device Data

- Never run Flutter integration tests against the user's installed app package. Flutter uninstalls the application when integration tests finish, deleting its local data.
- Device integration tests must use a separate application ID or bundle ID, verified from the built artifact before installation. Otherwise use unit/widget tests and normal app runs.
- Preserve a private backup of the device database, preferences and attachments before any operation that can reinstall, clear or replace the app. Do not print credentials or commit backups.

## Local-First Architecture

BeeCount 是本地优先（Local-First）应用，UI 始终以本地 SQLite 与本地持久状态为第一事实源，远端变化通过同步引擎落本地后响应式驱动 UI。改动页面、Provider、云同步或数据库前，必须遵守 [Local-First 工程基准原则](docs/architecture/local-first-principles.md)：

- **禁止 Network-First 阻塞页面**：业务页面进入、切 Tab/账本或后台同步刷新时，不得用全屏 `CircularProgressIndicator` 等待网络返回；云端主导对象采用本地缓存优先 + 后台静默刷新（SWR），并在同步链路预热缓存。
- **写操作本地即时生效**：不得在本地保存路径或 SQLite `db.transaction()` 锁内发起网络请求（含 token refresh、能力探测、汇率拉取）；读取当前用户 ID 优先使用同步本地态（`cachedCurrentUser` / `currentUserId`）。
- **断网不丢状态、请求必有超时**：临时网络/5xx 故障不得清除本地持久化 session；所有 HTTP 请求必须设置明确超时。
- **零闪屏与防丢草稿**：高频本地 Provider 不滥用 `.autoDispose`，监听同步/刷新 tick 的 `AsyncValue.when` 默认加 `skipLoadingOnReload: true`，禁止在 `build()` 中反复新建 `Future`；高频 SQL 过滤与 JOIN 列需在 `_ensureQueryIndexes()` 补齐索引并避免 N+1 查询。

## Delivery Workflow

处理 BeeCount 项目开发任务时，先读取 [开发流程](.agents/skills/beecount-delivery/SKILL.md) 并按任务授权分流。用户指定单独阶段时从对应 Skill 开始，实质 UI 改动先出 HTML。
社区维护任务按对象选用 [社区 Issue 分流](.agents/skills/beecount-issue-triage/SKILL.md) 或 [外部 PR 审查与收口](.agents/skills/beecount-external-pr/SKILL.md)。

## 定制改动与上游同步（基于 BeeCount 4.3.1 的 Fork）

本仓库基于 [TNT-Likely/BeeCount](https://github.com/TNT-Likely/BeeCount) 4.3.1 定制开发，主要增加了 Android 自动记账（无障碍 + 本地 OCR + 通知监听，不读取短信）、账单优惠金额字段（`original_amount` / `discount_amount`）、洞察页「日」标签月历（含农历与账单左滑删除）、全局 Miuix/HyperOS 风格 UI，以及自定义发布工作流。

**跟进或合并上游 BeeCount 代码前，必须先完整阅读 [docs/upstream-sync.md](docs/upstream-sync.md)。** 禁止用上游文件整体覆盖本仓库的定制功能：必须保留 `android/app/src/main/kotlin/com/tntlikely/beecount/payment/` 自动记账链路、原生 Manifest/构建接入、数据库优惠字段及迁移、洞察页日视图日历改动、Miuix 主题文件和自定义发布工作流，再把上游修复手工移植进来。未经用户明确要求，不要自动执行 `git commit` 或 `git push`。

## 自动记账识别回归规则（必须遵守）

`docs/payment-recognition-regression.md` 记录了 23 张真实支付截图的期望识别结果，对应的自动化测试是 `android/app/src/test/kotlin/com/tntlikely/beecount/payment/PaymentScreenshotRegressionTest.kt`。

**只要修改了自动记账识别范围的代码（`android/app/src/main/kotlin/com/tntlikely/beecount/payment/` 下的解析/OCR/规则/快记面板，或 `payment_rules.json`），就必须运行 `cd android && ./gradlew :app:testDevDebugUnitTest --offline`，确认 23 张截图的回归用例全部通过。** 不允许删除、弱化或跳过这些用例来迁就实现；若识别预期确实要调整，需先向用户确认并同步更新测试与文档。
