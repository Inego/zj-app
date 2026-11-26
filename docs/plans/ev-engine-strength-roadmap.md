# EvEngine Strength & Architecture Roadmap

**Status:** Phases A–E Completed (All Tier 1 Pure-Kotlin Phases Done; Tier 2 NN Proposed)  
**Baseline:** `641f43d` (`main`) + deterministic multi-threaded `EngineBattle` + Phase E finite-match 1st-place utility  
**Canonical reference opponent:** `DefaultEngine` (`default` / Standard, 1200 Elo)  
**Benchmark protocol:** Paired 4-round games (`rounds = 4`, 16 hands/game) vs `default`, always reporting Elo ± 95% CI, net `pts/game`, and throughput (`hands/s`, `games/s`). CPU/throughput is priority #1; playing strength (Elo) is priority #2.

---

## 1. Current Baseline & Completed Phase Results

### Verified progression vs `default` (4-round games, 16 hands/game, `seed=20261127`)

| Milestone | Games | Record (W / L / D) | Elo ± 95% CI | Net pts/game | Throughput |
|---|---:|---:|---:|---:|---:|
| `2e73b63` (frozen v3) | 10,000 | 6,242 / 3,733 / 25 (62.55%) | +89.1 ± 7.0 `[+82.1, +96.1]` | +117.0 | 1,514 H/s (1t) |
| `2abaef2` (pre-Phase A) | 5,000 | 3,259 / 1,720 / 21 (65.39%) | +110.5 ± 10.1 `[+100.5, +120.7]` | +133.90 | 1,681 H/s cold (~1,856 warm, 1t) |
| `3de42b2` (Phase A calibrated danger) | 5,000 | 3,315 / 1,667 / 18 (66.48%) | +119.0 ± 10.2 `[+108.9, +129.2]` | +133.19 | 1,624 H/s cold (~1,950 warm, 1t) |
| `0e3ad8e` (Phase B blended 2-step) | 5,000 | 3,425 / 1,551 / 24 (68.74%) | +136.9 ± 10.4 `[+126.6, +147.4]` | +169.90 | 1,174 H/s cold (~1,260 warm, 1t) |
| `5081aaa` (Phase C bailout + fast 2-step) | 5,000 | 3,426 / 1,551 / 23 (68.75%) | +137.0 ± 10.4 `[+126.7, +147.4]` | +170.19 | 1,278 H/s cold (~1,380 warm, 1t) |
| `641f43d` (Phase D ZJ patterns + fast ScoringDetail) | 5,000 | 3,462 / 1,519 / 19 (69.43%) | +142.5 ± 10.4 `[+132.2, +153.1]` | +175.40 | 1,330 H/s cold (1,366 H/s warm interleaved, 1t) |
| **Phase E (Finite-match 1st-place utility)** | **5,000** | **3,535 / 1,441 / 24 (70.94%)** | **+155.0 ± 10.6** `[+144.6, +165.8]` | **+151.56** | **1,243 H/s cold (1t) / 1,302 H/s warm interleaved (1t)** |
| **Phase E (3-seed 30k combined, 480k hands)** | **30,000** | **21,016 / 8,864 / 120 (70.25% score / 70.05% wins)** | **+149.3 ± 4.3** `[+145.0, +153.6]` (**~1349 Elo**) | **+148.79** | **8,006 H/s cold / ~9,959 H/s warm (8t runner)** |

### Phase E findings (4-Round Finite-Match 1st-Place Utility & Multi-Threaded `EngineBattle`)
- **Merged win (+14.4 Elo over Phase D `641f43d` across 20,000 paired 4-round games; 30,000 games across 3 independent 10k seeds, project rating ~1349 in 4-round format):**
  - `seed=20261127` (10,000 games): `+136.6 → +149.7 Elo` (**`+13.1`**), `7,008 / 2,947 / 45` (`70.30%` score, `70.08%` outright wins), `+149.00 pts/gm`
  - `seed=20261128` (10,000 games, unseen holdout #1): `+133.0 → +148.6 Elo` (**`+15.6`**), `7,002 / 2,967 / 31` (`70.18%` score, `70.02%` outright wins), `+143.91 pts/gm`
  - `seed=20261129` (10,000 games, unseen holdout #2): **`+149.5 ± 7.4 Elo`**, `7,006 / 2,950 / 44` (`70.28%` score, `70.06%` outright wins), `+153.47 pts/gm` *(confirms E's absolute rating; without a D run on this seed it does not independently measure the E–D gap)*
  - **Combined 20,000 paired games (`20261127 + 20261128`):** `13,658 / 6,265 / 77` (`68.48%`, `+134.8 ± 5.2 Elo`, `+172.73 pts/gm`) → **`14,010 / 5,914 / 76` (`70.24%` score / `70.05%` wins, `+149.2 ± 5.3 Elo`, `+146.46 pts/gm`)** (**`+14.4 Elo`**).
  - **Combined 30,000 games (`20261127 + 20261128 + 20261129`, 480,000 hands):** **`21,016 / 8,864 / 120` (`70.25%` tie-adjusted score, `70.05%` outright wins), `+149.3 ± 4.3 Elo` `[+145.0, +153.6]` (~1349 Elo vs 1200 `default`)**. Lower net `pts/game` (`+148.79` vs `+172.73`) is the expected concave-utility trade-off for finishing 1st more often.
- **Architecture & mechanism (`GameState`, `GameplayLoop`, `EngineBattle`, `GameSession`, `EvEngine`):**
  1. **Public match-context plumbing:** Added zero-allocation `matchScores` + `matchHandsRemaining` on `GameState` (propagated via `copyFrom`, populated by `GameplayLoop` / `EngineBattle` / `GameSession`, default `0` for standalone/unlimited play).
  2. **Softmax 1st-place utility across all finite hands (`τ(R) = 90 · √R`, exact step function at `R = 0`):** Replaces linear `3*score + denialBonus` with scale-normalized `matchScale * max(0, U(actorWin) - U(randomOppWin)) + 0.03 * linear`, making offense naturally concave when tied/ahead (locking up leads with faster wins) and convex when behind (chasing comeback patterns). Smooth `estTau0 = 65` gives `def >= 1` a smooth gradient toward the final-hand threshold.
  3. **Targeted per-opponent match defense (`matchScale * max(0, U_curr - U_oppDealIn)`):** Uses exact Zung Jung `>25` discarder settlement over a 3-point opponent hand-value quadrature. Automatically tightens defense against close contenders, relaxes against distant trailing seats, matches Phase A closed-hand scale at tied scores (`α = 1.0`), and disables defensive bailout when trailing on the final hand (`R = 0`).
  4. **Orasu (final-hand) losing-`Hu` filter & hopeless-tenpai break:** On `matchHandsRemaining == 1`, declines a `Hu` that guarantees strictly losing 1st place while live wall draws remain (`liveWall > 0` on discard, `liveWall >= 4` on self-draw), and allows Phase 2b to break a zero-utility tenpai when trailing.
  5. **Per-seat hand caching & multi-threaded `EngineBattle`:** Per-seat (`0..3`) hand caching of match context, win-value tables, and `(actor, opp, vOpp)` deal-in penalties avoids shared-instance cache thrashing (2 seats in `EngineBattle`, 3 bots in `GameSession`). Added `--threads=N` to `EngineBattle` in its own independent commit (bit-for-bit deterministic via per-game seeds and cloned workers).
- **Release verification checks (single-thread latency & final-hand `Hu` audit):**
  - **Single-thread interleaved performance (Phase D `641f43d` vs Phase E, identical 200-game warm-up + 1,000 paired 4-round games / 16,000 hands in ABBA order, 1 thread):**
    - *Uninstrumented live 4-round games:* D `1,366 H/s` (`85.4 G/s`) vs E `1,302 H/s` (`81.4 G/s`, **`95.3%` / `-4.7%`**); cold 5,000-game 1t `1,243 H/s` (`77.7 G/s`). *(Eight-thread `8,006 H/s` cold / `~9,959 H/s` warm is parallel **runner throughput**, not per-instance latency.)*
    - *Instrumented live breakdown (same 16,000 hands):* `+0.97%` more non-trivial decisions/hand (`25.49` vs `25.25/hand`; `act 19.91` vs `19.70`, `react 5.58` vs `5.55`), **`+1.19%` per non-trivial `rank()` call** (`18.64` vs `18.42 µs`), **`+2.17%` `EvEngine.rank` time/hand** (`475.1` vs `465.0 µs/hand`), overall loop `1,364` vs `1,374 H/s` (`99.3%`). *(Per-seat caching eliminated an initial `+8.35%` per-call regression from shared-instance cache thrashing and repeated `exp()` calls in `analyzeOpponents`.)*
    - *Fixed-state `rank()` latency (50,000 identical non-trivial match states, 6 interleaved 1t passes):* D `19.34 µs/rank`, `E(matchAware=false)` `19.36 µs/rank` (**`100.1%`**, zero overhead when disabled/standalone), `E(matchAware=true)` `20.49 µs/rank` (`+5.95%`, mainly wider Phase 2b exploration when trailing/Orasu).
  - **Final-hand `Hu` exception, standalone gate & `matchAware=false` diff:**
    - *Explicit gate:* `matchHandsRemaining == 0` (unavailable/standalone/unlimited) and `r = matchHandsRemaining - 1 == 0` (final-hand utility on `matchHandsRemaining == 1`) are distinct quantities with explicit guards (`state.matchHandsRemaining != 1` in `shouldDeclineLosingOrasuHu`; `handsRem <= 0` returns early with `matchActive = false` in `prepareMatchContext`).
    - *Truth-table verification (24/24 passed):* standalone (`rem=0`, even with `-500` deficit) and non-final (`rem=2`) always take `Hu`; on `rem=1`, sole-first and tied-first (2-way/4-way, both `<=25` and `>25` discarder liability) always take `Hu`; only guaranteed loss (`myAfter < maxOppAfter`) with legal continuation (`liveWall > 0` react, `liveWall >= 4` self-draw) declines `Hu`, while `liveWall == 0` react and `liveWall <= 3` self-draw take `Hu`.
    - *Live 1,000-game (16,000-hand) Hu audit:* `7,160` legal `Hu` opportunities (`264` on final hand), `40` declined, **`0` violations**.
    - *Fixed-state decision diff vs Phase D `641f43d`:* **`0` diffs** across `50,000` match states (`matchAware=false`) and **`0` diffs** across `10,000` standalone (`rem=0`) states (both `matchAware=false` and `matchAware=true`).
- **Ablation & rejected Phase E trials (20,000 paired games each):**
  - **Window comparison (`τ₁ = 115`):** `w=4` (`+145.6`) < `w=8` (`+146.9`) < `w=16` (`+147.4`) — full-match awareness outperforms North-only because single Zung Jung big hands create large leads/deficits early.
  - **Defense reference `α = 0.5` (`uRef = 0.5*uCurr + 0.5*uNoWin`):** Under-priced closed defense at tied scores (`+141.2` over 6k vs `+144.0` for `α = 1.0`).
  - **Too-small `τ₁ = 60`:** Over-reacted to modest score gaps (`+144.0` vs `+149.2` at `τ₁ = 90`).
  - **Non-zero defense floor (`matchDefFloor = 0.20`):** Lost `-1.2 Elo` (`+148.0`) and slowed runner throughput (`9,763` vs `9,919 H/s`).

### Phase D findings (Complete Zung Jung Patterns, Exact 2-Step `remaining[y]` Fix & Zero-Loss `ScoringDetail` Speedup)
- **Merged wins (verified positive across all 3 seeds — 12,000 paired 4-round games total, 192,000 hands: `8,295 / 3,650 / 55`, `69.35%`, `+141.9 ± 6.7 Elo` (+7.3 Elo), `+174.54 pts/game` (+8.87 pts/game)):**
  - `seed=20261126` (2,000 games): `+135.8 → +149.9 Elo` (**`+14.1`**), `+171.45 → +182.99 pts/gm` (**`+11.54`**)
  - `seed=20261127` (5,000 games): `+137.0 → +142.5 Elo` (**`+5.5`**), `+170.19 → +175.40 pts/gm` (**`+5.21`**)
  - `seed=20261128` (5,000 games, unseen holdout): `+131.7 → +138.1 Elo` (**`+6.4`**), `+158.83 → +170.30 pts/gm` (**`+11.47`**)
  1. **Missing Zung Jung pattern modeling (`estimatePatternScore` / `estimateTripletPatterns` / `estimateSequencePatterns`):**
     - **Mixed/Pure Lesser & Greater Terminals (`2.4.1–2.4.4`: `+40/+50/+100/+400`)** — primary driver (`+4.4 Elo`, `+8.05 pts/game` alone across 10k games).
     - **Small/Big 3–4 Winds (`3.3.1–3.3.4`: `+30/+120/+320/+400`)**, **Three Similar Triplets (`6.2.1/6.2.2`: `+30/+120`)**, **Consecutive Triplets (`7.2.1/7.2.2`: `+100/+200`)**, **Twice Pure Double Chow / 3–4 Identical Sequences (`5.1.2–5.1.4`: `+60/+120/+480`)**, and concealed/mixed **Big Three Dragons (`3.2.2`: `dragonSets == 3`)**.
  2. **Exact `remaining[y]--` decrement in `evaluate1Shanten2Step`:** Decrements `remaining[y]` while evaluating post-draw tenpai waits (mixing `Y_DRAW_ZOBRIST[y]` into the `TenpaiEvCache` key) so dead 0-remaining self-waits are not overcounted (`+1.6 Elo` on 5k `20261127`, zero CPU cost).
  3. **Zero-loss `ScoringDetail` hot-path speedup:** Precomputes open-meld facts in `HandFacts`, gates leaf sequence/triplet loops by `totalChows`/`totalSuitedTriplets`, uses dirty-flag zeroing in `ScoringScratch`, and adds `Scoring.computeKnownWinningScoreValue(..., knownNoMelds)` to skip redundant `HuCheck.canDecompose` and meld loops inside `EvEngine.evaluateTenpai`. Bit-for-bit identical scores, lifting warm throughput from `~1,380 → ~1,417–1,465 H/s` (+20% faster than Phase B).
- **Joint coordinate tuning confirmation:** Sweeping `denialBonus` (`12–20`), `blend2StepWeight` (`0.40–0.55`), `plusOneWallCutoff` (`8–16`), `termScale` (`0.8–1.2`), and `openPenalty` (`0.8/0.4` to `1.5/0.8`) confirmed that all existing defaults (`16.0`, `0.45`, `12`, `1.0`, `1.1/0.6`) sit directly on the global optimum peak.
- **Rejected Phase D trials (do not retry as-is):**
  - **Callable pair-speed & open-speed boost (`spdOpenPairs` / `spdPairs`):** `spdOpenPairs` regressed `-5.5 Elo / -9.02 pts/gm` on `20261127`; `spdPairs` spiked to `+146.0 Elo` on `20261127` but crashed `-6.8 Elo / -3.43 pts/gm` on unseen 5k `20261128`.
  - **Pure Seven Pairs slowdown (`speedSp7`) & removing Seven Pairs `+5.0` concealed credit (`patFix`):** regressed `-2.7` to `-7.8 Elo`.
  - **Turn-skip tempo (`tempoWall` / `tempoBonus`) & extra exposure penalties (`openPen*`):** all regressed `-0.4` to `-12.2 Elo` (`openPenZero` lost `-10.2 Elo`, confirming existing `1.1/0.6` `openPenalty` is critical).
  - **Joint monotonic late-wall horizon decay (`horizon1` / `horizon2`):** regressed `-2.1` to `-4.3 Elo`.

### Phase C findings (Push/Fold Defense & Exact 2-Step Throughput Recovery)
- **Merged wins (3-for-3 positive across `seed=20261126` 2k, `seed=20261127` 5k, and `seed=20261128` 5k; +8.9% cold throughput):**
  1. **Exact zero-allocation `HuCheck.winningWaitMask`:** Replaces per-candidate `DeficiencyFast.acceptanceTiles` + 34-tile `HuCheck.canDecompose` loops inside `evaluateTenpai` with a single group-sum mod-3 decomposition filter + O(1) Seven Pairs / Thirteen Terminals check. 100% bit-for-bit identical decisions; lifted cold throughput from `1,174 → 1,265 H/s` alone.
  2. **Zero-copy `Hand13Context` + O(1) incremental Zobrist hashing in `evaluate1Shanten2Step`:** Eliminates `ThreadLocal` / `arraycopy` in `DeficiencyFast.tenpaiDiscardMaskAfterAdd` and replaces 34-loop FNV hashing with 4-XOR Zobrist updates (`1,265 → 1,278 H/s` cold, `~1,380–1,420 H/s` warm).
  3. **Unified negative-EV defensive bailout (`rankActOnHand`):** Removes the old `minDef >= 2 && liveWall <= 16` and blind tenpai tsumogiri fast-path restrictions, allowing folding from any shanten (including `minDef == 0` tenpai and late `minDef == 1`) whenever `bestEv < 0.05` (with `0.05 - 0.01 * d - danger` preferring lower-shanten mawashi tiles). Strictly positive on all 3 seeds (`+0.55`, `+0.29`, `+0.11 pts/gm`; 10,000-game `20261127+20261128` score `68.43%`, `+134.4 ± 7.3 Elo`).
- **Key Zung Jung structural finding (why additional Riichi-style defense heuristics hit a wall):**
  - Phase A already captured the high-lift defense signals (`kabe`, `oppDiscarded = 0.06`, `recent = 0.20`, calibrated tenpai rates & flush/pung penalties: `+8.5 Elo`).
  - Under Zung Jung's ruleset (`ZjSettlement.kt`), **99.1% of hands end in a win** (0.9% draws), **there is no furiten**, and **hands `<= 25` impose zero extra discarder liability** (all 3 losers pay equally). Therefore, folding a live hand against normal threats sacrifices winning EV without avoiding payment, and no-furiten breaks Riichi safety heuristics.
- **Rejected Phase C trials (verified out-of-sample across 5k–10k games; do not retry as-is):**
  - **Suji safety (`0.45–0.80×`):** `+2.2 Elo` on 2k screening (`20261126`), but **`−4.0 Elo` (`+132.9`) and `−1.03 pts/gm`** on 5k `20261127` (no-furiten makes suji unreliable).
  - **Extended recent discard window (turns 5–8, `0.40–0.55×`):** `−4.7 Elo` alone on `20261126` and `−1.5 Elo` stacked on 5k `20261127`.
  - **Open All-Pungs per-tile multipliers (`honor r>=2 1.55×`, `suited r=0 0.65×`):** `−1.9 Elo` on `20261126`.
  - **2m/3m pure vs mixed OpenFlush re-weighting (`flush1` / `flush3` / `flush3m`):** Over-penalizing `3m` (`68–98`) distorted offensive play (`−1.5 Elo` / `−2.19 pts/gm` for `flush3m` on `20261127`; `flush1` was `+0.4 Elo` on `20261127` and `−1.0 Elo` on `20261128`, net `−0.3 Elo` over 10k games).
  - **Aggressive push/fold scaling (`foldPushScale = 0.25–0.70`, `dangerWeight = 0.45–0.85`):** `zj_inc_dw75` spiked to `+140.8 Elo` (`+3.9`) on `20261127` but crashed **`−7.5 Elo` (`+124.2`)** on unseen 5k `20261128` (`−1.9 Elo` net over 10k games). `dangerWeight = 1.0` remains optimal out-of-sample.

### Phase B findings (Exact 2-step 1-shanten EV)
- **Merged win (`+17.9 Elo`, `+36.71 pts/game` over Phase A):**
  - Blended `0.45 * exact2Step + 0.55 * 1-ply` at `def == 1` (`ActOnHand` when `minDefCount > 1`, plus `rankReact` `Pass`/`Call`), backed by 34-bit `Long` acceptance bitmasks (`acceptanceMaskAfterDiscard` / `acceptanceMaskFast`), fused `Hand13Context` + `tenpaiDiscardMaskAfterAdd`, and a per-decision zero-boxing `TenpaiEvCache`.
- **Rejected Phase B trials:**
  - `outsOnly` (2-step wait width without inner `Scoring`): regressed by −12.5 Elo — the value comes from exact post-draw Zung Jung pattern scoring combined with wait width.
  - Pure `1.0 * exact2Step` (no 1-ply blend): gained +18 to +24 pts/game but lost ~2 Elo vs Phase A by discarding multi-draw pattern continuity and increasing variance.
  - `scoreSoftCap` (`35`/`50`), `acc/(acc+12)` `stepAdvance`, and `noPlusOneAtDef1`: all regressed in both Elo and pts/game.

### Phase A empirical calibration findings (20,000-hand mixed sweep via `:core:evCalibrate`)
- **Merged wins (all 4 stacked monotonically in paired 4-round ablations):**
  1. **Calibrated opponent tenpai probabilities & discarder liability (`analyzeOpponents`):** 1-meld opponents are tenpai ~2.1× more often than previously modeled (`48.9%` vs `22.7%` at wall 16–31) with `15.4` avg discarder cost; closed tenpai averages `22.1`; OpenFlush averages `31.4` (`51.7` same-suit, `74.4` honor, `11.9` off-suit); OpenPungs averages `35.0`.
  2. **Opponent-discarded safety (`0.30 → 0.06`):** empirical expected-cost ratio when an opponent already discarded that tile is `0.023–0.068` (15–40× safer even without furiten).
  3. **Recent table-discard safety (`0.20×`):** any tile discarded on the table in the last round hits tenpai opponents `0.58%` vs `6.83%` (12× safer).
  4. **Kabe / no-chance / one-chance (`0.45–0.78×`):** depleted adjacent ranks (`remaining == 0/1`) cut suited expected deal-in cost ~2.2×–2.5×.
- **Rejected Phase A trials (do not retry as-is):**
  - **Raw `calOffense` LUT (`−15.1 Elo` unscaled, `−5.0 Elo` scaled):** empirical `P(win | def=2, wall=32–47)` suffers from survivorship/selection bias (hands stuck at 2-shanten mid-wall are weak hands, not voluntary Phase 2b pattern-building detours), causing `calOffense` to suppress Phase 2b and lose ~9 pts/game.
  - **Raw `BASE_RISK_LUT` inflating suited `rem=3` (`−18.5 Elo` alone, `−5.5 pts/gm` combined):** raising live `3–7` risk (`0.068 → 0.1086`) over-penalizes keeping useful middle tiles during early/mid-game offense.
  - **`dangerWeight > 1.0` (`1.3`, `1.5`) & `recentMult = 0.12`:** regressed by −3.5 to −6.0 Elo on the unseen 5,000-game seed (`20261127`); `dangerWeight = 1.0, recentMult = 0.20` is optimal.

### Why scalar tuning has plateaued
The jump from the initial prototype (~+89 Elo, 262 hands/s) to the current `ev-v3` (+110.5 Elo, ~1,856 hands/s) came from:
1. **Throughput engineering:** zero-allocation `Scoring.computeHandScoreValue`, `DeficiencyFast` incremental base-5 sweeps and reusable `DiscardContext` frontier reuse, fused opponent/pattern passes, and branch-and-bound pruning.
2. **Structural bug fixes:** fixing concealed-kong `minDef = 99`, removing the discontinuous `shapeQuality` cliff between `def == 0` and `def == 1`, and blocking Phase 2b shanten regressions out of tenpai.

Once those structural issues were fixed, scalar sweeps (`denialBonus`, `dangerWeight`, `openPenalty`, `kongBonus`) and isolated heuristic additions moved Elo by only **±1 to −5 Elo** (noise or regressions). That is the local ceiling of a **hand-tuned 1-ply static evaluator** with ~45 hand-picked constants.

### Previously tested dead ends (do not retry as-is)

| Experiment | Outcome vs `lean-exact` (2,000–5,000 4-round games) | Lesson |
|---|---|---|
| Single-sided `ev-horizon` trial | −77.2 Elo | Cutting tenpai EV without recalibrating 1-shanten caused massive tenpai breaks |
| `approx-tenpai` (skip `Scoring` at `def == 0`) | −15.5 Elo, −9.1 pts/game | Exact tenpai scoring is high-value once tenpai breaks are fixed; keep |
| `melds >= 2`-gated danger (ignore 0/1-meld opps) | −9.6 Elo, −3.5 pts/game | Closed and 1-meld opponent danger matters; keep full danger |
| Skipping Phase 2b at `minDef >= 1` | −8.8 Elo, −9.1 pts/game | Early/mid-wall +1 shanten pattern building pays off; only `minDef == 0` hurt |
| `wait-weight` (honor/terminal multipliers in `evaluateTenpai`) | −4.4 Elo | Hand-guessed tile-type wait multipliers degraded exact tenpai EV |
| `river-flush` (0/1-meld river-only flush heuristic) | −4.8 Elo, −2.86 pts/game, slower | Crude uncalibrated river flags add false positives; needs empirical fitting |
| Scalar shifts away from `denialBonus = 16.0`, `dangerWeight = 1.0` | −4.2 to −11.3 Elo | Current values sit on sharp local peaks |

---

## 2. Tier 1 — High-Leverage Pure-Kotlin Upgrades (Fast CPU, Deterministic)

These address structural blind spots in `core/src/main/kotlin/inego/zungjunggame/engines/EvEngine.kt` while keeping the engine pure Kotlin, deterministic, TeaVM-friendly, and fast. Combined realistic upside: **+50 to +120+ Elo** over current `ev-v3`.

### 2.1 Exact 1-Shanten (`def == 1`) 2-Step Evaluation (*Expected Tenpai EV*) — Highest Single Payoff

**Current blind spot (`EvEngine.kt` lines 237–240, 580–583):**  
At tenpai (`def == 0`), `evaluateTenpai` runs exact `Scoring.computeHandScoreValue` over every winning wait (worth +15.5 Elo). One step earlier at 1-shanten (`def == 1`) — the single most consequential stage for shaping waits and finalizing patterns — the engine collapses the entire hand to `acceptanceCount * estimatePatternScore`. It cannot see:
- **Good shape vs bad shape (2-step ukeire):** whether an acceptance draw yields an 8-out ryanmen/multi-wait or a 1-out dead/edge wait.
- **Actual score realization:** whether drawing an advancing tile preserves All Simples / Flush / Three Similar Sequences or forces breaking them into a 1-point chicken hand (or an unscorable hand when `allowChickenHands == false`).
- **Calibration cliff between `def == 0` and `def == 1`:** `evaluateTenpai` uses exact `Scoring`, whereas `def == 1` uses additive heuristic pattern guesses.

**Design direction:**
- For each candidate discard `d` leaving `def == 1`, enumerate its distinct live accepting tile types `y` (`remaining[y] > 0`, typically 4–12 tile types).
- For each `y`, temporarily add `y` to the 13-tile hand, find the best tenpai discard `d2` (yielding `def == 0`), and evaluate its exact tenpai EV (`evaluateTenpai` or a fast cached variant).
- Aggregate exact expected tenpai EV:
  $$\text{EV}_{1\text{-shanten}} = P(\text{draw an improving tile}) \cdot \frac{\sum_{y} \text{remaining}[y] \cdot \max_{d_2} \text{TenpaiEV}(H + y - d_2)}{\sum_{y} \text{remaining}[y]}$$
- **CPU budget control:**
  - Only invoke when `minDef == 1` and `minDefCount > 1` (and for `rankReact` calls landing on `def == 1`), never for `def >= 2`.
  - Reuse `DeficiencyFast.DiscardContext` and incrementally update only the affected suit group when testing `+y` and `-d2` (at most 1 group changes on `+y`, 1 on `-d2`).
  - Cache `TenpaiEV` for identical post-`(y, d2)` hands within a turn if useful, or start with a 2-step **wait-width + exact score** evaluator and benchmark throughput carefully.

**Expected gain:** +25 to +60 Elo.  
**CPU risk:** Moderate — needs incremental group reuse and gating so steady-state throughput stays well above ~600–1,000 hands/s.

---

### 2.2 True Push/Fold (`oshi-hiki`) & Tile-Reading Defense

**Current blind spots (`EvEngine.kt` lines 190–197, 305–327, 1271–1441):**
1. **Structurally unable to fold from tenpai or 1-shanten:**
   - `allowPlusOne = liveWall > 12 && minDef > 0` blocks all non-`minDef` discards at tenpai (`minDef == 0`) and everywhere in the late wall (`liveWall <= 12`).
   - `maybeLateFold` only triggers at `minDef >= 2 && maxOppScaledThreat >= 15.0`.
   - Result: a 1-point tenpai or bad 1-shanten hand will push straight into a 3-meld Pure One Suit (80 pts → **190-point discarder liability** under Zung Jung's `>25` rule, where discarder pays `3 * val - 50` vs `25` for non-discarders).
2. **Crude per-tile danger (`discardDanger`):**
   - Only inspects `remaining[tile]` on the tile itself and whether the opponent previously discarded that exact tile.
   - Missing major public-information safety signals:
     - **Kabe / no-chance / one-chance:** 4 (or 3) visible copies of adjacent tiles (`r-1`, `r+1`, `r±2`) proving a terminal or 2/8 cannot complete a chow/ryanmen/kanchan wait.
     - **Suji & recent-pass safety:** tiles safely discarded by *any* player after an opponent's 2nd/3rd meld (or immediately prior to the current turn — partial genbutsu against an opponent already tenpai, noting Zung Jung has no furiten).
     - **Opponent hand-type reading:** distinguishing All Pungs threats (where `remaining[tile] == 0` is 100% safe for *suited* tiles too, not `0.40`!), Flush threats (river suit emptiness combined with melds), and Dragon/Wind threats.
     - **Multi-turn safe-tile stock:** folding is a multi-turn commitment; deciding to fold with 5 safe tiles is very different from having 1 safe tile with 6 draws left.

**Design direction:**
- Precompute per-turn O(34) safety features once in `analyzeOpponents` (kabe wall counts, last-round safe tiles, opponent meld-type flags: flush / all-pungs / value-honors).
- Unlock a **unified push-vs-fold path** whenever `maxOppScaledThreat` exceeds a threshold (even at `minDef == 0` or `1`, and in `liveWall <= 12`): compare best offensive discard EV (adjusted for ongoing deal-in risk across remaining turns) against best safe-fold EV (accounting for safe-tile stock).
- Calibrate `dealInPenalty` and tile-risk weights directly from self-play data (Section 2.3) instead of hand-guessing multipliers.

**Expected gain:** +15 to +40 Elo (especially big swings in Zung Jung because of the `>25` discarder liability).  
**CPU risk:** Very low (O(34) precomputation once per turn, only triggered under threat).

---

### 2.3 Self-Play Empirical Calibration & Joint Weight Optimization

**Why this is uniquely cheap here:**  
At ~1,850 hands/s, `EvEngine` can simulate **100,000 hands (~1.6M decisions) in under 60 seconds**. Because the simulator has full ground truth at hand end (while keeping the engine strictly public-info at decision time), we can extract millions of labeled training samples for free:
- `P(actor wins | def, acc, liveWall, openMelds, shapeClass)` and `E[final score | features]`
- `P(opp is tenpai | oppMelds, liveWall, riverLen, ...)`
- `E[opp win value | oppMelds, lockedPoints, flushSuit, openPungs, ...]`
- `P(tile is opp winning wait | oppTenpai, tileType, remaining, kabe, oppDiscarded, flushSuit, oppAllPungs, ...)`

**Design direction:**
1. Add an offline calibration data-dumper (e.g. a separate CLI mode or scratch tool, keeping `EvEngine` clean and zero-overhead) that logs public features + hand-end ground truth from self-play (`ev-v3` vs `ev-v3` and `ev-v3` vs `default`).
2. Fit compact lookup tables / logistic regression / small linear models for:
   - `completionProbability` & `tenpaiWinProbability`
   - `analyzeOpponents` tenpai probability & expected hand value
   - `discardDanger` per-tile deal-in probability
3. Run joint black-box optimization (**SPSA** or **CMA-ES**) over the remaining ~15–25 high-level policy parameters (`denialBonus`, `dangerWeight`, fold thresholds, open penalties, pattern weights) directly on paired 4-round games vs `default` (and self-play to avoid overfitting `default`).

**Expected gain:** +20 to +50 Elo, and crucially makes Sections 2.1 and 2.2 calibrate onto the same true point scale.  
**CPU risk:** Zero or **faster** (fitted tables/dot-products can replace branched floating-point heuristics).

---

### 2.4 Call-Tempo, Open-Hand Speed & Defensive Flexibility Pricing

**Current blind spots (`EvEngine.kt` lines 409–545, 705–731):**
- `completionProbability` uses one fixed formula (`effectiveDraws = min(liveWall * 0.34, 16.0)`) regardless of whether a hand can actually call:
  - A closed Seven Pairs or Concealed Triplets hand has **0% call acceleration** (draws only: `~0.25 * liveWall`).
  - An open All Pungs hand with 3 live pairs can pung from all 3 players (**~3× faster** per pair than self-drawing).
  - An open Flush / All Chows hand can chow from kamicha and pung value honors from all 3 players.
- `rankReact` compares `passEv` against `rawCallEv - openPenalty` without pricing:
  - **Turn-skip tempo:** punging from shimocha skips two opponents' draws; chowing from kamicha skips none.
  - **Defensive flexibility loss:** dropping from 13 concealed tiles to 10/7/4 shrinks your safe-tile pool if another player is building a big hand.
  - **Missing ZJ pattern credit:** `estimatePatternScore` omits or under-models Mixed/Pure Terminals, Winds (Small/Big 3/4 Winds), Three Similar Triplets, Consecutive Triplets, and `allowChickenHands == false` zero-score hands.

**Design direction:**
- Split acceptance in `completionProbability` (or add a lightweight `callableFactor`) between self-draw-only hands and open/callable shapes (pairs of live tiles when going All Pungs / value honors, open-ended shapes when open).
- Add a threat-scaled exposure penalty in `rankReact` when exposing a 2nd/3rd meld against a dangerous table.

**Expected gain:** +10 to +25 Elo.  
**CPU risk:** Negligible.

---

### 2.5 4-Round Match-Score Awareness *(Lower Priority)*

**Current blind spot:** `EvEngine` never reads `state.scores` or how many hands remain in the 16-hand match.

**Design direction:**
- Keep normal EV play in Rounds 1–3 (East/South/West) and early North.
- In the final 3–4 hands (North round), scale `dangerWeight`, `denialBonus`, and high-value pattern preference based on score gap to the target placement:
  - **Comfortable lead:** increase `dangerWeight` (avoid `>25` deal-ins) and favor fast low-point hand endings.
  - **Large deficit:** reduce cheap-hand `denialBonus` and boost high-value patterns (Flush, All Pungs, Seven Pairs, Dragons) so the bot does not lock in a loss with a 5-point hand.

**Expected gain:** +10 to +25 Elo in 4-round match win rate (smaller impact on raw pts/game).  
**CPU risk:** Zero (a few scalar adjustments once per decision).

---

## 3. Tier 2 — Paradigm Shift (Higher Ceiling, Higher Engineering Cost)

### 3.1 Compact Neural Network Trained via Self-Play RL (Suphx / Mortal / LuckyJ Style)

**Why this is the only path to +250 to +500+ Elo:**  
Strong mahjong play requires jointly reading all 3 opponents' full discard sequences (including order and timing), meld order, subtle hand synergies, safe-tile stock, and Zung Jung's nonlinear `>25` liability rule. Hand-crafted rules hit a combinatorial wall trying to express those interactions; a compact neural network learns them end-to-end.

**Practical path tailored to `zj-app`:**
1. **Fast data generation:** Use our ~1,850 hands/s Kotlin simulator to generate millions of labeled states from `ev-v3` self-play for supervised warm-start (policy + value heads, plus auxiliary heads for opponent tenpai & deal-in risk).
2. **Self-play RL refinement:** Train externally in Python/PyTorch (PPO / A2C / Deep Monte Carlo) with a compact architecture (e.g., 1D-CNN over 34 tile channels + MLP, ~50k–200k parameters) so inference fits in a few hundred KB of weights.
3. **Pure-Kotlin inference:** Export quantized INT8 or FP32 flat arrays loaded directly in Kotlin with zero native dependencies (runs on JVM and TeaVM/web). Typical CPU cost: ~0.1–0.4 ms/decision (~200–500 hands/s), or even faster if used as a fast 1-ply policy/value evaluator without hand-crafted loops.

---

## 4. Not Recommended

- **Monte Carlo Rollouts / PIMC (Perfect Information Monte Carlo):** Sampling $K$ hidden opponent hands and simulating rollouts typically costs 20–100× CPU (dropping throughput from ~1,850 hands/s to ~20–80 hands/s) while suffering from strategy fusion and uninformative uniform sampling of opponent hands. Poor Elo-per-CPU trade-off compared to exact 1-shanten analytical expectation (2.1) or learned evaluators (2.3 / 3.1).

---

## 5. Recommended Execution Order & Acceptance Gates

If continuing on the pure-Kotlin CPU path (Tier 1), the recommended order is:

1. **Phase A — Empirical Calibration (2.3):** Build the offline self-play stats collector first. It immediately exposes where current `completionProbability`, `estimatePatternScore`, `analyzeOpponents`, and `discardDanger` are miscalibrated, and gives ground-truth data to inform Phases B and C.
2. **Phase B — Exact 1-Shanten 2-Step EV (2.1):** Implement incremental 2-step `def == 1` evaluation with `DiscardContext` reuse, benchmarked for both Elo and `hands/s`.
3. **Phase C — True Push/Fold + Tile-Reading Defense (2.2):** Add kabe/suji/all-pungs-aware danger features and unlock folding from `def <= 1` and late wall against high-value threats.
4. **Phase D — Call-Tempo & Joint Tuning (2.4 + 2.3 SPSA):** Add callable-speed and defensive-flexibility pricing in `rankReact`, then run a joint parameter optimization pass.
5. **Phase E — Optional Match-Score Awareness (2.5) or Tier 2 Compact NN (3.1):** Depending on target Elo vs engineering budget.

### Acceptance gates for every phase
- Paired **4-round** battle against `default` (`>= 2,000` games for screening, `>= 5,000` games for merge).
- Statistically significant Elo gain (or clear speed gain at parity Elo), verified with 95% CI.
- Explicit throughput check (`hands/s` and `games/s`) — no change merges without measuring its CPU cost.
- Existing `:core:test` suite green.
