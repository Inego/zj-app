# Task Handover: Translate Gentle Hint Summary (`study.*`)

> **Audience:** Individual translation subagents, each assigned **one** target locale.
> **Scope:** Translate all **96** `study.*` keys from the English source bundle into a single target `assets/i18n/ui_<lang>.properties` file.

---

## 1. Objective & Boundaries

### What you own
- Add localized translations for all **96** `study.*` keys (listed in [Section 6](#6-complete-key-reference-96-keys) and sourced from `assets/i18n/ui.properties` lines 910–1006) at the end of your assigned target file: `assets/i18n/ui_<lang>.properties`.

### What you MUST NOT touch
- **Do not edit `assets/i18n/ui.properties`** — English is the sole authoritative source of truth.
- **Do not edit any other locale's `ui_*.properties` file.**
- **Do not edit Kotlin code** (including `StudyOverlay.kt`), `assets/reference/**`, or generated `lang/*.zip` packs.
- **Do not edit `assets/i18n/untranslated-keys.txt`** unless your task prompt explicitly states that you are performing the final cleanup pass after all 17 non-English locales have been translated.
  - *Why:* the coordinator owns the final cleanup pass once all 17 locales declare the `study.*` keys.
- **Do not translate the 4 unrelated pre-existing keys** in `untranslated-keys.txt` (`turn.preparing`, `setup.bots.neural`, `shadowRanked.status_interrupted`, `shadowRanked.failure.ended`) unless your prompt explicitly asks for them.

---

## 2. Shipped Target Locales

Confirm your assigned locale against this registry (`core/src/main/kotlin/inego/zungjunggame/i18n/AppLocale.kt`):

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
Before translating, inspect your assigned `assets/i18n/ui_<lang>.properties` (and for Russian, also read `docs/russian-terminology.md`) to extract and match the exact vocabulary already established in the app:

1. **Reused keys already rendered beside `study.*`:**
   - **Relative seats:** `seat.right`, `seat.opposite`, `seat.left` — interpolated directly into `{0}` of opponent-threat strings.
   - **Claims:** `claim.pass`, `claim.keep`, `claim.hu`, `claim.chow`, `claim.pung`, `claim.kong`, `claim.promote_kong`, `claim.declare_concealed_kong`.
   - **Scoring patterns:** `pattern-*` and `reference.page.scoring-chicken-hand.title` (rendered as clickable inline links right after prefixes like `— aiming for` or `{0} may want this for`).
2. **Mahjong terms of art (check `tutorial.*` and `claim.*` in your target bundle):**
   - `triplet`, `sequence`, `pair`, `set` (a sequence, triplet, or kong), `concealed hand` (no open claims), `open hand` (has open claims), `claim`, `discard`, `tile`, `wait` (winning tile you are waiting for), `ready` (tenpai — one tile away from winning), `step` (shanten distance from ready).
   - **`draw` / `draws` here ALWAYS means drawing a tile from the wall** (improving draws / tile acceptance), **NEVER** a tied/exhaustive-draw hand (`handsTable.draw` / `hand.draw`).
   - **`fold`** means giving up your own winning attempt to play safely / defensively against an opponent.
   - **`unseen`** means copies of winning tiles not yet visible in discards, melds, or your own hand (still available to draw or be discarded).
   - **`pts` / `pt`** means Zung Jung scoring points (match how points are abbreviated or written in your target bundle).
   - Keep `Kong` / `Pung` / `Chow` / `Hu` consistent with `claim.*` in your target bundle — never substitute unrelated card-game terms (poker, four-of-a-kind, etc.).
3. **UI layout constraint — keep copy concise:**
   - The Gentle Hint Summary is drawn in a compact floating bar over the mahjong board (`maxCardW = min(94% of board width, 640px)`), often sharing a single horizontal line with tile sprites and clickable pattern names. Long strings are scaled down to fit and become harder to read on mobile. Aim for roughly the same length (or shorter) as the English text.

---

## 4. Runtime Composition & Grammar Pitfalls

`StudyOverlay.kt` (`core/src/main/kotlin/inego/zungjunggame/render/hint/StudyOverlay.kt`) composes rows dynamically from text fragments, inline tile sprites, and clickable pattern links. **Read these rules carefully so your translations compose grammatically at runtime:**

### A. Leading em-dash (`— `)
- Keys whose English value **starts with `— `** are passed directly into `inlineRow` / `inlineTiles` as the separator after the action heading (e.g. `Discard [3m] — Stay ready for [4m][7m] (6 unseen)`). **Keep the leading `— `** on those keys.
- Keys whose English value **does NOT start with `— `** have `— ` or ` · ` prepended by code (e.g. `"— $title"`, `"— $shape · $base"`, `"— $reason"`). **Do NOT add `— `** to those keys.

### B. Inline tiles and clickable pattern links immediately follow certain keys
These keys end immediately before one or more tile sprites `[tiles]` or clickable pattern link(s) `[Pattern + Pattern]`. Structure the phrasing so the trailing tiles/patterns fit naturally at the **end** of the phrase:

| Pattern in `StudyOverlay.kt` | Example rendered row (English) |
|---|---|
| `head` + `study.ready_alt.stay_ready_for` + `[tiles]` + `study.ready_alt.unseen` | `Discard [3m] — Stay ready for [4m][7m] (6 unseen)` |
| `study.sacrifice.opponent_waiting` + `[tile]` + `(` + `study.sacrifice.about_chance` + `)` | `Right may be waiting for [5p] (about 18%)` |
| `head` + `study.rec.ready_for` + `[tiles]` | `Discard [2s] — ready for [5s][8s]` |
| `head` + `study.rec.aiming_for` + `[Links]` + `([pts] · [chance])` | `Discard [1m] — aiming for All Sequences + No Terminals (10 pts · 24% chance)` |
| `study.rec.danger_*` + `study.threat.may_want_for` + `[Links]` + `([pts])` | `High risk: Left may want this for Pure One-Suit (80 pts)` |
| `head` + `study.hover.may_want_for` + `[Links]` + `([pts])` | `Discard [9p] · High risk — Left may want this for Pure One-Suit (80 pts)` |
| `head` + `study.hover.gives_up_winning_on` + `[tiles]` | `Discard [4m] — gives up winning on [2m][5m]` |
| `head` + `study.hover.loses_draw_one` / `_many` + `[tiles]` + `study.hover.goal_*` | `Discard [6p] — loses draws [5p][7p] to become ready` |
| `head` + `study.hover.breaks_tiles` + `[tiles]` + `·` + `study.hover.pace_*` | `Discard [4s] — breaks [4s][5s] · fewer draws to build sets` |
| `head` + `study.hover.riskier_aim_for` + `[Links]` + `([pts])` | `Discard [7m] — riskier: Opposite may aim for All Triplets (30 pts)` |
| `head` + `study.hover.slightly_riskier_want_for` + `[Links]` + `([pts])` | `Discard [8s] — slightly riskier: Right may want this for Mixed One-Suit (40 pts)` |

### C. Nested placeholder values (what `{0}` and `{1}` actually receive)
- **`{0}` = seat name (`seat.right` / `seat.opposite` / `seat.left`):**
  - Always inserted in the **nominative** form from your target bundle (e.g. `Right`, `Opposite`, `Left`).
  - In inflected languages (Slavic, German, Finnish, Hungarian, Greek, etc.), phrase keys like `study.hover.riskier_against` (`— riskier against {0}`) and `study.hover.slightly_riskier_against` (`— slightly riskier against {0}`) so that a **nominative** `{0}` is grammatical (for example, using a colon or a construction where `{0}` is the subject, e.g. `"— riskier: {0} may punish"` or `"— riskier ({0})"` if a direct preposition would require an oblique case).
- **`study.forecast.chance={0} chance`:**
  - Used in **two** places:
    1. With a bare percentage (`{0}` = `"24%"` or `"<1%"`), e.g. `24% chance`.
    2. With `study.sacrifice.about_chance` (`{0}` = `"about 4%"`), e.g. `about 4% chance`.
  - Ensure your translations of `study.forecast.chance` and `study.sacrifice.about_chance` read naturally together!
- **`study.pts_one` / `study.pts_many` fed into `{0}`:**
  - Used standalone in `(5 pts · …)` and also passed as `{0}` into `study.hover.takes_pts_now` (`— takes {0} now, passing aims higher`) and `study.hover.lower_scoring_waits` (`— lower-scoring waits (up to {0})`).
- **`study.steps_one` / `study.steps_many` fed into `{0}`:**
  - Passed as `{0}` into `study.sacrifice.steps_from_ready` (`You’ll be {0} from ready.`), `study.hover.farther_from_ready` (`{0} farther from ready`), and `study.readiness.from_ready` (`{0} from ready`).
- **`study.hover.goal_become_ready` / `study.hover.goal_build_sets` fed into `{0}`:**
  - Passed as `{0}` into `study.hover.pace_far_fewer`, `study.hover.pace_fewer`, and `study.hover.pace_slightly_fewer`, AND also placed directly after `[tiles]` in `study.hover.loses_draw_*`.
- **Two-form pluralization (`_one` / `_many`):**
  - The code branches strictly on `n == 1` (`_one`) vs `n != 1` (`_many`, which can be `0`, `2`, `3`, `4`, `5`, `21`, etc.).
  - For languages with 3+ plural categories (e.g. Russian, Ukrainian, Polish, Czech, Serbian), use an abbreviated unit (like `очк.` / `б.`) or a concise phrasing that stays natural across all non-1 counts, following the convention already used by `shadowRanked.players_many` / `presence.rounds_two` in your target bundle.
  - Note that `study.hover.loses_draw_one` vs `study.hover.loses_draw_many` does **not** take a `{0}` number — it precedes 1 tile sprite (`_one`) or 2–3 tile sprites (`_many`).

---

## 5. Technical & Formatting Rules

1. **Encoding:** Save `assets/i18n/ui_<lang>.properties` as **UTF-8 without BOM** (matching existing bundle files).
   - *Windows warning:* Do not use default-codepage PowerShell redirection (`>` / `Set-Content` without UTF-8) or CMD echo. Use `edit_file` or explicit UTF-8 without BOM file I/O.
2. **Placeholders:** Keep the exact placeholder set (`{0}`, `{1}`) from the English key. Do not drop, add, or renumber placeholders.
3. **Apostrophes in formatted templates (`I18NBundle` / `MessageFormat`):**
   - For **any key containing `{0}` or `{1}`** (formatted via `L10n.format`), Java `MessageFormat` treats a straight ASCII apostrophe `'` as a quoting escape character — a single `'` will silently disappear and can swallow `{0}`!
   - Always use the typographic right single quotation mark **`’` (U+2019)** (e.g. French `l’`, `d’`, Italian `l’`, English `You’ll`) instead of straight ASCII `'` in templates with placeholders.
4. **Java `.properties` syntax:**
   - Leading spaces after `=` are stripped by `java.util.Properties`; none of the `study.*` values rely on leading spaces.
   - No blank values, no value equal to its own key name, and no duplicate keys.
   - Preserve the section header `# Gentle Hint Summary (StudyOverlay)` and the exact key order from `assets/i18n/ui.properties`.

---

## 6. Complete Key Reference (96 Keys)

Copy the key names verbatim from `assets/i18n/ui.properties` (lines 910–1006).

### Actions, Danger Tiers, and Units (11 keys)

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.action.discard` | `Discard` | Action heading before `[tile]` |
| `study.action.promote_kong` | `Add kong` | Short heading for promoted kong (adding 4th tile to an open pung) before `[tiles]` |
| `study.action.concealed_kong` | `Concealed kong` | Short heading for concealed kong before `[tiles]` |
| `study.danger.safe` | `Safe` | Danger tier tag after `·` on a discard heading |
| `study.danger.low` | `Low risk` | Danger tier tag after `·` |
| `study.danger.caution` | `Caution` | Danger tier tag after `·` |
| `study.danger.high` | `High risk` | Danger tier tag after `·` |
| `study.pts_one` | `1 pt` | Singular point label; also fed into `{0}` of `takes_pts_now` & `lower_scoring_waits` |
| `study.pts_many` | `{0} pts` | `{0}` = integer points (`!= 1`); also fed into `takes_pts_now` & `lower_scoring_waits` |
| `study.steps_one` | `1 step` | Shanten = 1; fed into `steps_from_ready`, `farther_from_ready`, `from_ready` |
| `study.steps_many` | `{0} steps` | `{0}` = shanten distance (`!= 1`); fed into the same 3 keys |

### Broken-Shape Explanations (4 keys)
*Inserted after `— ` and before ` · <base/pace>` (no leading `— `).*

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.broken.triplet` | `breaks a triplet` | Discarding from a 3-of-a-kind |
| `study.broken.sequence` | `breaks a sequence` | Discarding from a 3-tile straight |
| `study.broken.pair` | `breaks a pair` | Discarding from one of multiple pairs |
| `study.broken.only_pair` | `breaks your only pair` | Discarding from the hand's sole pair |

### Forecast Rows (5 keys)

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.forecast.unavailable` | `Winning pattern and odds unavailable` | Standalone row when no scoring forecast exists |
| `study.forecast.chance_unavailable` | `chance unavailable` | Inside `(<pts> · <chance>)` |
| `study.forecast.chance` | `{0} chance` | `{0}` = pct (`"24%"`) **or** `study.sacrifice.about_chance` (`"about 4%"`) |
| `study.forecast.likeliest_win` | `Likeliest win` | Row title before `· [Pattern links] (<pts> · <chance>)` |
| `study.forecast.chance_lower` | `{0} chance ({1} lower)` | `{0}` = alt win chance pct, `{1}` = relative drop pct |

### Ready-Hand Alternatives (6 keys)
*Shown when hovering a move that keeps a ready (tenpai) hand while the recommendation gives it up.*

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.ready_alt.stay_ready_for` | `— Stay ready for` | Keep leading `— `; followed immediately by `[waiting tile sprites]` |
| `study.ready_alt.unseen` | `({0} unseen)` | `{0}` = unseen winning tile count; placed right after `[waiting tile sprites]` |
| `study.ready_alt.immediate_danger` | `An opponent may win on your discard` | Standalone explanation row |
| `study.ready_alt.large_loss` | `A big loss is more likely` | Standalone explanation row |
| `study.ready_alt.better_chance_pct` | `Better chance to win ({0})` | `{0}` = win pct (`"42%"`); standalone explanation row |
| `study.ready_alt.better_chance` | `Better chance to win` | Fallback when win pct is unavailable |

### Giving Up a Ready Hand (12 keys)
*Shown when the recommendation sacrifices or folds a ready (tenpai) hand.*

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.sacrifice.less_likely_higher_avg` | `Winning is less likely, but your average score may be higher.` | Standalone detail row |
| `study.sacrifice.long_shot` | `Long shot` | Row title (<5% chance) before `· [Pattern links] (<pts> · <about pct> chance)` |
| `study.sacrifice.possible_win` | `Possible win` | Row title (≥5% chance) before `· [Pattern links]` |
| `study.sacrifice.about_chance` | `about {0}` | `{0}` = pct (`"4%"`); used inside `study.forecast.chance` and inside `(<estimate>)` |
| `study.sacrifice.aim_higher` | `— Give up a ready hand to aim higher` | Keep leading `— `; follows action heading |
| `study.sacrifice.gives_up` | `Gives up a ready hand` | Code prepends `— `; neutral sacrifice title |
| `study.sacrifice.steps_from_ready` | `You’ll be {0} from ready.` | `{0}` = `study.steps_one` / `study.steps_many`; note typographic `’` |
| `study.sacrifice.fold_big_loss` | `Fold your ready hand to avoid a big loss` | Code prepends `— ` |
| `study.sacrifice.fold_big_loss_detail` | `Staying ready makes a big loss more likely.` | Standalone explanation row |
| `study.sacrifice.fold_safety` | `Fold your ready hand for safety` | Code prepends `— ` |
| `study.sacrifice.fold_safety_detail` | `Staying ready risks giving an opponent the win.` | Standalone explanation row |
| `study.sacrifice.opponent_waiting` | `{0} may be waiting for` | `{0}` = seat name (nominative); followed by `[tile sprite] (<about pct>)` |

### Recommendation Summary & Threat Warnings (12 keys)

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.rec.ready_for` | `— ready for` | Keep leading `— `; followed immediately by `[waiting tile sprites]` |
| `study.rec.aiming_for` | `— aiming for` | Keep leading `— `; followed immediately by `[Pattern links]` |
| `study.rec.ready_no_scoring_waits` | `— Ready shape · no scoring waits` | Keep leading `— `; ready shape with 0 legal scoring waits (e.g. patternless disallowed) |
| `study.rec.ready_winning_tiles_one` | `ready · 1 winning tile` | Code prepends `— `; `n == 1` |
| `study.rec.ready_winning_tiles_many` | `ready · {0} winning tiles` | Code prepends `— `; `{0}` = integer unseen winning tiles (`!= 1`) |
| `study.rec.keeps_flexible` | `keeps your hand flexible` | Code prepends `— `; shown when passing a claim is recommended |
| `study.rec.recommended` | `recommended` | Code prepends `— `; generic fallback |
| `study.rec.danger_high` | `High risk:` | Prefix tag before `study.threat.*` on a warning row |
| `study.rec.danger_caution` | `Caution:` | Prefix tag before `study.threat.*` on a warning row |
| `study.threat.may_want_for` | `{0} may want this for` | `{0}` = seat name (nominative); followed by `[Pattern links] (<pts>)` |
| `study.threat.may_want` | `{0} may want this` | `{0}` = seat name (nominative); no known opponent pattern |
| `study.threat.opponent_may_want` | `an opponent may want this tile` | Fallback when specific seat is unknown |

### Alternative Hover Summaries (42 keys)
*Shown when hovering a non-recommended legal choice.*

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.hover.may_want_for` | `— {0} may want this for` | Keep leading `— `; `{0}` = seat name; followed by `[Pattern links] (<pts>)` |
| `study.hover.may_want` | `— {0} may want this` | Keep leading `— `; `{0}` = seat name |
| `study.hover.risky_discard` | `— risky discard` | Keep leading `— `; fallback when seat is unknown |
| `study.hover.passes_up_win` | `— passes up a win now` | Keep leading `— `; not taking an available Hu |
| `study.hover.takes_pts_now` | `— takes {0} now, passing aims higher` | Keep leading `— `; `{0}` = `study.pts_one` / `study.pts_many` |
| `study.hover.breaks_ready` | `breaks your ready hand` | Code prepends `— ` |
| `study.hover.farther_from_ready` | `{0} farther from ready` | Code prepends `— ` (or `— <broken> · `); `{0}` = `study.steps_one` / `_many` |
| `study.hover.no_scoring_waits` | `— leaves no scoring winning tiles` | Keep leading `— ` |
| `study.hover.fewer_winning_tiles_lower_score_one` | `— 1 fewer winning tile · lower score` | Keep leading `— `; `fewer == 1` |
| `study.hover.fewer_winning_tiles_lower_score_many` | `— {0} fewer winning tiles · lower score` | Keep leading `— `; `{0}` = integer (`!= 1`) |
| `study.hover.gives_up_winning_on` | `— gives up winning on` | Keep leading `— `; followed immediately by `[lost wait tile sprites]` |
| `study.hover.fewer_winning_tiles_one` | `— 1 fewer winning tile` | Keep leading `— `; `fewer == 1` |
| `study.hover.fewer_winning_tiles_many` | `— {0} fewer winning tiles` | Keep leading `— `; `{0}` = integer (`!= 1`) |
| `study.hover.lower_scoring_waits` | `— lower-scoring waits (up to {0})` | Keep leading `— `; `{0}` = `study.pts_one` / `study.pts_many` |
| `study.hover.goal_become_ready` | `to become ready` | Inserted into `pace_*` and after `[tiles]` in `loses_draw_*` |
| `study.hover.goal_build_sets` | `to build sets` | Inserted into `pace_*` and after `[tiles]` in `loses_draw_*` |
| `study.hover.pace_far_fewer` | `far fewer draws {0}` | `{0}` = `goal_become_ready` / `goal_build_sets`; code prepends `— ` or `· ` |
| `study.hover.pace_fewer` | `fewer draws {0}` | `{0}` = `goal_become_ready` / `goal_build_sets`; code prepends `— ` or `· ` |
| `study.hover.pace_slightly_fewer` | `slightly fewer draws {0}` | `{0}` = `goal_become_ready` / `goal_build_sets`; code prepends `— ` or `· ` |
| `study.hover.loses_draw_one` | `— loses draw` | Keep leading `— `; followed by 1 `[tile sprite]` + `goal_*` |
| `study.hover.loses_draw_many` | `— loses draws` | Keep leading `— `; followed by 2–3 `[tile sprites]` + `goal_*` |
| `study.hover.breaks_tiles` | `— breaks` | Keep leading `— `; followed by `[2 adjacent tile sprites]` + `· <pace>` |
| `study.hover.riskier_aim_for` | `— riskier: {0} may aim for` | Keep leading `— `; `{0}` = seat name; followed by `[Pattern links] (<pts>)` |
| `study.hover.riskier_against` | `— riskier against {0}` | Keep leading `— `; `{0}` = seat name (nominative!) |
| `study.hover.riskier_move` | `— riskier move` | Keep leading `— `; fallback when seat is unknown |
| `study.hover.slightly_riskier_want_for` | `— slightly riskier: {0} may want this for` | Keep leading `— `; `{0}` = seat name; followed by `[Pattern links] (<pts>)` |
| `study.hover.slightly_riskier_against` | `— slightly riskier against {0}` | Keep leading `— `; `{0}` = seat name (nominative!) |
| `study.hover.slightly_riskier_discard` | `— slightly riskier discard` | Keep leading `— `; fallback when seat is unknown |
| `study.hover.lower_win_chance` | `lower chance to win ({0} vs {1})` | Code prepends `— `; `{0}` = hovered choice win %, `{1}` = recommended win % |
| `study.hover.set_breaks_only_pair` | `completes a set, but breaks your only pair` | Code prepends `— `; claiming a Chow breaks your sole pair |
| `study.hover.set_gives_up_concealed` | `completes a set, but gives up a concealed hand` | Code prepends `— `; claiming opens a concealed hand |
| `study.hover.set_locks_for_less` | `completes a set, but locks your hand for less` | Code prepends `— `; claiming lowers expected score |
| `study.hover.set_fewer_maneuver` | `completes a set, but leaves fewer tiles to maneuver` | Code prepends `— `; claiming shrinks concealed hand flexibility |
| `study.hover.locks_set_no_progress` | `locks in a set without moving closer` | Code prepends `— `; hand already open, claim doesn't improve shanten |
| `study.hover.opens_hand_no_progress` | `opens your hand without moving closer` | Code prepends `— `; hand concealed, claim doesn't improve shanten |
| `study.hover.misses_useful_claim` | `misses a useful claim` | Code prepends `— `; hovering Pass when a claim is recommended |
| `study.hover.closer_lower_return` | `— closer to ready, with a lower average return` | Keep leading `— ` |
| `study.hover.more_draws_lower_scoring` | `more draws, but lower-scoring` | Code prepends `— ` |
| `study.hover.lower_scoring_hand` | `leads to a lower-scoring hand` | Code prepends `— ` |
| `study.hover.close_alternative` | `close alternative` | Code prepends `— ` |
| `study.hover.less_preferred_discard` | `less preferred discard` | Code prepends `— ` |
| `study.hover.less_preferred_option` | `less preferred option` | Code prepends `— ` |

### Readiness Labels (4 keys)
*Inserted after `— ` in the recommendation summary when no pattern goal is shown.*

| Key | English Source | Placeholders / Context |
|---|---|---|
| `study.readiness.complete_shape` | `Complete shape` | `shanten == -1` (4 sets + pair formed, not a legal win) |
| `study.readiness.ready_shape` | `Ready shape` | `shanten == 0` with no legal scoring waits |
| `study.readiness.ready` | `Ready` | `shanten == 0` (tenpai) |
| `study.readiness.from_ready` | `{0} from ready` | `{0}` = `study.steps_one` / `study.steps_many` |

---

## 7. Reporting

In your final reply, report:
1. Target file modified (`assets/i18n/ui_<lang>.properties`) and confirmation that all **96** `study.*` keys were added.
2. Key terminology choices made to match the existing bundle (especially for `ready`, `step`, `draw`, `fold`, `unseen`, and `pts`), plus any grammatical compromises used for nominative `{0}` seats or 2-form (`_one`/`_many`) plurals.
