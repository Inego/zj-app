# V3-XL Gen 210 Model Outputs (`v3.2`)

Reference for the neural heads bundled in `onnx-models/v3-xl-coach-fp16w.onnx` (`zj.policy_schema = "v3.2"`, `zj.feature_schema = 3`, 19 outputs, 8.43 MB with FP16 weights, 1.98 ms single-thread CPU with FP32 compute). Bot turns request only `policy_logits`. Hint/Coach turns request all 19 outputs in a single forward pass.

The backbone and all 19 heads are **exact `S3 × Z2 × S4 × S3` symmetry-equivariant** (identical across suits, rank-mirror `1..9 ↔ 9..1`, non-seat winds, and dragons) and trained on 136-channel Schema 3 features (meld-aware, center-anchored open chows, river temporal dynamics).

## Available Outputs (`NnCoachEvaluation`)

Action axis `76` = discards `0..33`, self-kongs `34..67`, `Pass (68)`, `Keep (69)`, `Hu (70)`, `Pung (71)`, `Kong (72)`, `Chow×3 (73..75)`.  
Relative opponent axis `3` = `[Right (+1), Opposite (+2), Left (+3)]` (reordered via `zj.opp_seats`).  
Combo vocabulary `161` = 160 canonical Zung Jung winning pattern combinations with exact point totals + `Other (160)` (stored in ONNX metadata `zj.self_combos`).

### 1. Policy & State Value
| Output | Shape | Meaning | Used in T1 today? |
|---|---:|---|---|
| `policy_logits` | `[76]` | Move ranking across all legal discards, kongs, and claims. | Yes (recommended move & close-alt filter) |
| `value_logits` | `[53]` | Categorical distribution over `VALUE_CENTERS` (`-1440..+1440`) for current state `V(s)`. | No (withheld: self-play bias vs. mixed opponents) |

### 2. Counterfactual Action-Value (`Q(s, a)`)
| Output | Shape | Meaning | Used in T1 today? |
|---|---:|---|---|
| `q_value` | `[76]` | Policy-anchored expected return per legal action (scaled by `zj.q_point_scale = 25` pts). | Yes (option grading, hover comparisons) |
| `q_outcomes_logits` | `[76, 3]` | Action-conditioned `P(win)`, `P(draw)`, `P(large_loss < -25)` (channel order in `zj.q_outcomes`). | Yes (win-rate & large-loss deltas) |
| `q_combo_delta` | `[76, 161]` | Per-action shift in probability of finishing with each canonical winning combo. | **Unused** (great for explaining *how* a move shifts long-term pattern prospects) |
| `q_combo_cond_logits` | `[76, 161]` | Action-conditioned winning-combo distribution given you win. | **Unused** (pairs with `q_combo_delta`) |

### 3. Discard Danger & Zung Jung 25-Pt Cap Liability
| Output | Shape | Meaning | Used in T1 today? |
|---|---:|---|---|
| `deal_in_logits` | `[34]` | Immediate deal-in probability per legal discard → tiers `Safe (<1%)`, `Low (1–5%)`, `Caution (5–10%)`, `High (≥10%)`. | Yes (risk labels & amber/red option bars) |
| `deal_in_over_25_logits` | `[34]` | Probability that an immediate deal-in is a `>25 pt` hand. | Yes (feeds `severe` set) |
| `deal_in_payment_pred` | `[34]` | Expected discarder payment on deal-in (`h` if `h ≤ 25`, else `3h − 50`). | No |
| `deal_in_extra_liability_pred` | `[34]` | Expected extra discarder liability above the 25-pt non-discarder cap (`max(0, 3(h − 25))`). | Yes (feeds `severe` set) |

### 4. Opponent Hand Reading
| Output | Shape | Meaning | Used in T1 today? |
|---|---:|---|---|
| `opp_wait_logits` | `[3, 34]` | Per-opponent, per-tile wait probability — identifies *which* seat wants a dangerous tile. | Yes ("Right/Opposite/Left may want this") |
| `opp_combo_cond_logits` | `[3, 161]` | Per-opponent winning-combo distribution given any win. | Decoded for analysis |
| `opp_win_logit` | `[3]` | Per-opponent relative win likelihood (use qualitatively, not raw `%`). | Decoded (`opponentThreats`), unused in T1 |
| `opp_tenpai_logits` | `[3]` | Per-opponent readiness probability (use as relative indicator only, not raw `%`). | Decoded (`readiness`), unused in T1 |
| `opp_owner_logits` | `[34, 4]` | Distribution of unseen copies across `{Right, Opposite, Left, Wall}`. Wall includes the dead wall. | `expectedWinningInWall` sums unseen winning copies weighted by their wall shares. The coach shows the comparison when more unseen copies yield a lower displayed wall estimate and a lower win forecast. |
| `opponent_over_25_logits` | `[3]` | Per-opponent probability of a `>25 pt` wait on a legal discard. | Unused (mixed-opponent precision is low) |
| `opp_over_25_any_logits` | `[3]` | Per-opponent probability of any `>25 pt` wait. | Unused (same caveat) |

### 5. Self Pattern Prospects
| Output | Shape | Meaning | Used in T1 today? |
|---|---:|---|---|
| `self_combo_cond_logits` | `[161]` | Conditional distribution over canonical winning combos given you win. | Yes (2+ shanten goal & broken-pattern hints) |
| `self_win_logit` | `[1]` | Unconditional win probability for the acting seat. | Yes (combines with `self_combo_cond_logits`) |

## Desktop Coach diagnostics

Desktop logs neural HINT requests by default. Disable with `--no-coach-log`
or `-PcoachLog=false` on `:lwjgl3:run`. In `zj-desktop.log`, search for
`[ZjCoach] HINT`. Each accepted hint produces one report with the player's
tiles, public melds, hand number, wall count, rules and recommended move.
The log uses the same summary, grades and hover text as the table, with tile
sprites written in compact notation. It omits raw network arrays.

- The goal uses the recommendation's leading named combination from the
  action forecast when available. A legal win uses its exact score. For
  pattern comparisons, the summary multiplies the action's win probability by
  the combination's share among wins. When an alternative lowers the chance
  of its leading combination by at least 3 percentage points, the forecast
  row shows the relative decrease from the recommendation for that same combination.
- Legal moves appear in policy order. `policyVsBest` compares each move's
  policy weight to the best move's weight (100%). Negative `deltaPtsVsRec`
  means a lower estimated return than the recommendation, in points.
  Fallback hints omit neural estimates.
- `shanten`, `improvingUnseen` and scored waits come from the rules. Unseen
  copies can be in other hands. `win`, `draw`, `largeLoss`, `dealIn` and
  opponent waits (Right/Opposite/Left) are estimates. Missing heads are omitted.
- Discard warnings use tile-specific wait estimates to identify a seat. With
  three or four exposed melds, the rules enumerate possible wins from the
  acting player's visible information. The warning can show a score if every
  legal completion scores the same, and link the patterns if every completion
  has the same scoring combination. Opponent-wide combo predictions do not
  explain individual discards.
- When the recommendation gives up a live ready hand, each ready alternative
  gets a reason. `MissingOutcomes` means a forecast was unavailable.
  `WinDropBelowThreshold` means staying ready adds less than 3 percentage
  points to the win chance. Otherwise the Coach checks for `ImmediateDanger`
  (deal-in risk of at least 5% that drops by at least 3 points), then
  `LargeLoss` (large-loss risk drops by at least 2 points). If neither holds,
  it records `NoClearRiskReduction`. Every ready alternative must qualify
  for a defensive reason before the recommendation calls the move a fold.
- `combosGivenWin` lists the four leading scoring combinations **among wins**
  for each move. `knownOver25GivenWin` sums all combinations scoring above
  25 points, leaving the unpriced Other category out of that sum. These
  forecasts can suggest a tradeoff but cannot prove the policy's motive.

## Guardrails When Enhancing T1

- Keep the explanation in plain English. Give the leading named combination,
  its score, and its estimated chance when a summary mentions readiness.
- Use deterministic rules (`StudyPreview`, `DiscardWaits`, `ScoringDetail`)
  for exact shanten, waits, unseen counts, and completed-hand scores.
  Compare predicted scoring combinations using the per-action neural heads.
- **Public UI term:** Always use **"Patternless Hand"** / **"patternless hands"**.

## Code Pointers

- ONNX decoding & metadata: `core/src/main/kotlin/inego/zungjunggame/engines/nn/NnInference.kt`
- Schema 3 feature encoder: `core/src/main/kotlin/inego/zungjunggame/engines/nn/V3PolicyFeatures.kt`
- Audited presentation model: `core/src/main/kotlin/inego/zungjunggame/render/hint/CoachState.kt`
- T1 summary bar & option grading: `core/src/main/kotlin/inego/zungjunggame/render/hint/StudyOverlay.kt`
