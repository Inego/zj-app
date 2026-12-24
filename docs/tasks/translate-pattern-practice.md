# Task Handover: Translate Pattern Practice (`menu.pattern_practice` & `practice.*`)

> **Audience:** Individual translation subagents, each assigned **one** target locale.
> **Scope:** Translate all **24** Pattern Practice keys (`menu.pattern_practice` + 23 `practice.*` keys) from the English source bundle into a single target `assets/i18n/ui_<lang>.properties` file.

---

## 1. Objective & Boundaries

### What you own
Add localized translations for all **24** keys (listed in [Section 6](#6-complete-key-reference-24-keys)) into your single assigned target file `assets/i18n/ui_<lang>.properties`:
1. **`menu.pattern_practice`** — insert directly after `menu.tutorial=...` in the `# Game menu` block near the top of `assets/i18n/ui_<lang>.properties` (matching `assets/i18n/ui.properties` line 21).
2. **All 23 `practice.*` keys** — insert as a block right before `sheet.title=` near the end of `assets/i18n/ui_<lang>.properties`, in the exact order they appear in `assets/i18n/ui.properties` (lines 1063–1085).

### What you MUST NOT touch
- **Do not edit `assets/i18n/ui.properties`** — English is the sole authoritative source of truth.
- **Do not edit any other locale's `ui_*.properties` file.**
- **Do not modify the existing `sheet.*` keys** at the end of `assets/i18n/ui_<lang>.properties` — they are already localized across all 17 locales (use them as a terminology reference only).
- **Do not edit Kotlin code**, `assets/reference/**`, or generated `lang/*.zip` packs.
- **Do not edit `assets/i18n/untranslated-keys.txt`** unless your task prompt explicitly states that you are performing the final cleanup pass after all 17 non-English locales have been translated.
  - *Why:* `BundleCoverageTest` enforces both missing-key and stale-entry guards. Removing keys before all 17 locales declare them fails coverage; leaving keys in after all 17 locales declare them fails the stale-entry guard. The coordinator owns that final cleanup pass.
- **Do not translate the 4 unrelated pre-existing keys** in `untranslated-keys.txt` (`turn.preparing`, `setup.bots.neural`, `shadowRanked.status_interrupted`, `shadowRanked.failure.ended`) unless your prompt explicitly asks for them.

---

## 2. Shipped Target Locales

Confirm your assigned locale against `core/src/main/kotlin/inego/zungjunggame/i18n/AppLocale.kt`:

| Language | `AppLocale.tag` | Target Bundle File | Native Endonym |
|---|---|---|---|
| Czech | `cs` | `assets/i18n/ui_cs.properties` | Čeština |
| German | `de` | `assets/i18n/ui_de.properties` | Deutsch |
| Greek | `el` | `assets/i18n/ui_el.properties` | Ελληνικά |
| Spanish | `es` | `assets/i18n/ui_es.properties` | Español |
| Finnish | `fi` | `assets/i18n/ui_fi.properties` | Suomi |
| French | `fr` | `assets/i18n/ui_fr.properties` | Français |
| Hungarian | `hu` | `assets/i18n/ui_hu.properties` | Magyar |
| Italian | `it` | `assets/i18n/ui_it.properties` | Italiano |
| Japanese | `ja` | `assets/i18n/ui_ja.properties` | 日本語 |
| Dutch | `nl` | `assets/i18n/ui_nl.properties` | Nederlands |
| Polish | `pl` | `assets/i18n/ui_pl.properties` | Polski |
| Portuguese | `pt` | `assets/i18n/ui_pt.properties` | Português |
| Russian | `ru` | `assets/i18n/ui_ru.properties` | Русский |
| Serbian | `sr` | `assets/i18n/ui_sr.properties` | Srpski |
| Turkish | `tr` | `assets/i18n/ui_tr.properties` | Türkçe |
| Ukrainian | `uk` | `assets/i18n/ui_uk.properties` | Українська |
| Traditional Chinese (HK) | `zh-HK` | `assets/i18n/ui_zh.properties` | 繁體中文（香港） |

*(Note: `zh-HK` uses `ui_zh.properties` and must use Traditional Chinese / Hong Kong mahjong terminology, not Simplified Chinese.)*

---

## 3. Terminology & Style Guidelines

### Read your target bundle first
Before translating, inspect your assigned `assets/i18n/ui_<lang>.properties` (and for Russian, also read `docs/russian-terminology.md`) so every term matches the app's existing voice and vocabulary:

1. **Direct anchor keys already rendered beside Pattern Practice:**
   - **Main menu rows:** `menu.play_against_bots`, `menu.tutorial`, `menu.new_game`, `menu.score_table`, `menu.exit_to_main_menu`.
     - Note English capitalization: `menu.pattern_practice=Pattern practice` uses sentence case (matching `menu.new_game=New game`, `menu.score_table=Score table`), while `practice.title=Pattern Practice` is a modal title (matching `setup.title=New Game`). Follow your target language's established capitalization convention in `menu.*` vs `setup.title`.
   - **Setup controls:** `setup.start`, `setup.cancel`, `setup.fast_bots`, `sheet.title`, `sheet.total` (`Target total`), `sheet.clear`.
     - `practice.start` and `practice.cancel` should match `setup.start` and `setup.cancel` in your target bundle.
   - **Hint & hand actions:** `hint.label`, `hand.next`, `hand.new_game`, `handsTable.patterns`.
2. **Critical disambiguations (do not mistranslate):**
   - **`draw` / `Hand drawn` (`practice.error.draw`, `practice.result.draw`):** here **always** means an **exhaustive / tied draw** when the wall runs out with no winner — match `hand.draw` / `handsTable.draw` in your target bundle, **NEVER** drawing a tile from the wall (`sheet.draw` / `study.*`).
   - **`New Deal` (`practice.new_deal`):** deals a brand-new generated practice hand (fresh wall and seed) for the same target pattern combo. Use natural mahjong/table-game phrasing (e.g. a fresh deal / new hand), distinct from `menu.new_game` if appropriate in your language.
   - **`Target` (`practice.selected`, `practice.error.*`, `practice.result.goal_broken`):** the scoring pattern(s) the player selected to achieve in this practice exercise (match `sheet.total` = "Target total").
   - **`Exercise` (`practice.result.solved=Exercise complete!`):** a single Pattern Practice drill/hand.
   - **`Wrong win` (`practice.result.wrong_win`):** the player won the hand (Hu), but their winning hand did not contain all required target patterns.
   - **`Target broken` (`practice.result.goal_broken`):** the player made an irreversible move (for example, opening their hand when Concealed Hand is required, or exposing an off-suit meld for Pure One-Suit) that makes the target pattern impossible to achieve.
   - **`passed up a winning move` (`practice.error.missed_target_win`):** the player declined/skipped a legal winning action (Hu) that would have satisfied the target patterns.

---

## 4. UI Layout & Runtime Composition Constraints

Keep translations concise — most active strings sit inside tight horizontal bars or fixed-height buttons on both desktop and mobile:

1. **Difficulty segmented bar (`practice.difficulty.easy|medium|hard|expert`):**
   - Rendered in a single horizontal segmented control in `PracticeSetupOverlay.kt`, sharing the footer row with `setup.fast_bots`, `practice.cancel`, and `practice.start`.
   - For the currently selected segment, Kotlin appends the live-tile range in code: `"$text · 46–58"`, `"$text · 32–45"`, `"$text · 18–31"`, `"$text · 6–17"` (`PracticeSetupState.kt`).
   - **Keep all four difficulty labels to 1 short word** (no trailing punctuation or numbers).
2. **Shared button widths (`practice.start`, `practice.new_deal`, `practice.generating`, `practice.change_patterns`):**
   - In `PracticeSetupOverlay`, the Start button toggles to `practice.generating` while the model is generating a deal (button width is `maxOf(start, generating)`).
   - In the slim draggable in-hand HUD (`PracticeHudOverlay`) and hand-end `ScoreBreakdownOverlay` chips, `practice.new_deal` likewise toggles to `practice.generating`, sitting directly beside `practice.change_patterns`.
   - Keep `New Deal`, `Generating…`, and `Change patterns` short so the floating HUD bar stays compact and never clips or crowds the board.
3. **Counters (`practice.counters=Moves {0} · Errors {1}`):**
   - Rendered inline inside the compact HUD bar (which reserves width using `L10n.format("practice.counters", 999, 999)`) and under the verdict heading in `ScoreBreakdownOverlay`.
   - `{0}` = player moves taken (integer), `{1}` = errors made (integer). Keep short.
4. **Error strip (`practice.error.*`):**
   - Rendered in a slim warning strip attached directly below the HUD bar while playing. Keep to one short, clear sentence.
5. **End-of-hand verdict & target list (`practice.result.*`, `practice.selected`):**
   - `practice.result.*` is the top verdict headline in `ScoreBreakdownOverlay` (keep to 2–3 words).
   - `practice.selected` (`Target patterns`) is the section header above the required-pattern checklist in `ScoreBreakdownOverlay`.

---

## 5. Technical & Formatting Rules

1. **Encoding:** Save `assets/i18n/ui_<lang>.properties` as **UTF-8 without BOM** (matching existing bundle files).
   - *Windows warning:* Do not use default-codepage PowerShell redirection (`>` / `Set-Content` without UTF-8). Use `edit_file` or explicit UTF-8 without BOM file I/O.
2. **Placeholders:** Preserve `{0}` and `{1}` on `practice.counters`. Do not add, drop, or renumber placeholders.
3. **Apostrophes in formatted templates (`I18NBundle` / `MessageFormat`):**
   - For **any key containing `{0}` or `{1}`** (`practice.counters`), Java `MessageFormat` treats straight ASCII `'` as a quoting escape character (a single `'` silently vanishes and can swallow `{0}`).
   - Always use the typographic right single quotation mark **`’` (U+2019)** instead of straight ASCII `'` in templates with placeholders (e.g. French `d’`, Italian `l’`).
4. **Punctuation & bitmap font safety:**
   - Keep the ellipsis `…` (U+2026) in `practice.generating` (matching `menu.logging_in`, `alias.saving`).
   - Keep the middle dot ` · ` (U+00B7) in `practice.counters` (matching `ui.properties` style).
   - Use only characters already supported by your locale's font atlas (standard characters already present in your `ui_<lang>.properties`) — never add emoji or decorative symbols (`✓`, `✗`, `⚠`, etc.).
5. **Java `.properties` sanity:**
   - No blank values, no value equal to its own key name, and no duplicate keys.
   - Match the exact key names and key order from `assets/i18n/ui.properties`.

---

## 6. Complete Key Reference (24 Keys)

Copy key names verbatim from `assets/i18n/ui.properties`.

### Main Menu Entry (1 key — place directly after `menu.tutorial`)

| Key | English Source | Context / Notes |
|---|---|---|
| `menu.pattern_practice` | `Pattern practice` | Main menu button (sentence case, beside `menu.tutorial`) |

### Setup Modal & Difficulty (6 keys)

| Key | English Source | Context / Notes |
|---|---|---|
| `practice.title` | `Pattern Practice` | Setup card title (also fallback verdict title) |
| `practice.selected` | `Target patterns` | Target checklist section header in `ScoreBreakdownOverlay` |
| `practice.difficulty.easy` | `Easy` | Segmented button; code appends ` · 46–58` when selected — 1 short word |
| `practice.difficulty.medium` | `Medium` | Segmented button; code appends ` · 32–45` when selected — 1 short word |
| `practice.difficulty.hard` | `Hard` | Segmented button; code appends ` · 18–31` when selected — 1 short word |
| `practice.difficulty.expert` | `Expert` | Segmented button; code appends ` · 6–17` when selected — 1 short word |

### Controls, HUD & Counters (7 keys)

| Key | English Source | Context / Notes |
|---|---|---|
| `practice.start` | `Start` | Setup primary action; match `setup.start` |
| `practice.cancel` | `Cancel` | Setup cancel button; match `setup.cancel` |
| `practice.generating` | `Generating…` | Busy label on Start & New Deal buttons; keep U+2026 `…` and stay short |
| `practice.hint` | `Hint` | Practice hint label; match `hint.label` (normal case) |
| `practice.new_deal` | `New Deal` | HUD & hand-end chip: generate a fresh deal for the same target combo |
| `practice.change_patterns` | `Change patterns` | HUD & hand-end chip: reopen Pattern Practice setup to pick new targets |
| `practice.counters` | `Moves {0} · Errors {1}` | `{0}` = moves, `{1}` = errors; compact HUD & hand-end counter line |

### In-Hand Error Strip Messages (5 keys)

| Key | English Source | Context / Notes |
|---|---|---|
| `practice.error.goal_invariant_broken` | `That move breaks the target pattern.` | Player made a move that makes a target pattern impossible |
| `practice.error.missed_target_win` | `You passed up a winning move.` | Player skipped a legal Hu that satisfied the target patterns |
| `practice.error.wrong_win` | `That win missed the target patterns.` | Player declared Hu, but the hand lacked required target patterns |
| `practice.error.opponent_win` | `An opponent won the hand.` | An opponent declared Hu before the player completed the exercise |
| `practice.error.draw` | `The hand ended without a win.` | Exhaustive draw (wall ran out, no winner — NOT drawing a tile) |

### Hand-End Verdict Headings (5 keys)

| Key | English Source | Context / Notes |
|---|---|---|
| `practice.result.solved` | `Exercise complete!` | Player won with all required target patterns satisfied |
| `practice.result.wrong_win` | `Wrong win` | Player won, but missed required target patterns |
| `practice.result.opponent_win` | `Opponent won` | An opponent won the hand |
| `practice.result.draw` | `Hand drawn` | Exhaustive/tied draw (wall ran out — NOT drawing a tile) |
| `practice.result.goal_broken` | `Target broken` | Exercise failed because a move broke the target pattern |

---

## 7. Verification & Reporting

### Optional quick check
If you run Gradle locally, `:core:test --tests "*BundleCoverageTest*"` checks that your bundle parses cleanly with no blank or key-echoing values (leaving `untranslated-keys.txt` untouched until the coordinator's final cleanup pass).

### Final reply checklist
In your final reply, report:
1. Target file modified (`assets/i18n/ui_<lang>.properties`) and confirmation that all **24** keys (`menu.pattern_practice` + 23 `practice.*`) were added in the expected sections.
2. Key terminology choices made to match the existing bundle (especially for `Pattern practice`, `New Deal`, `Hand drawn`, `Moves / Errors`, `Wrong win`, and `Target broken`).
