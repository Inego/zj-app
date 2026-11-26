package inego.zungjunggame.engines

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.Deficiency
import inego.zungjunggame.engine.DeficiencyFast
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.HuCheck
import inego.zungjunggame.engine.NUM_CHOW_TYPES
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engine.Tiles
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Tunable parameters for [EvEngine], a next-generation Zung Jung expected-value policy.
 *
 * Key differences from [DefaultEngine]:
 * - Replaces the unconditional linear flush bias (`6 * maxSuit - 6 * otherSuited`, which
 *   penalized off-suit tiles harder than isolated honors even in balanced 3-suit hands)
 *   with gated flush potential that only activates when a flush is genuinely reachable.
 * - Evaluates exact winning wait scores via [Scoring] at tenpai (`deficiency == 0`).
 * - Estimates concealed and mixed pattern potential (All Simples, All Chows, Value Honors,
 *   Three Similar Sequences, Pure Double Chow, Nine-Tile Straight, All Pungs, Seven Pairs,
 *   Concealed Triplets, Half/Full Flush) for `deficiency >= 1`.
 * - Ranks moves by unified expected value (`P(win) * (3 * E[score] + denial) - danger`)
 *   instead of strict lexicographic shanten, enabling early-wall value building while
 *   converging to speed in the late wall.
 * - Evaluates call reactions after choosing the best post-call discard (apples-to-apples
 *   comparison against `Pass`).
 * - Applies public-information opponent danger penalties (especially against open flushes
 *   and multi-meld hands under Zung Jung's >25 discard liability rule).
 */
data class EvEngineConfig(
    /** Value of ending the hand to deny opponents' expected win (in net score units). */
    val denialBonus: Double = 16.0,
    /** Weight on shape quality tie-breaker (scaled into EV space). */
    val shapeWeight: Double = 0.25,
    /** Weight on opponent discard-danger penalty. */
    val dangerWeight: Double = 1.0,
    /** Extra EV bonus for declaring a kong that preserves or improves deficiency. */
    val kongBonus: Double = 8.0,
) {
    companion object {
        fun defaults(): EvEngineConfig = EvEngineConfig()
    }
}

/**
 * Expected-value playing engine prototype (`v3` / `ev`).
 *
 * Strictly observes only public table information (own hand, all players' exposed melds and
 * rivers, unseen tile counts, live wall size, seat winds). Never inspects opponents' concealed
 * hands or hidden wall order. Deterministic with no RNG.
 */
class EvEngine(
    private val config: EvEngineConfig = EvEngineConfig.defaults(),
) : PlayingEngine {

    private val trialHand = PlayerState()
    private val postCallHand = PlayerState()
    private val acceptBuf = BooleanArray(NUM_TILE_TYPES)
    private val discardDefs = IntArray(NUM_TILE_TYPES)
    private val postCallDefs = IntArray(NUM_TILE_TYPES)
    private val suitCounts = IntArray(3)
    private val honorCounts = IntArray(7)
    private val openSuitCounts = IntArray(3)
    private val suitedTripletPresent = IntArray(27)
    private val oppThreats = DoubleArray(NUM_PLAYERS)
    private val oppFlushSuit = IntArray(NUM_PLAYERS)
    private val oppExpectedValue = DoubleArray(NUM_PLAYERS)
    private val oppDiscarded = Array(NUM_PLAYERS) { BooleanArray(NUM_TILE_TYPES) }
    private val chowPresence = IntArray(NUM_CHOW_TYPES)
    private val bestIndicesBuf = IntArray(64)
    private val viableCallIndices = IntArray(16)
    private val kongWork = GameState()

    override fun name(): String = "ev-v3"

    override fun clone(): PlayingEngine = EvEngine(config)

    override fun rank(state: GameState, choices: ChoiceList): IntArray {
        check(!choices.isEmpty())

        // Always take the highest-scoring legal Hu.
        for ((kind) in choices) {
            if (kind == ChoiceKind.Hu) {
                return allBestHuIndices(choices)
            }
        }

        val actor = state.currentPlayer
        val hand = state.players[actor]
        val remaining = state.unknownTileCountsByPlayer[actor]
        val seatWind = state.seatWindTile(actor)
        val liveWall = state.liveWallSize

        if (state.decisionType == DecisionType.ReactToDiscard) {
            return rankReact(
                state = state,
                actor = actor,
                hand = hand,
                remaining = remaining,
                discarded = state.lastDiscarded,
                seatWind = seatWind,
                liveWall = liveWall,
                choices = choices,
            )
        }

        analyzeOpponents(state, actor, liveWall)
        return rankActOnHand(
            state = state,
            actor = actor,
            hand = hand,
            remaining = remaining,
            seatWind = seatWind,
            liveWall = liveWall,
            choices = choices,
        )
    }

    private fun rankActOnHand(
        state: GameState,
        actor: Int,
        hand: PlayerState,
        remaining: IntArray,
        seatWind: Int,
        liveWall: Int,
        choices: ChoiceList,
    ): IntArray {
        var needsKongWork = false
        var hasDiscards = false
        for ((kind) in choices) {
            if (kind == ChoiceKind.Discard) hasDiscards = true
            else if (kind == ChoiceKind.ConcealedKong || kind == ChoiceKind.PromoteKong) {
                needsKongWork = true
            }
        }

        // Phase 1: compute exact deficiency for every discard in one incremental sweep.
        var minDef = 99
        if (hasDiscards || needsKongWork) {
            DeficiencyFast.discardDeficienciesFast(hand, discardDefs)
            for (i in 0 until choices.size) {
                val c = choices[i]
                if (c.kind == ChoiceKind.Discard) {
                    val t = c.tile()
                    if (hand.concealed[t] > 0) {
                        val d = discardDefs[t]
                        if (d < minDef) minDef = d
                    }
                }
            }
        }

        val work = if (needsKongWork) {
            kongWork.copyFrom(state)
            kongWork
        } else {
            null
        }

        var bestEv = Double.NEGATIVE_INFINITY
        var bestCount = 0
        val bestIndices = if (choices.size <= bestIndicesBuf.size) bestIndicesBuf else IntArray(choices.size)

        // Copy hand once and mutate concealed[tile] in place across all discards.
        trialHand.copyFrom(hand)
        trialHand.activeConcealedTileCount = -1
        val openMelds = Deficiency.countOpenMelds(trialHand)
        val lockedBase = if (openMelds == 0) 0 else lockedPatternPoints(trialHand, seatWind)
        val eastSeat = state.eastSeat
        val allowChicken = state.allowChickenHands

        // Phase 2a: evaluate all minDef discards first to establish a tight bestEv lower bound.
        for (i in 0 until choices.size) {
            val choice = choices[i]
            if (choice.kind != ChoiceKind.Discard) continue
            val tile = choice.tile()
            if (hand.concealed[tile] <= 0) continue
            val def = discardDefs[tile]
            if (def != minDef) continue

            --trialHand.concealed[tile]
            val handEv = evaluate13TileHandKnownDef(
                hand = trialHand,
                remaining = remaining,
                actor = actor,
                eastSeat = eastSeat,
                seatWind = seatWind,
                liveWall = liveWall,
                allowChickenHands = allowChicken,
                def = def,
                openMelds = openMelds,
                lockedBase = lockedBase,
            )
            ++trialHand.concealed[tile]

            val ev = handEv - config.dangerWeight * discardDanger(tile, remaining, actor)
            if (ev > bestEv + EV_EPS) {
                bestEv = ev
                bestIndices[0] = i
                bestCount = 1
            } else if (ev >= bestEv - EV_EPS) {
                bestIndices[bestCount++] = i
            }
        }

        // Phase 2b: branch-and-bound on (minDef + 1) discards for early/mid-wall pattern building.
        // Never waste acceptance sweeps on def >= minDef + 2 or late-wall shanten regressions.
        val allowPlusOne = liveWall > 12 && !(minDef == 0 && liveWall <= 20)
        if (allowPlusOne && minDef < 98) {
            val plusOneDef = minDef + 1
            val maxProb = maxCompletionProbability(plusOneDef, liveWall)
            val maxAccTie = 0.015 * 48.0

            for (i in 0 until choices.size) {
                val choice = choices[i]
                if (choice.kind != ChoiceKind.Discard) continue
                val tile = choice.tile()
                if (hand.concealed[tile] <= 0) continue
                if (discardDefs[tile] != plusOneDef) continue

                val dangerCost = config.dangerWeight * discardDanger(tile, remaining, actor)
                --trialHand.concealed[tile]
                val estScore = estimatePatternScore(trialHand, seatWind, remaining, plusOneDef, openMelds, lockedBase)
                val shape = shapeQuality(trialHand, seatWind, remaining)
                val winValue = 3.0 * estScore + config.denialBonus
                val upperEv = maxProb * winValue + config.shapeWeight * shape + maxAccTie - dangerCost
                if (upperEv <= bestEv + EV_EPS) {
                    ++trialHand.concealed[tile]
                    continue
                }
                val acc = DeficiencyFast.acceptanceCountFast(trialHand, remaining, plusOneDef)
                ++trialHand.concealed[tile]

                val winProb = completionProbability(plusOneDef, acc, liveWall)
                val ev = winProb * winValue + config.shapeWeight * shape + 0.015 * acc - dangerCost
                if (ev > bestEv + EV_EPS) {
                    bestEv = ev
                    bestIndices[0] = i
                    bestCount = 1
                } else if (ev >= bestEv - EV_EPS) {
                    bestIndices[bestCount++] = i
                }
            }
        }

        // Phase 2c: rare non-discard actions (Keep, ConcealedKong, PromoteKong).
        for (i in 0 until choices.size) {
            val choice = choices[i]
            val ev = when (choice.kind) {
                ChoiceKind.Keep -> {
                    bestDiscardEvFromHand(
                        hand = hand,
                        remaining = remaining,
                        actor = actor,
                        eastSeat = eastSeat,
                        seatWind = seatWind,
                        liveWall = liveWall,
                        allowChickenHands = allowChicken,
                        withDanger = true,
                        defBuf = discardDefs,
                    )
                }
                ChoiceKind.ConcealedKong, ChoiceKind.PromoteKong -> {
                    evaluateKong(
                        work = work!!,
                        actor = actor,
                        choice = choice,
                        baseBestDef = minDef,
                        seatWind = seatWind,
                        liveWall = liveWall,
                    )
                }
                else -> continue
            }

            if (ev > bestEv + EV_EPS) {
                bestEv = ev
                bestIndices[0] = i
                bestCount = 1
            } else if (ev >= bestEv - EV_EPS) {
                bestIndices[bestCount++] = i
            }
        }

        if (bestCount == 0) return intArrayOf(0)
        return bestIndices.copyOf(bestCount)
    }

    private fun evaluateKong(
        work: GameState,
        actor: Int,
        choice: Choice,
        baseBestDef: Int,
        seatWind: Int,
        liveWall: Int,
    ): Double {
        val undo = work.applyChoiceWithUndo(choice)
        val afterHand = work.players[actor]
        val afterRem = work.unknownTileCountsByPlayer[actor]
        val afterDef = DeficiencyFast.handDeficiencyFast(afterHand)
        val openMelds = Deficiency.countOpenMelds(afterHand)
        val lockedBase = if (openMelds == 0) 0 else lockedPatternPoints(afterHand, seatWind)
        val afterEv = evaluate13TileHandKnownDef(
            hand = afterHand,
            remaining = afterRem,
            actor = actor,
            eastSeat = work.eastSeat,
            seatWind = seatWind,
            liveWall = max(0, liveWall - 1),
            allowChickenHands = work.allowChickenHands,
            def = afterDef,
            openMelds = openMelds,
            lockedBase = lockedBase,
        )
        work.undoChoice(undo)

        // PromoteKong risks Robbing the Kong; require non-worsening deficiency.
        if (afterDef > baseBestDef) {
            return afterEv - 15.0
        }
        return afterEv + config.kongBonus
    }

    private fun rankReact(
        state: GameState,
        actor: Int,
        hand: PlayerState,
        remaining: IntArray,
        discarded: Int,
        seatWind: Int,
        liveWall: Int,
        choices: ChoiceList,
    ): IntArray {
        var passIndex = -1
        for (i in 0 until choices.size) {
            if (choices[i].kind == ChoiceKind.Pass) {
                passIndex = i
                break
            }
        }
        if (passIndex < 0) return intArrayOf(0)

        // Phase 1: fast deficiency gate on each claim BEFORE opponent analysis or pass acceptance.
        // Any post-call discard has def >= def(postCallHand), so calls with callDef > passDef
        // strictly worsen shanten while exposing the hand and can be pruned immediately.
        val passDef = DeficiencyFast.handDeficiencyFast(hand)
        var viableCount = 0
        for (i in 0 until choices.size) {
            val kind = choices[i].kind
            if (kind != ChoiceKind.Chow && kind != ChoiceKind.Pung && kind != ChoiceKind.Kong) {
                continue
            }
            postCallHand.copyFrom(hand)
            if (!applyCallLocally(postCallHand, choices[i], discarded)) continue
            val callDef = DeficiencyFast.handDeficiencyFast(postCallHand)
            if (callDef <= passDef) {
                viableCallIndices[viableCount++] = i
            }
        }
        if (viableCount == 0) {
            return intArrayOf(passIndex)
        }

        // Phase 2: at least one non-worsening call exists — run full apples-to-apples EV comparison.
        analyzeOpponents(state, actor, liveWall)
        val openMelds = Deficiency.countOpenMelds(hand)
        val lockedBase = if (openMelds == 0) 0 else lockedPatternPoints(hand, seatWind)
        val passEv = evaluate13TileHandKnownDef(
            hand = hand,
            remaining = remaining,
            actor = actor,
            eastSeat = state.eastSeat,
            seatWind = seatWind,
            liveWall = liveWall,
            allowChickenHands = state.allowChickenHands,
            def = passDef,
            openMelds = openMelds,
            lockedBase = lockedBase,
        )

        var bestEv = passEv
        var bestCount = 1
        val bestIndices = if (choices.size <= bestIndicesBuf.size) bestIndicesBuf else IntArray(choices.size)
        bestIndices[0] = passIndex

        val wasClosed = openMelds == 0
        val earlyFactor = min(liveWall / 55.0, 1.0)

        for (v in 0 until viableCount) {
            val i = viableCallIndices[v]
            val choice = choices[i]
            val kind = choice.kind

            postCallHand.copyFrom(hand)
            if (!applyCallLocally(postCallHand, choice, discarded)) continue

            val callEv = if (kind == ChoiceKind.Kong) {
                val def = DeficiencyFast.handDeficiencyFast(postCallHand)
                val postOpen = openMelds + 1
                val postLocked = lockedPatternPoints(postCallHand, seatWind)
                val baseEv = evaluate13TileHandKnownDef(
                    hand = postCallHand,
                    remaining = remaining,
                    actor = actor,
                    eastSeat = state.eastSeat,
                    seatWind = seatWind,
                    liveWall = max(0, liveWall - 1),
                    allowChickenHands = state.allowChickenHands,
                    def = def,
                    openMelds = postOpen,
                    lockedBase = postLocked,
                )
                if (def <= passDef) baseEv + config.kongBonus * 0.6 else baseEv - 10.0
            } else {
                // Chow/Pung leaves a 14-tile-equivalent hand: compare after the best post-call discard!
                val rawCallEv = bestDiscardEvFromHand(
                    hand = postCallHand,
                    remaining = remaining,
                    actor = actor,
                    eastSeat = state.eastSeat,
                    seatWind = seatWind,
                    liveWall = liveWall,
                    allowChickenHands = state.allowChickenHands,
                    withDanger = true,
                    defBuf = postCallDefs,
                )
                val openPenalty = if (wasClosed) {
                    (if (kind == ChoiceKind.Chow) 2.2 else 1.2) * earlyFactor
                } else {
                    0.0
                }
                rawCallEv - openPenalty
            }

            if (callEv > bestEv + EV_EPS) {
                bestEv = callEv
                bestIndices[0] = i
                bestCount = 1
            } else if (callEv >= bestEv - EV_EPS) {
                bestIndices[bestCount++] = i
            }
        }

        val out = bestIndices.copyOf(bestCount)
        out.sort()
        return out
    }

    private fun bestDiscardEvFromHand(
        hand: PlayerState,
        remaining: IntArray,
        actor: Int,
        eastSeat: Int,
        seatWind: Int,
        liveWall: Int,
        allowChickenHands: Boolean,
        withDanger: Boolean,
        defBuf: IntArray,
    ): Double {
        DeficiencyFast.discardDeficienciesFast(hand, defBuf)
        var minDef = 99
        for (t in 0 until NUM_TILE_TYPES) {
            if (hand.concealed[t] > 0 && defBuf[t] < minDef) {
                minDef = defBuf[t]
            }
        }
        if (minDef >= 99) return Double.NEGATIVE_INFINITY

        trialHand.copyFrom(hand)
        trialHand.activeConcealedTileCount = -1
        val openMelds = Deficiency.countOpenMelds(trialHand)
        val lockedBase = if (openMelds == 0) 0 else lockedPatternPoints(trialHand, seatWind)

        var best = Double.NEGATIVE_INFINITY
        for (tile in 0 until NUM_TILE_TYPES) {
            if (hand.concealed[tile] <= 0 || defBuf[tile] != minDef) continue
            --trialHand.concealed[tile]
            var ev = evaluate13TileHandKnownDef(
                hand = trialHand,
                remaining = remaining,
                actor = actor,
                eastSeat = eastSeat,
                seatWind = seatWind,
                liveWall = liveWall,
                allowChickenHands = allowChickenHands,
                def = minDef,
                openMelds = openMelds,
                lockedBase = lockedBase,
            )
            ++trialHand.concealed[tile]
            if (withDanger) {
                ev -= config.dangerWeight * discardDanger(tile, remaining, actor)
            }
            if (ev > best) best = ev
        }
        return best
    }

    /**
     * Core unified expected-value evaluator for a 13-tile-equivalent [hand] whose
     * deficiency [def], [openMelds], and [lockedBase] are already known.
     */
    private fun evaluate13TileHandKnownDef(
        hand: PlayerState,
        remaining: IntArray,
        actor: Int,
        eastSeat: Int,
        seatWind: Int,
        liveWall: Int,
        allowChickenHands: Boolean,
        def: Int,
        openMelds: Int,
        lockedBase: Int,
    ): Double {
        if (def <= 0) {
            return evaluateTenpai(hand, remaining, actor, eastSeat, liveWall, allowChickenHands, openMelds)
        }

        val acc = DeficiencyFast.acceptanceCountFast(hand, remaining, def)
        val estScore = estimatePatternScore(hand, seatWind, remaining, def, openMelds, lockedBase)
        val winProb = completionProbability(def, acc, liveWall)
        val winValue = 3.0 * estScore + config.denialBonus
        val shape = shapeQuality(hand, seatWind, remaining)

        // Small acceptance tie-breaker ensures monotonic preference for wider waits even
        // when probabilities are very small (high def / very late wall).
        return winProb * winValue + config.shapeWeight * shape + 0.015 * acc
    }

    /**
     * Exact tenpai (`deficiency == 0`) expected value using [HuCheck] to filter winning
     * waits before calling [Scoring.computeHandScoreDetails].
     */
    private fun evaluateTenpai(
        hand: PlayerState,
        remaining: IntArray,
        actor: Int,
        eastSeat: Int,
        liveWall: Int,
        allowChickenHands: Boolean,
        openMelds: Int,
    ): Double {
        DeficiencyFast.acceptanceTiles(hand, remaining, 0, acceptBuf)
        val meldsNeeded = max(0, 4 - openMelds)
        val isClosed = openMelds == 0
        val counts = hand.concealed
        var totalOuts = 0
        var weightedWinValue = 0.0

        for (y in 0 until NUM_TILE_TYPES) {
            if (!acceptBuf[y]) continue
            val avail = remaining[y]
            if (avail <= 0) continue

            ++counts[y]
            val isWin = HuCheck.canDecompose(counts, meldsNeeded) ||
                (isClosed && (HuCheck.isSevenPairsHand(counts) || HuCheck.isThirteenTerminalsHand(counts)))
            if (isWin) {
                val score = Scoring.computeHandScoreDetails(
                    ps = hand,
                    playerIndex = actor,
                    eastSeat = eastSeat,
                    allowChickenHands = allowChickenHands,
                ).totalScore
                if (score > 0) {
                    totalOuts += avail
                    weightedWinValue += avail * (3.0 * score + config.denialBonus)
                }
            }
            --counts[y]
        }

        if (totalOuts == 0) {
            // Dead / unscorable tenpai: treat as worse than a live 1-shanten hand.
            return 0.05
        }

        val avgWinValue = weightedWinValue / totalOuts
        val pWin = tenpaiWinProbability(totalOuts, liveWall)
        return pWin * avgWinValue + 0.02 * totalOuts
    }

    private fun maxCompletionProbability(def: Int, liveWall: Int): Double {
        if (liveWall <= 0) return 0.0
        val postTenpaiWin = 0.15 + 0.35 * min(liveWall / 45.0, 1.0)
        if (def == 1) return postTenpaiWin
        val wallFactor = (liveWall / 68.0).coerceIn(0.06, 0.50)
        var discount = 1.0
        for (k in 2..def) {
            discount *= wallFactor
        }
        return postTenpaiWin * discount
    }

    /**
     * Probability of winning from tenpai (`def == 0`) with [outs] unseen winning tiles
     * and [liveWall] tiles remaining in the live wall.
     */
    private fun tenpaiWinProbability(outs: Int, liveWall: Int): Double {
        if (outs <= 0) return 0.0
        val unseenPool = (liveWall + 39).coerceAtLeast(14).toDouble()
        // All 4 seats reveal tiles that can trigger Hu (self-draw or discard claim).
        val horizon = min(liveWall.toDouble() + 2.0, 26.0)
        return 1.0 - exp(-outs.toDouble() * horizon / unseenPool)
    }

    /**
     * Approximate win probability from `def >= 1` given [acceptance] unseen improving tiles
     * and [liveWall] tiles left.
     */
    private fun completionProbability(
        def: Int,
        acceptance: Int,
        liveWall: Int,
    ): Double {
        if (acceptance <= 0 || liveWall <= 0) return 0.0
        val unseenPool = (liveWall + 39).coerceAtLeast(14).toDouble()
        // Own draws (~liveWall / 4) plus call opportunities.
        val effectiveDraws = min(liveWall * 0.34, 16.0)
        val stepAdvance = 1.0 - exp(-acceptance.toDouble() * effectiveDraws / unseenPool)

        // Expected tenpai win rate once reached (~45% early, lower late).
        val postTenpaiWin = (0.15 + 0.35 * min(liveWall / 45.0, 1.0))

        if (def == 1) {
            return stepAdvance * postTenpaiWin
        }

        // Each additional shanten step multiplies by a wall-dependent discount so early in
        // the wall big hands can compete across 1 shanten, while late in the wall speed wins.
        val wallFactor = (liveWall / 68.0).coerceIn(0.06, 0.50)
        var discount = 1.0
        for (k in 2..def) {
            discount *= wallFactor
        }
        return stepAdvance * postTenpaiWin * discount
    }

    /**
     * Fast O(34) expected pattern score estimate for a `def >= 1` hand, accounting for both
     * locked melds and **concealed / developing** Zung Jung patterns.
     */
    private fun estimatePatternScore(
        ps: PlayerState,
        seatWind: Int,
        remaining: IntArray,
        def: Int,
        openMelds: Int,
        lockedBase: Int,
    ): Double {
        // 1. Strictly locked open/kong points (precomputed once per decision; 0 when closed)
        var score = lockedBase.toDouble()

        val isClosed = openMelds == 0
        if (isClosed) {
            score += 5.0 // Concealed Hand (1.2)
        }

        // Gather suit/honor/terminal/triplet/pair/open-meld summaries in one pass.
        suitCounts[0] = 0
        suitCounts[1] = 0
        suitCounts[2] = 0
        openSuitCounts[0] = 0
        openSuitCounts[1] = 0
        openSuitCounts[2] = 0
        honorCounts.fill(0)

        var openHonors = 0
        var openTainted = 0
        var concealedTainted = 0
        var openChowTotal = 0
        var openPungKongTotal = 0
        var declaredConcealedKongs = 0
        var concealedTriplets = 0
        var totalTriplets = 0
        var livePairs = 0

        val concealed = ps.concealed
        val pungsKongs = ps.pungsKongs
        for (t in 0 until NUM_TILE_TYPES) {
            val c = concealed[t]
            val pk = if (isClosed) PlayerState.PK_NONE else pungsKongs[t]

            if (pk != PlayerState.PK_NONE) {
                openPungKongTotal++
                totalTriplets++
                if (pk == PlayerState.PK_CONCEALED_KONG) declaredConcealedKongs++
                if (t < 27) {
                    val s = t / 9
                    suitCounts[s] += 3
                    openSuitCounts[s] += 3
                    val r = t % 9
                    if (r == 0 || r == 8) openTainted += 3
                } else {
                    honorCounts[t - 27] += 3
                    openHonors += 3
                    openTainted += 3
                }
            }

            if (c > 0) {
                if (t < 27) {
                    suitCounts[t / 9] += c
                    val r = t % 9
                    if (r == 0 || r == 8) concealedTainted += c
                } else {
                    honorCounts[t - 27] += c
                    concealedTainted += c
                }

                if (c >= 3) {
                    concealedTriplets++
                    totalTriplets++
                } else if (c == 2) {
                    if (remaining[t] >= 1) livePairs++
                }
            }
        }

        if (!isClosed) {
            val openChows = ps.openChows
            for (ci in 0 until NUM_CHOW_TYPES) {
                val n = openChows[ci]
                if (n <= 0) continue
                openChowTotal += n
                val s = ci / 7
                val r = ci % 7
                suitCounts[s] += 3 * n
                openSuitCounts[s] += 3 * n
                if (r == 0 || r == 6) openTainted += n
            }
        }

        // 2. Concealed Value Honors (3.1: +10 each, not already in pungsKongs)
        var dragonSets = 0
        var dragonPairs = 0
        for (d in 0 until 3) {
            val t = Tiles.RED + d
            if (!isClosed && pungsKongs[t] != PlayerState.PK_NONE) {
                dragonSets++
            } else {
                val c = concealed[t]
                if (c >= 3) {
                    score += 10.0
                    dragonSets++
                } else if (c == 2) {
                    val rem = remaining[t]
                    score += when {
                        rem >= 2 -> 6.5
                        rem == 1 -> 3.0
                        else -> 0.0
                    }
                    dragonPairs++
                }
            }
        }
        // Seat wind (if not already in pungsKongs)
        if (isClosed || pungsKongs[seatWind] == PlayerState.PK_NONE) {
            val c = concealed[seatWind]
            if (c >= 3) {
                score += 10.0
            } else if (c == 2) {
                val rem = remaining[seatWind]
                score += when {
                    rem >= 2 -> 6.5
                    rem == 1 -> 3.0
                    else -> 0.0
                }
            }
        }
        // Small / Big Three Dragons (3.2.1 +40 / 3.2.2 +130)
        if (dragonSets == 2 && dragonPairs >= 1) {
            score += 22.0
        } else if (dragonSets == 1 && dragonPairs == 2) {
            score += 8.0
        }

        // 3. Concealed Triplets (4.2: 2 -> +5, 3 -> +30, 4 -> +125)
        val totalConcealedTriplets = concealedTriplets + declaredConcealedKongs
        val locked42 = when {
            declaredConcealedKongs >= 4 -> 125
            declaredConcealedKongs == 3 -> 30
            declaredConcealedKongs == 2 -> 5
            else -> 0
        }
        val est42 = when {
            totalConcealedTriplets >= 4 -> 115.0
            totalConcealedTriplets == 3 -> 28.0
            totalConcealedTriplets == 2 -> 4.5
            else -> 0.0
        }
        if (est42 > locked42) score += (est42 - locked42)

        // 4. All Simples (1.1: +5)
        var simplesBonus = 0.0
        if (openTainted == 0) {
            simplesBonus = when (concealedTainted) {
                0 -> 5.0
                1 -> 2.5
                2 -> 0.7
                else -> 0.0
            }
            score += simplesBonus
        }

        // 5. All Chows (1.3: +5) — no pungs/kongs, no value-honor eyes
        if (openPungKongTotal == 0 && concealedTriplets == 0) {
            var totalHonors = 0
            for (h in honorCounts) totalHonors += h
            if (totalHonors == 0) {
                score += 3.5
            } else if (totalHonors == 1) {
                score += 1.5
            }
        }

        // 6. Gated Flush Potential: Mixed One Suit (2.2.1 +40) / Pure One Suit (2.2.2 +80)
        var flushBonus = 0.0
        var openSuitCountNonZero = 0
        var forcedSuit = -1
        for (s in 0 until 3) {
            if (openSuitCounts[s] > 0) {
                openSuitCountNonZero++
                forcedSuit = s
            }
        }
        if (openSuitCountNonZero <= 1) {
            val targetSuit = if (forcedSuit >= 0) {
                forcedSuit
            } else {
                var bestS = 0
                if (suitCounts[1] > suitCounts[bestS]) bestS = 1
                if (suitCounts[2] > suitCounts[bestS]) bestS = 2
                bestS
            }
            val suitedTotal = suitCounts[0] + suitCounts[1] + suitCounts[2]
            val maxSuit = suitCounts[targetSuit]
            val otherSuited = suitedTotal - maxSuit
            var totalHonors = 0
            for (h in honorCounts) totalHonors += h

            val pureCredit = if (openHonors == 0) {
                when (otherSuited + totalHonors) {
                    0 -> 76.0
                    1 -> 44.0
                    2 -> 21.0
                    3 -> 8.5
                    4 -> 2.5
                    else -> 0.0
                }
            } else {
                0.0
            }
            val mixedCredit = if (totalHonors > 0) {
                when (otherSuited) {
                    0 -> 38.0
                    1 -> 20.0
                    2 -> 8.0
                    3 -> 2.0
                    else -> 0.0
                }
            } else {
                0.0
            }
            flushBonus = max(pureCredit, mixedCredit)
            score += flushBonus
        }

        // 7. All Pungs (2.1: +30)
        if (openChowTotal == 0) {
            score += when {
                totalTriplets >= 4 -> 30.0
                totalTriplets == 3 && livePairs >= 1 -> 20.0
                totalTriplets == 2 && livePairs >= 2 -> 10.5
                totalTriplets == 1 && livePairs >= 3 -> 4.5
                totalTriplets == 0 && livePairs >= 4 -> 2.0
                else -> 0.0
            }
        }

        // 8. Sequence Theme Patterns: Three Similar Sequences (6.1 +35),
        //    Pure Double Chow (5.1.1 +10), Nine-Tile Straight (7.1 +40).
        score += estimateSequencePatterns(ps, remaining, openChowTotal > 0)

        // 9. Seven Pairs (8.1: +30, closed only — stacks with Concealed, All Simples, Flush)
        if (isClosed) {
            val sp7 = Deficiency.sevenPairsDeficiency(ps.concealed)
            if (sp7 <= def + 1) {
                val sp7Base = when (sp7) {
                    0 -> 30.0
                    1 -> 14.0
                    2 -> 4.5
                    else -> 0.0
                }
                if (sp7Base > 0.0) {
                    val sp7Score = sp7Base + 5.0 + simplesBonus + flushBonus
                    if (sp7Score > score) {
                        score = sp7Score
                    }
                }
            }
        }

        // Chicken-hand floor when patternless wins are allowed.
        return max(score, 1.0)
    }

    /**
     * Concealed + open sequence synergy: Three Similar Sequences (+35), Pure Double Chow (+10),
     * and Nine-Tile Straight (+40). Subtracts any portion already locked in open melds so
     * open patterns are never double-counted.
     */
    private fun estimateSequencePatterns(ps: PlayerState, remaining: IntArray, hasOpenChows: Boolean): Double {
        val c = ps.concealed
        val openChows = ps.openChows
        for (s in 0 until 3) {
            val suitBase = s * 9
            val chowBase = s * 7
            for (r in 0 until 7) {
                val ci = chowBase + r
                if (hasOpenChows && openChows[ci] > 0) {
                    chowPresence[ci] = 3
                    continue
                }
                val t0 = suitBase + r
                val h0 = if (c[t0] > 0) 1 else 0
                val h1 = if (c[t0 + 1] > 0) 1 else 0
                val h2 = if (c[t0 + 2] > 0) 1 else 0
                val sum = h0 + h1 + h2
                if (sum == 2) {
                    val missing = when {
                        h0 == 0 -> t0
                        h1 == 0 -> t0 + 1
                        else -> t0 + 2
                    }
                    chowPresence[ci] = if (remaining[missing] > 0) 2 else 1
                } else {
                    chowPresence[ci] = sum
                }
            }
        }

        var bonus = 0.0

        // 6.1 Three Similar Sequences (+35)
        var openHas3Sim = false
        var best3Sim = 0.0
        for (r in 0 until 7) {
            if (hasOpenChows && openChows[r] > 0 && openChows[7 + r] > 0 && openChows[14 + r] > 0) {
                openHas3Sim = true
                break
            }
            val p0 = chowPresence[r]
            val p1 = chowPresence[7 + r]
            val p2 = chowPresence[14 + r]
            val total = p0 + p1 + p2
            val minP = min(p0, min(p1, p2))
            val est = when {
                total == 9 -> 33.0
                total == 8 -> 17.0
                total == 7 && minP >= 2 -> 6.5
                total == 7 -> 2.5
                else -> 0.0
            }
            if (est > best3Sim) best3Sim = est
        }
        if (!openHas3Sim) bonus += best3Sim

        // 7.1 Nine-Tile Straight (+40)
        var openHasStraight = false
        var bestStraight = 0.0
        for (s in 0 until 3) {
            val base = s * 7
            if (hasOpenChows && openChows[base] > 0 && openChows[base + 3] > 0 && openChows[base + 6] > 0) {
                openHasStraight = true
                break
            }
            val p0 = chowPresence[base]
            val p1 = chowPresence[base + 3]
            val p2 = chowPresence[base + 6]
            val total = p0 + p1 + p2
            val minP = min(p0, min(p1, p2))
            val est = when {
                total == 9 -> 37.0
                total == 8 -> 18.0
                total == 7 && minP >= 2 -> 6.5
                total == 7 -> 2.5
                else -> 0.0
            }
            if (est > bestStraight) bestStraight = est
        }
        if (!openHasStraight) bonus += bestStraight

        // 5.1.1 Pure Double Chow (+10) — only add delta above already-locked open identical chows
        var maxOpenIdentical = 0
        if (hasOpenChows) {
            for (count in openChows) {
                if (count > maxOpenIdentical) maxOpenIdentical = count
            }
        }
        if (maxOpenIdentical < 2) {
            var bestDouble = 0.0
            for (s in 0 until 3) {
                val suitBase = s * 9
                val chowBase = s * 7
                for (r in 0 until 7) {
                    val openCount = if (hasOpenChows) openChows[chowBase + r] else 0
                    val t0 = suitBase + r
                    val c0 = c[t0]
                    val c1 = c[t0 + 1]
                    val c2 = c[t0 + 2]
                    val concealedComplete = min(c0, min(c1, c2))
                    val totalComplete = openCount + concealedComplete
                    val est = if (totalComplete >= 2) {
                        9.5
                    } else if (totalComplete == 1) {
                        val rem0 = if (c0 > concealedComplete) 1 else 0
                        val rem1 = if (c1 > concealedComplete) 1 else 0
                        val rem2 = if (c2 > concealedComplete) 1 else 0
                        if (rem0 + rem1 + rem2 >= 2) 4.0 else 0.0
                    } else {
                        0.0
                    }
                    if (est > bestDouble) bestDouble = est
                }
            }
            bonus += bestDouble
        }

        return bonus
    }

    /** Zero-allocation locked open/kong pattern points (matches [DefaultEngine.strictLockedPatternPoints]). */
    private fun lockedPatternPoints(ps: PlayerState, seatWind: Int): Int {
        var total = 0
        val pk = ps.pungsKongs
        val chows = ps.openChows

        // 3.1 Value Honor (stackable)
        if (pk[seatWind] != PlayerState.PK_NONE) total += 10
        var dragonSets = 0
        for (t in Tiles.RED..Tiles.WHITE) {
            if (pk[t] != PlayerState.PK_NONE) {
                total += 10
                ++dragonSets
            }
        }
        if (dragonSets >= 3) total += 130

        // 3.3.2 Big Three Winds / 3.3.4 Big Four Winds
        var windSets = 0
        for (t in Tiles.EAST..Tiles.NORTH) {
            if (pk[t] != PlayerState.PK_NONE) ++windSets
        }
        total += when {
            windSets >= 4 -> 400
            windSets == 3 -> 120
            else -> 0
        }

        var kongCount = 0
        var concealedKongCount = 0
        suitedTripletPresent.fill(0)
        for (t in 0 until NUM_TILE_TYPES) {
            val v = pk[t]
            if (v == PlayerState.PK_NONE) continue
            if (v == PlayerState.PK_OPEN_KONG || v == PlayerState.PK_CONCEALED_KONG) {
                ++kongCount
                if (v == PlayerState.PK_CONCEALED_KONG) ++concealedKongCount
            }
            if (t < 27) suitedTripletPresent[t] = 1
        }

        total += when {
            concealedKongCount >= 4 -> 125
            concealedKongCount == 3 -> 30
            concealedKongCount == 2 -> 5
            else -> 0
        }
        total += when {
            kongCount >= 4 -> 480
            kongCount == 3 -> 120
            kongCount == 2 -> 20
            kongCount == 1 -> 5
            else -> 0
        }

        // 5.1 Identical sequences (open chows)
        var maxIdentical = 0
        var pairGroups = 0
        for (count in chows) {
            if (count > maxIdentical) maxIdentical = count
            pairGroups += count / 2
        }
        total += when {
            maxIdentical >= 4 -> 480
            maxIdentical == 3 -> 120
            pairGroups >= 2 -> 60
            maxIdentical == 2 -> 10
            else -> 0
        }

        // 6.1 Three Similar Sequences
        for (r in 0 until 7) {
            if (chows[r] > 0 && chows[7 + r] > 0 && chows[14 + r] > 0) {
                total += 35
                break
            }
        }
        // 7.1 Nine-Tile Straight
        for (s in 0 until 3) {
            val base = s * 7
            if (chows[base] > 0 && chows[base + 3] > 0 && chows[base + 6] > 0) {
                total += 40
                break
            }
        }
        // 6.2.2 Three Similar Triplets
        for (r in 0 until 9) {
            if (suitedTripletPresent[r] > 0 && suitedTripletPresent[9 + r] > 0 && suitedTripletPresent[18 + r] > 0) {
                total += 120
                break
            }
        }
        // 7.2 Consecutive Triplets
        var maxConsecutive = 0
        for (s in 0 until 3) {
            var run = 0
            val base = s * 9
            for (r in 0 until 9) {
                if (suitedTripletPresent[base + r] > 0) {
                    ++run
                    if (run > maxConsecutive) maxConsecutive = run
                } else {
                    run = 0
                }
            }
        }
        total += when {
            maxConsecutive >= 4 -> 200
            maxConsecutive == 3 -> 100
            else -> 0
        }
        return total
    }

    /**
     * Clean tile-efficiency tie-breaker without unconditional flush bias.
     *
     * Penalizes isolated honors (strictly worse than connected suited tiles) and isolated
     * terminals, and rewards middle/open-ended (`ryanmen`) connectivity and complex blocks.
     */
    private fun shapeQuality(
        ps: PlayerState,
        seatWind: Int,
        remaining: IntArray,
    ): Double {
        val c = ps.concealed
        var q = 0.0

        for (s in 0 until 3) {
            val base = s * 9
            for (r in 0 until 9) {
                val t = base + r
                val cnt = c[t]
                if (cnt <= 0) continue

                val hasLeft1 = r >= 1 && c[t - 1] > 0
                val hasRight1 = r <= 7 && c[t + 1] > 0
                val hasLeft2 = r >= 2 && c[t - 2] > 0
                val hasRight2 = r <= 6 && c[t + 2] > 0

                if (cnt == 1 && !hasLeft1 && !hasRight1 && !hasLeft2 && !hasRight2) {
                    // Isolated suited tile: terminals worst, 2/8 next, middle tiles best.
                    q -= when (r) {
                        0, 8 -> 2.8
                        1, 7 -> 1.4
                        else -> 0.5
                    }
                } else {
                    // Reward open-ended adjacencies (ryanmen) over edge/gap waits.
                    if (hasRight1) {
                        q += if (r in 1..6) 1.4 else 0.6
                    }
                    if (hasRight2) {
                        q += 0.45
                    }
                    // Extra credit for complex pair+adjacent blocks like 778 or 67788.
                    if (cnt >= 2 && (hasLeft1 || hasRight1)) {
                        q += 1.2
                    }
                }
            }
        }

        // Honors: penalize isolated singletons strictly more than any connected suited tile.
        for (t in Tiles.EAST..Tiles.WHITE) {
            val cnt = c[t]
            if (cnt <= 0) continue
            val isValue = (t >= Tiles.RED) || (t == seatWind)
            val rem = remaining[t].coerceIn(0, 3)
            if (cnt == 1) {
                val scarcity = (3 - rem) * 0.8
                q -= if (isValue) (2.4 + scarcity) else (4.2 + scarcity)
            } else if (cnt == 2) {
                if (rem == 0) {
                    q -= 1.0 // dead pair: fine as eyes, cannot pung
                } else if (isValue) {
                    q += 1.5
                }
            }
        }

        return q
    }

    /**
     * Public-only analysis of all opponents' visible threat, open flush suit, and expected
     * hand value. Reads ONLY `players[opp].openChows/pungsKongs/meldCount` and `discards[opp]`.
     */
    private fun analyzeOpponents(state: GameState, actor: Int, liveWall: Int) {
        val lateFactor = ((56.0 - liveWall) / 48.0).coerceIn(0.0, 1.0)

        for (opp in 0 until NUM_PLAYERS) {
            oppDiscarded[opp].fill(false)
            if (opp == actor) {
                oppThreats[opp] = 0.0
                oppFlushSuit[opp] = -1
                oppExpectedValue[opp] = 0.0
                continue
            }

            for (t in state.discards[opp]) {
                if (t in 0 until NUM_TILE_TYPES) {
                    oppDiscarded[opp][t] = true
                }
            }

            val ps = state.players[opp]
            val melds = Deficiency.countOpenMelds(ps)
            if (melds == 0) {
                oppFlushSuit[opp] = -1
                oppThreats[opp] = 0.02 + 0.24 * lateFactor
                oppExpectedValue[opp] = 12.0
                continue
            }

            val oppWind = state.seatWindTile(opp)
            val locked = lockedPatternPoints(ps, oppWind)

            // Detect open single-suit theme (possible Mixed/Pure One Suit).
            var s0 = 0
            var s1 = 0
            var s2 = 0
            var openPungs = 0
            var openChows = 0
            for (ci in 0 until NUM_CHOW_TYPES) {
                val n = ps.openChows[ci]
                if (n > 0) {
                    openChows += n
                    when (ci / 7) {
                        0 -> s0 += n
                        1 -> s1 += n
                        else -> s2 += n
                    }
                }
            }
            for (t in 0 until NUM_TILE_TYPES) {
                if (ps.pungsKongs[t] != PlayerState.PK_NONE) {
                    openPungs++
                    if (t < 27) {
                        when (t / 9) {
                            0 -> s0++
                            1 -> s1++
                            else -> s2++
                        }
                    }
                }
            }

            val nonZeroSuits = (if (s0 > 0) 1 else 0) + (if (s1 > 0) 1 else 0) + (if (s2 > 0) 1 else 0)
            val flushSuit = if (melds >= 2 && nonZeroSuits == 1) {
                when {
                    s0 > 0 -> 0
                    s1 > 0 -> 1
                    else -> 2
                }
            } else {
                -1
            }
            oppFlushSuit[opp] = flushSuit

            // Estimate probability that opponent is tenpai right now.
            val tenpaiProb = when {
                melds >= 3 -> 0.50 + 0.35 * lateFactor
                melds == 2 -> 0.18 + 0.42 * lateFactor
                melds == 1 -> 0.04 + 0.28 * lateFactor
                else -> 0.02 + 0.24 * lateFactor
            }
            oppThreats[opp] = tenpaiProb

            // Estimate opponent's hand value if they win on discard.
            var estVal = max(locked.toDouble(), if (melds == 0) 12.0 else 6.0)
            if (flushSuit >= 0) {
                estVal = max(estVal, locked + 40.0)
            }
            if (openPungs >= 2 && openChows == 0) {
                estVal = max(estVal, locked + 25.0)
            }
            oppExpectedValue[opp] = estVal
        }
    }

    /**
     * Expected extra penalty of discarding [tile] into an opponent (relative to a safe discard).
     * Accounts for Zung Jung's discarder liability above 25 points (`3 * val - 50` vs `25`).
     */
    private fun discardDanger(tile: Int, remaining: IntArray, actor: Int): Double {
        val remAfter = remaining[tile]
        var totalDanger = 0.0

        for (opp in 0 until NUM_PLAYERS) {
            if (opp == actor) continue
            val threat = oppThreats[opp]
            if (threat <= 0.01) continue

            // Base deal-in probability for this tile given opponent is tenpai.
            var tileRisk = if (tile >= 27) {
                when {
                    remAfter == 0 -> 0.002 // 4th copy: safe against pungs & pair waits
                    remAfter == 1 -> 0.015
                    remAfter == 2 -> 0.045
                    else -> 0.085
                }
            } else {
                val r = tile % 9
                val rankRisk = when (r) {
                    0, 8 -> 0.032
                    1, 7 -> 0.048
                    else -> 0.068
                }
                val remScale = when {
                    remAfter == 0 -> 0.40 // can still complete a chow wait, never a pair/pung
                    remAfter == 1 -> 0.70
                    remAfter == 2 -> 0.90
                    else -> 1.0
                }
                rankRisk * remScale
            }

            // If opponent already discarded this tile, it is much less likely to be their wait
            // (not zero in Zung Jung because there is no furiten).
            if (oppDiscarded[opp][tile]) {
                tileRisk *= 0.30
            }

            // Open flush multiplier: tiles in their flush suit are very hot, off-suit tiles cool.
            val flushSuit = oppFlushSuit[opp]
            if (flushSuit >= 0 && tile < 27) {
                tileRisk *= if (tile / 9 == flushSuit) 2.2 else 0.15
            }

            // Discarder-specific cost in Zung Jung:
            // If hand <= 25, dealing in costs `val` (same as non-discarder, so marginal risk is
            // mostly triggering the win now). Above 25, discarder pays `val + 2 * (val - 25)`.
            val oppVal = oppExpectedValue[opp]
            val dealInPenalty = if (oppVal > 25.0) {
                oppVal + 2.0 * (oppVal - 25.0)
            } else {
                oppVal * 1.4
            }

            totalDanger += threat * tileRisk * dealInPenalty
        }

        return totalDanger
    }

    companion object {
        private const val EV_EPS = 1e-6

        private fun allBestHuIndices(choices: ChoiceList): IntArray {
            val best = IntArray(choices.size)
            var count = 0
            var bestScore = Int.MIN_VALUE
            for ((i, element) in choices.withIndex()) {
                if (element.kind != ChoiceKind.Hu) continue
                val score = element.huScore()
                if (score > bestScore) {
                    bestScore = score
                    best[0] = i
                    count = 1
                } else if (score == bestScore) {
                    best[count++] = i
                }
            }
            check(count > 0)
            return best.copyOf(count)
        }

        private fun applyCallLocally(hand: PlayerState, choice: Choice, discarded: Int): Boolean {
            when (choice.kind) {
                ChoiceKind.Pung -> {
                    val tile = choice.tile()
                    if (tile != discarded || hand.concealed[tile] < 2) return false
                    hand.concealed[tile] -= 2
                    hand.recordMeldExposure(
                        PlayerState.MELD_SET,
                        tile,
                        setState = PlayerState.PK_OPEN_PUNG,
                    )
                    hand.activeConcealedTileCount = -1
                    return true
                }
                ChoiceKind.Kong -> {
                    val tile = choice.tile()
                    if (tile != discarded || hand.concealed[tile] < 3) return false
                    hand.concealed[tile] -= 3
                    hand.recordMeldExposure(
                        PlayerState.MELD_SET,
                        tile,
                        setState = PlayerState.PK_OPEN_KONG,
                    )
                    hand.activeConcealedTileCount = -1
                    return true
                }
                ChoiceKind.Chow -> {
                    val first = choice.chowFirstTile()
                    val second = first + 1
                    val third = first + 2
                    if (discarded !in first..third || first < 0 || third >= 27) return false
                    if (first != discarded) {
                        if (hand.concealed[first] <= 0) return false
                        --hand.concealed[first]
                    }
                    if (second != discarded) {
                        if (hand.concealed[second] <= 0) return false
                        --hand.concealed[second]
                    }
                    if (third != discarded) {
                        if (hand.concealed[third] <= 0) return false
                        --hand.concealed[third]
                    }
                    val chowIndex = (first / 9) * 7 + (first % 9)
                    hand.recordMeldExposure(PlayerState.MELD_CHOW, chowIndex, claimTile = discarded)
                    hand.activeConcealedTileCount = -1
                    return true
                }
                else -> return false
            }
        }
    }
}
