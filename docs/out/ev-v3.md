# EvEngine (`ev-v3`)

Experimental expected-value bot for Zung Jung. This document is self-contained:
it describes what the engine does, how it is rated, and what its implementation
must satisfy to be made faster.

| | |
|---|---|
| Source | `core/src/main/kotlin/inego/zungjunggame/engines/EvEngine.kt` |
| Harness name | `ev-v3` (aliases `ev`, `v3`, `proto`) |
| Status | Experimental. Not wired into New Game; `BotLevel` has only NOVICE, BEGINNER, STANDARD |
| Reachable from | `:core:engineBattle` (headless 2v2) only |
| Rating | **~1300** on the project scale, which is anchored at STANDARD = 1200 |
| Determinism | Fully deterministic; no RNG anywhere in the policy |

## 1. What it is

`EvEngine` is a policy, not a rules engine. It receives an already-legal
`ChoiceList` and returns the indices of its co-best choices. It never enumerates
illegal moves and never bypasses rules.

Design constraints the class documents and honours:

- **Public information only.** It reads its own hand, every player's exposed
  melds and river, the per-seat unseen tile counts, the live wall size, and seat
  winds. It never reads an opponent's concealed tiles or the hidden wall order.
- **Deterministic.** No RNG, no time-based tie-breaking. Equal scores produce a
  co-best set; the caller resolves ties canonically.
- **One valuation scale.** Hand actions and reactions are compared on the same
  expected-value scale, so a call is only taken when it beats passing after the
  best follow-up discard.

## 2. Rating and how it was measured

The project rule is: **STANDARD is canonical and fixed at 1200; every other
rating is relative to it.** `ev-v3` is therefore not calibrated to humans and
does not define its own anchor.

Measured with `:core:engineBattle`, 2v2, 4 rounds (16 hands per game), chicken
(patternless) hands always allowed, highest-scoring seat wins the game. The
20,000-game rows pool two seeds, 20261126 and 424242, at 10,000 games each:

```
./gradlew :core:engineBattle --args="standard ev 10000 4 --seed=20261126"
```

| Opponent | Games | Opponent wins | ev-v3 wins | Ties | Elo (opponent vs ev-v3) |
|---|---:|---:|---:|---:|---:|
| STANDARD | 20,000 | 7,142 (35.71%) | 12,800 (64.00%) | 58 | −101.0 (95% CI ≈ ±5) |
| BEGINNER | 20,000 | 2,244 (11.22%) | 17,724 (88.62%) | 32 | −357.9 |
| NOVICE | 20,000 | 1,025 (5.13%) | 18,956 (94.78%) | 19 | −505.3 |

Elo treats a tie as half a win, which is why the score used for the conversion
is slightly above the raw win rate.

With STANDARD fixed at 1200, this gives `ev-v3 = 1200 + 101 ≈ 1301`, so the
label **~1300** is a direct consequence of the canonical anchor. BEGINNER and
NOVICE derive to ~943 and ~796 on the same scale.

Caveats that belong with the number:

- The gap was measured in this one format. Elo transitivity across formats
  (1v1, different rulesets, human play) is approximate.
- Collapsing 2v2 "highest seat wins" into an Elo score treats a four-seat game
  as a two-player result. Small gaps are stable; a 500-point gap is an
  extrapolation, not a precise strength statement.
- The confidence intervals treat games as independent. Games within one seed
  share RNG streams; seed-to-seed spread was up to ~11 Elo on the weak pairings.

## 3. Decision pipeline

### 3.1 Entry

`rank(state, choices)`:

1. One legal choice → return it without analysis.
2. Any `Hu` choice → return the `Hu` choice or choices with the highest score.
   A legal win is always taken.
3. `ReactToDiscard` → `rankReact`.
4. Otherwise → analyse opponents, then `rankActOnHand`.

### 3.2 Acting on your own hand (`rankActOnHand`)

The engine evaluates discards in three phases so it does expensive work only
where it can still change the answer.

**Phase 1 — exact deficiency for every discard.** One incremental sweep,
`DeficiencyFast.discardDeficienciesFast(hand, discardDefs)`, fills the
post-discard deficiency of every tile type present. `minDef` is the best value.
This is the only full sweep in the hand-action path; later phases reuse it.

**Phase 2a — evaluate every `minDef` discard exactly.** Each candidate is
scored with `evaluate13TileHandKnownDef`, which uses the exact tenpai
evaluator at `def == 0` and the probabilistic one otherwise. The expected
discard danger is subtracted. This establishes a tight `bestEv` bound.

**Phase 2b — branch and bound on `minDef + 1`.** Only when the wall is not
effectively dead (`liveWall > 12`) and not a late tenpai race
(`minDef == 0 && liveWall <= 20`). For each worse discard the engine computes a
cheap upper bound; only candidates that could still beat `bestEv` pay for an
acceptance sweep. Discards at `minDef + 2` or worse are never considered.

**Phase 2c — non-discard actions.** `Keep` is valued as the best discard from
the current hand. `ConcealedKong` and `PromoteKong` are applied to a copied
`GameState` (`kongWork`), evaluated, then undone. A kong that worsens
deficiency is penalised.

Known issue: when a concealed kong is pending, the choice list contains only
`ConcealedKong` and `Keep`, with no `Discard` entries. `minDef` therefore stays
`99`, and the kong avoids the worsening penalty. See
[`experiments/ev-horizon-diagnostic`](experiments/ev-horizon-diagnostic/README.md).

All candidates are compared with an epsilon (`1e-6`); near-equal moves are
returned as co-best.

### 3.3 Reacting to a discard (`rankReact`)

1. A `Pass` choice is required; without it the engine returns index 0.
2. `passDef = handDeficiencyFast(hand)`.
3. **Deficiency gate before any EV work.** Each Chow/Pung/Kong is applied to a
   scratch hand and its post-call deficiency computed. A call with
   `callDef > passDef` strictly worsens shanten while exposing the hand, so it
   is pruned immediately. If every call is pruned, the engine passes without
   analysing opponents at all.
4. For surviving calls, the engine computes the pass EV and each call's EV.
   Kongs are valued on the post-call hand. Chows and pungs are valued **after
   the best post-call discard**, which is what makes the comparison
   apples-to-apples: a call that leaves a bad 14th tile is not credited with the
   call's best case.
5. A closed hand pays an opening penalty (chow more than pung) early in the
   wall.

## 4. Valuation model

### 4.1 Hand value

For a 13-tile-equivalent hand with known deficiency `def`:

```
winValue = 3 * estimatedScore + denialBonus
EV       = P(win) * winValue + shapeWeight * shapeQuality + 0.015 * acceptance
```

- The `3 *` reflects that a self-draw wins three payments while a discard claim
  wins one; the model is deliberately simple, not a full settlement simulation.
- `denialBonus` prices the value of ending the hand before opponents realise
  their hands.
- The acceptance term is a monotonicity tie-breaker for situations where all
  probabilities are tiny.

At tenpai the engine does not estimate: it enumerates every wait tile that
actually completes a legal winning shape (`HuCheck`), scores each one with the
zero-allocation `Scoring.computeHandScoreValue`, weights by remaining copies,
and returns `P(win) * averageWinValue` plus a small `0.02 * outs` tie-break so
wider waits rank above narrower ones at equal value.

### 4.2 Win probability

Two closed-form models, both parameterised by live wall size and unseen tiles:

- `tenpaiWinProbability(outs, liveWall)`: exponential arrival over a horizon of
  `min(liveWall + 2, 26)` tiles against an unseen pool of `liveWall + 39`.
- `completionProbability(def, acceptance, liveWall)`: probability of taking one
  step forward (own draws plus call opportunities), multiplied by the tenpai
  win rate and, for each extra shanten step, by a wall-dependent discount
  (`0.06..0.50`).

The wall-dependent discount is what makes the engine build value early and
switch to speed late: deep hands can compete at high wall counts, and the
discount squeezes them out as the wall shrinks.

### 4.3 Pattern estimate

`estimatePatternAndShape` is a fused single pass over the 34 tile types plus one
pass over the 21 chow types. It estimates, in Zung Jung points:

| Group | Patterns |
|---|---|
| Locked | open/declared value honours, dragons, wind sets, kong bonuses, concealed-kong count, identical sequences, three similar sequences, nine-tile straight, three similar triplets, consecutive triplets |
| Concealed | Concealed Hand eligibility, All Simples, All Chows, Concealed Triplets, Small/Big Three Dragons, All Pungs |
| Flush | gated Mixed/Pure One Suit; only active when the open melds force one suit or one suit dominates |
| Sequence themes | Three Similar Sequences, Pure Double Chow, Nine-Tile Straight |
| Special | Seven Pairs, credited only when its own deficiency is close to the hand's |

The result is `max(score, 1.0)`: when chicken hands are allowed, a patternless
win is still worth 1 point and must not be valued at zero.

The same pass accumulates `shapeQuality`, a cheap structural score: connected
tiles, live pairs, isolated terminals and isolated honours all move it. It is a
tie-breaker, not a second scoring system.

### 4.4 Danger

`analyzeOpponents` reads public information only, once per decision that needs
it:

- each opponent's river, exposed melds, and locked pattern points;
- an "open flush suit" when two or more melds are single-suited;
- a tenpai probability from meld count and wall progress;
- an expected hand value, including the Zung Jung discarder-liability rule.

`discardDanger(tile)` multiplies threat × tile risk × deal-in cost. Tile risk
depends on honour vs suited, rank (middle tiles are hotter), how many copies are
unseen, whether the opponent already discarded it (×0.30, not zero: Zung Jung
has no furiten), and whether it lies in an opponent's flush suit (×2.2 in suit,
×0.15 off suit). Above 25 points the discarder pays `value + 2 × (value − 25)`,
which is why danger rises sharply against big open hands.

## 5. Configuration

`EvEngineConfig` (all values are defaults; the battle harness uses them):

| Knob | Default | Meaning |
|---|---:|---|
| `denialBonus` | 16.0 | Value of ending the hand and denying opponents |
| `shapeWeight` | 0.25 | Weight of shape quality in EV |
| `dangerWeight` | 1.0 | Weight of the discard-danger penalty |
| `kongBonus` | 8.0 | Extra EV for a kong that does not worsen deficiency |

## 6. Correctness of the fast paths

The engine depends on three optimised primitives that must agree with their
reference implementations:

| Primitive | Reference | Evidence |
|---|---|---|
| `Scoring.computeHandScoreValue` (hand overload) | `computeHandScoreDetails(ps, ...).totalScore` | 59,666 random comparisons, 0 mismatches |
| `DeficiencyFast.discardDeficienciesFast` | per-tile `handDeficiencyFast` | 205,628 tile entries, 0 mismatches |
| `DeficiencyFast.acceptanceCountFast` | naive per-tile acceptance count | 4,015 hands, 0 mismatches |

Scope of that evidence: the scoring comparison covers the `PlayerState`
overload. The `GameState` overload, which adds contextual bonuses (final
draw/discard, win on kong, robbing the kong, blessings), was **not** part of the
run; it deserves the same differential before it is optimised.

The differential checks were one-off harness runs, not a permanent test: the
repository's testing policy forbids adding tests unless explicitly requested.
Any change to these primitives must reproduce that comparison before it is
trusted.

## 7. Performance requirements

These are the constraints any speed work on `ev-v3` must satisfy. They exist
because the engine is already written around allocation-free primitives, so
blind micro-optimisation is more likely to change decisions than to make the
engine meaningfully faster.

### 7.1 Hard requirements

1. **Measure first.** No optimisation is accepted on reasoning alone. It needs a
   before/after on the same fixed-seed benchmark, on the same machine and under
   the same load. Different seeds or game counts are not a comparison.
2. **Preserve decisions.** For identical `GameState` and `ChoiceList`, `rank`
   must return the identical index set unless the change is explicitly a
   tuning change. A decision-level differential over fixed seeds is the check
   (it has to be built; see §8); Elo alone is too coarse.
3. **Preserve rating.** A behaviour-preserving speed change must stay inside the
   previous 95% confidence interval of the measured gap against STANDARD. A
   deliberate retune must be measured on at least 10,000 games.
4. **No steady-state allocation beyond the returned set.** A decision always
   allocates the `IntArray` it returns; that is the interface contract. Beyond
   it, a decision must not allocate. Scratch buffers are engine fields and are
   reused. Documented exceptions: the `GameStateUndo` created per evaluated
   kong, the temporary scan array on a Hu decision, and the
   `IntArray(choices.size)` fallback when a choice list exceeds 64 entries.
   Removing the return allocation (shared buffer plus explicit length) is a
   design change and must be measured, not assumed.
5. **One deficiency sweep per hand per decision.** `discardDeficienciesFast`
   produces every post-discard value in one incremental sweep. Do not call
   `handDeficiencyFast` tile by tile when the sweep already exists, and reuse
   `discardDefs` / `postCallDefs` across phases.
6. **Keep evaluation single-pass.** Pattern score and shape quality are computed
   in one O(34) pass; sequence themes in one O(21) pass. No per-tile rescans and
   no reconstruction of the hand inside the loop.
7. **No detail scoring on the hot path.** `computeHandScoreDetails` allocates a
   component list and a copied hand. The engine may only call
   `computeHandScoreValue`; detail scoring is for the UI and the rules layer.
8. **Keep the base-5 cache discipline.** Suit/honour Pareto frontiers are keyed
   by packed base-5 counts and updated incrementally (`± 5^k`) rather than
   repacked. Cache lookups must stay allocation-free and lock-free on hit.
9. **Stay single-threaded per instance.** `rank` must not synchronise, spawn
   workers, or share mutable scratch. Parallelism belongs to the runner, which
   clones an engine per worker.
10. **No per-decision growth.** The shared part caches may warm up, but no
    per-decision structure may grow without bound. The caches are keyed by the
    base-5 count space, and a decision must not add bookkeeping that scales with
    game length.

### 7.2 Proposed acceptance targets (need sign-off)

No decision-level budget has been agreed. These are proposals, not current
behaviour:

- median `rank` latency < 1 ms and p99 < 5 ms on the desktop benchmark;
- a mobile budget defined before any device work starts, since Android and
  Wasm have different main-thread constraints;
- no regression in games/second on the fixed 10,000-game battle benchmark.

### 7.3 Current baseline

The only measured performance today is battle-level, on a warm JVM:

| Run | Games | Hands | Elapsed | Throughput |
|---|---:|---:|---:|---:|
| STANDARD vs ev-v3 | 1,000 | 16,000 | 13.35 s | 74.9 games/s |
| STANDARD vs ev-v3 | 10,000 | 160,000 | 105.71 s | 94.6 games/s |
| STANDARD vs ev-v3 | 10,000 | 160,000 | 107.81 s | 92.8 games/s |
| BEGINNER vs ev-v3 | 10,000 | 160,000 | 85.09 s | 117.5 games/s |
| NOVICE vs ev-v3 | 10,000 | 160,000 | 89.80 s | 111.4 games/s |

Weak engines are faster, so those two rows price the weak engine as much as
`ev-v3`; they are context, not an `ev-v3` cost. Per-decision cost, decisions per
game, and allocation rate are **not instrumented** anywhere today. That is the
first gap to close.

## 8. What is missing before speed work

1. **A per-decision benchmark.** The battle CLI rejects two identical engines,
   so mirror matches cannot measure the engine alone. A decision-level driver
   over recorded states, or a distinct harness alias for a second `ev-v3`
   instance, is a prerequisite.
2. **Decision counts.** Games/second hides the fact that decision cost varies
   enormously: a discard decision with many `minDef + 1` candidates runs several
   acceptance sweeps, while a forced draw runs none.
3. **Allocation measurement.** The zero-allocation claim is a design property,
   not a verified steady-state result. Use JFR or `-Xlog:gc` on a long run.
4. **A device profile.** `ev-v3` has never run in the app. Main-thread latency
   on Android and Wasm is unknown.

## 9. Known cost centres (from the code, not yet profiled)

- **Acceptance sweeps in phase 2b.** Each surviving `minDef + 1` discard runs
  `acceptanceCountFast`: four group analyses, frontier combines, and a per-tile
  sweep with special-hand checks. This is the most likely dominant cost.
- **Exact tenpai scoring.** Every legal winning wait is scored through the full
  pattern DFS. Wide waits cost more than narrow ones, which is correct but
  expensive.
- **`analyzeOpponents` on every `ActOnHand` decision.** It fills one
  `BooleanArray(34)` per seat and scans every meld. Decisions whose only
  choices are kongs do not use the result, so gating it is an obvious
  candidate to measure.
- **Reaction candidates.** Each viable call copies the hand, runs a post-call
  discard sweep, and evaluates every `minDef` discard. A four-call reaction turn
  pays for four sweeps.
- **Kong evaluation.** `kongWork.copyFrom(state)` copies the whole game state,
  and `applyChoiceWithUndo` allocates a fresh `GameStateUndo`. Rare, but the
  largest allocation trigger in the engine.

## 10. Open questions

- Should `ev-v3` ever replace STANDARD in the app, or ship as a new level? The
  canonical-scale rule says STANDARD stays 1200 either way; adding `ev-v3` as a
  level means giving it the derived label, not re-anchoring.
- What is the slowest supported target, and what is the per-decision frame
  budget there?
- Is `shapeWeight = 0.25` load-bearing, or can shape quality be folded into the
  pattern estimate and removed?
