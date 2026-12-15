# V3-Large Coach Model Outputs (`v3.2`)

Reference for the neural heads bundled in `onnx-models/v3-large-coach.onnx` (`zj.policy_schema = "v3.2"`, `zj.feature_schema = 3`, 19 outputs, ~6.16 MB, ~2.9 ms single-thread CPU). Bot turns request only `policy_logits`; Hint/Coach turns request all 19 outputs in a single forward pass.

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
| `opp_combo_cond_logits` | `[3, 161]` | Per-opponent conditional winning-combo distribution (unmasked locked-meld accurate). | Yes ("…for `<Pattern>` (`N pts`)") |
| `opp_win_logit` | `[3]` | Per-opponent relative win likelihood (use qualitatively, not raw `%`). | Decoded (`opponentThreats`), unused in T1 |
| `opp_tenpai_logits` | `[3]` | Per-opponent readiness probability (use as relative indicator only, not raw `%`). | Decoded (`readiness`), unused in T1 |
| `opp_owner_logits` | `[34, 4]` | Distribution of unseen copies across `{Right, Opposite, Left, Wall}` — estimates live wall copies. | Decoded (`wall`), unused in T1 |
| `opponent_over_25_logits` | `[3]` | Per-opponent probability of a `>25 pt` wait on a legal discard. | Unused (mixed-opponent precision is low) |
| `opp_over_25_any_logits` | `[3]` | Per-opponent probability of any `>25 pt` wait. | Unused (same caveat) |

### 5. Self Pattern Prospects
| Output | Shape | Meaning | Used in T1 today? |
|---|---:|---|---|
| `self_combo_cond_logits` | `[161]` | Conditional distribution over canonical winning combos given you win. | Yes (2+ shanten goal & broken-pattern hints) |
| `self_win_logit` | `[1]` | Unconditional win probability for the acting seat. | Yes (combines with `self_combo_cond_logits`) |

## Guardrails When Enhancing T1

- **Prefer plain-English & qualitative tiers** over raw `%` or decimal `ΔEV` numbers (models are trained on mixed/self-play pools and don't take opponent Elo as input).
- **Use deterministic rules** (`StudyPreview`, `DiscardWaits`, `ScoringDetail`) for exact shanten, waits, unseen counts, and scoring; use neural heads for hidden information and 2+ shanten prospects.
- **Public UI term:** Always use **"Patternless Hand"** / **"patternless hands"** (never `"chicken hand"`).

## Code Pointers

- ONNX decoding & metadata: `core/src/main/kotlin/inego/zungjunggame/engines/nn/NnInference.kt`
- Schema 3 feature encoder: `core/src/main/kotlin/inego/zungjunggame/engines/nn/V3PolicyFeatures.kt`
- Audited presentation model: `core/src/main/kotlin/inego/zungjunggame/render/hint/CoachState.kt`
- T1 summary bar & option grading: `core/src/main/kotlin/inego/zungjunggame/render/hint/StudyOverlay.kt`
