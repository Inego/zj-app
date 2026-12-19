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
import inego.zungjunggame.engine.ZjSettlement
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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
    /** Weight on opponent discard-danger penalty. */
    val dangerWeight: Double = 1.0,
    /** Extra EV bonus for declaring a kong that preserves or improves deficiency. */
    val kongBonus: Double = 4.0,
    /**
     * Enable finite-match 1st-place utility scaling when [GameState.matchHandsRemaining] > 0.
     * Automatically inactive (zero overhead) in standalone/unlimited hands.
     */
    val matchAware: Boolean = true,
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
    private val discardDefs = IntArray(NUM_TILE_TYPES)
    private val postCallDefs = IntArray(NUM_TILE_TYPES)
    private val discardCtx = DeficiencyFast.DiscardContext()
    private val postCallCtx = DeficiencyFast.DiscardContext()
    private val hand13Ctx = DeficiencyFast.Hand13Context()
    private val tenpaiEvCache = TenpaiEvCache(512)
    private val suitCounts = IntArray(3)
    private val openSuitCounts = IntArray(3)
    private val suitedTripletPresent = IntArray(27)
    private val oppScaledThreat = DoubleArray(NUM_PLAYERS)
    private val oppFlushSuit = IntArray(NUM_PLAYERS)
    private val oppDiscardedStamp = IntArray(NUM_PLAYERS * NUM_TILE_TYPES)
    private val recentDiscardStamp = IntArray(NUM_TILE_TYPES)
    private val chowPresence = IntArray(NUM_CHOW_TYPES)
    private val bestIndicesBuf = IntArray(64)
    private val viableCallIndices = IntArray(16)
    private val viableCallDefs = IntArray(16)
    private val kongWork = GameState()

    private var discardStamp: Int = 0
    private var anyOppThreat: Boolean = false
    private var maxOppScaledThreat: Double = 0.0

    // Per-hand match-score awareness scratch and per-seat caches (zero allocations).
    // Caching per seat (0..3) avoids thrashing when one EvEngine instance serves multiple
    // seats (2 seats in EngineBattle, 3 bot seats in GameSession).
    private var matchActive: Boolean = false
    private var matchHandsRem: Int = 0
    private var matchActor: Int = 0
    private var matchActorWinBase: Int = 0
    private var matchTrailingFinalHand: Boolean = false
    private var matchClinchFinalHand: Boolean = false
    private val matchScoresBuf = IntArray(NUM_PLAYERS)
    private var matchTau: Double = 0.0
    private var matchEstTau: Double = 0.0
    private var matchUCurr: Double = 0.0
    private var matchUNoWin: Double = 0.0
    private var matchUNoWinEst: Double = 0.0
    private var matchScale: Double = 76.0
    private var matchScaleEst: Double = 76.0
    private val seatMatchPrepared = BooleanArray(NUM_PLAYERS)
    private val seatMatchTrailingFinalHand = BooleanArray(NUM_PLAYERS)
    private val seatMatchClinchFinalHand = BooleanArray(NUM_PLAYERS)
    private val seatMatchUCurr = DoubleArray(NUM_PLAYERS)
    private val seatMatchUNoWin = DoubleArray(NUM_PLAYERS)
    private val seatMatchUNoWinEst = DoubleArray(NUM_PLAYERS)
    private var matchWinStamp: Int = 0
    private val matchWinGainCache = DoubleArray(NUM_PLAYERS * MATCH_WIN_CACHE_SIZE)
    private val matchWinGainStamps = IntArray(NUM_PLAYERS * MATCH_WIN_CACHE_SIZE)
    private val matchWinEstCache = DoubleArray(NUM_PLAYERS * MATCH_WIN_CACHE_SIZE)
    private val matchWinEstStamps = IntArray(NUM_PLAYERS * MATCH_WIN_CACHE_SIZE)
    private val matchDealInCache = DoubleArray(NUM_PLAYERS * NUM_PLAYERS * MATCH_WIN_CACHE_SIZE)
    private val matchDealInStamps = IntArray(NUM_PLAYERS * NUM_PLAYERS * MATCH_WIN_CACHE_SIZE)
    private var cachedMatchHandsRem: Int = -1
    private var cachedMatchS0: Int = 0
    private var cachedMatchS1: Int = 0
    private var cachedMatchS2: Int = 0
    private var cachedMatchS3: Int = 0

    override fun name(): String = "ev-v3"

    override fun clone(): PlayingEngine = EvEngine(config)

    override fun rank(state: GameState, choices: ChoiceList): IntArray {
        check(!choices.isEmpty())
        if (choices.size == 1) return intArrayOf(0)

        val actor = state.currentPlayer
        val liveWall = state.liveWallSize

        // Always take the highest-scoring legal Hu, except on the final hand of a finite match
        // when declining a guaranteed-loss Hu still leaves draws to pursue a comeback win.
        var hasHu = false
        for ((kind) in choices) {
            if (kind == ChoiceKind.Hu) {
                hasHu = true
                break
            }
        }
        if (hasHu) {
            val bestHu = allBestHuIndices(choices)
            if (!shouldDeclineLosingFinalHandHu(state, actor, liveWall, choices[bestHu[0]].huScore())) {
                return bestHu
            }
        }

        prepareMatchContext(state, actor)

        val hand = state.players[actor]
        val remaining = state.unknownTileCountsByPlayer[actor]
        val seatWind = state.seatWindTile(actor)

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
        var hasNonDiscard = false
        for ((kind) in choices) {
            when (kind) {
                ChoiceKind.Discard -> hasDiscards = true
                ChoiceKind.ConcealedKong, ChoiceKind.PromoteKong -> {
                    needsKongWork = true
                    hasNonDiscard = true
                }
                else -> hasNonDiscard = true
            }
        }

        // Phase 1: compute exact deficiency for every discard in one incremental sweep,
        // saving the 14-tile frontier snapshot in discardCtx for Phase 2 acceptance reuse.
        val openMelds = Deficiency.countOpenMelds(hand)
        var minDef = 99
        var minDefCount = 0
        var singleMinDefIdx = -1
        if (hasDiscards || needsKongWork) {
            DeficiencyFast.discardDeficienciesFast(hand, openMelds, discardDefs, discardCtx)
            if (hasDiscards) {
                for (i in 0 until choices.size) {
                    val c = choices[i]
                    if (c.kind == ChoiceKind.Discard) {
                        val t = c.tile()
                        if (hand.concealed[t] > 0) {
                            val d = discardDefs[t]
                            if (d < minDef) {
                                minDef = d
                                minDefCount = 1
                                singleMinDefIdx = i
                            } else if (d == minDef) {
                                minDefCount++
                            }
                        }
                    }
                }
            } else {
                for (t in 0 until NUM_TILE_TYPES) {
                    if (hand.concealed[t] > 0) {
                        val d = discardDefs[t]
                        if (d < minDef) minDef = d
                    }
                }
            }
        }

        val canBreakTenpai = matchTrailingFinalHand && !matchClinchFinalHand && minDef == 0 && liveWall > 4
        val allowPlusOne = (liveWall > 12 && minDef > 0 && !matchClinchFinalHand) || canBreakTenpai

        if (config.dangerWeight != 0.0) {
            analyzeOpponents(state, actor, liveWall)
        } else {
            anyOppThreat = false
            maxOppScaledThreat = 0.0
        }

        // Fast path: when there is only one minDef discard, no Phase 2b shanten regression,
        // no dangerous bailout risk, and no kong/keep alternatives, that single discard wins.
        if (hasDiscards && !hasNonDiscard && !allowPlusOne && minDefCount == 1) {
            val singleTile = choices[singleMinDefIdx].tile()
            val singleDanger = if (anyOppThreat && config.dangerWeight != 0.0) {
                config.dangerWeight * discardDanger(singleTile, remaining)
            } else {
                0.0
            }
            if (!anyOppThreat || config.dangerWeight == 0.0 ||
                (singleDanger < 1.2 && !(liveWall <= 16 && minDef >= 2))
            ) {
                return intArrayOf(singleMinDefIdx)
            }
        }

        val work = if (needsKongWork) {
            kongWork.copyFrom(state)
            kongWork.sampleHiddenTiles(actor)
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
        val lockedBase = if (openMelds == 0) 0 else lockedPatternPoints(trialHand, seatWind)
        val eastSeat = state.eastSeat
        val allowChicken = state.allowChickenHands

        // Phase 2a: evaluate all minDef discards first to establish a tight bestEv lower bound.
        val use2Step = minDef == 1 && minDefCount > 1
        if (use2Step) tenpaiEvCache.clear()
        for (i in 0 until choices.size) {
            val choice = choices[i]
            if (choice.kind != ChoiceKind.Discard) continue
            val tile = choice.tile()
            if (hand.concealed[tile] <= 0) continue
            val def = discardDefs[tile]
            if (def != minDef) continue

            --trialHand.concealed[tile]
            val handEv = if (def <= 0) {
                evaluateTenpai(trialHand, remaining, actor, eastSeat, liveWall, allowChicken, openMelds)
            } else if (use2Step) {
                val accMask = DeficiencyFast.acceptanceMaskAfterDiscard(discardCtx, tile, remaining, 1, hand13Ctx)
                evaluate1Shanten2Step(
                    hand = trialHand,
                    accMask = accMask,
                    remaining = remaining,
                    actor = actor,
                    eastSeat = eastSeat,
                    seatWind = seatWind,
                    liveWall = liveWall,
                    allowChickenHands = allowChicken,
                    openMelds = openMelds,
                    lockedBase = lockedBase,
                )
            } else {
                val acc = DeficiencyFast.acceptanceCountAfterDiscard(discardCtx, tile, remaining, def)
                val estScore = estimatePatternScore(trialHand, seatWind, remaining, def, openMelds, lockedBase)
                val winProb = completionProbability(def, acc, liveWall)
                winProb * winValueEst(estScore) + 0.015 * acc
            }
            ++trialHand.concealed[tile]

            val ev = if (anyOppThreat && config.dangerWeight != 0.0) {
                handEv - config.dangerWeight * discardDanger(tile, remaining)
            } else {
                handEv
            }
            if (ev > bestEv + EV_EPS) {
                bestEv = ev
                bestIndices[0] = i
                bestCount = 1
            } else if (ev >= bestEv - EV_EPS) {
                bestIndices[bestCount++] = i
            }
        }

        // Phase 2b: branch-and-bound on (minDef + 1) discards for early/mid-wall pattern building.
        // Never break tenpai (`minDef == 0`) unless trailing on the final hand with a zero-utility tenpai.
        if (allowPlusOne && minDef < 98 && (!canBreakTenpai || bestEv < 10.0)) {
            val plusOneDef = minDef + 1
            val maxProb = maxCompletionProbability(plusOneDef, liveWall)
            val maxAccTie = 0.015 * 48.0
            val useDanger = anyOppThreat && config.dangerWeight != 0.0

            for (i in 0 until choices.size) {
                val choice = choices[i]
                if (choice.kind != ChoiceKind.Discard) continue
                val tile = choice.tile()
                if (hand.concealed[tile] <= 0) continue
                if (discardDefs[tile] != plusOneDef) continue

                --trialHand.concealed[tile]
                val estScore = estimatePatternScore(trialHand, seatWind, remaining, plusOneDef, openMelds, lockedBase)
                val winValue = winValueEst(estScore)
                val upperNoDanger = maxProb * winValue + maxAccTie
                if (upperNoDanger <= bestEv + EV_EPS) {
                    ++trialHand.concealed[tile]
                    continue
                }
                val dangerCost = if (useDanger) {
                    config.dangerWeight * discardDanger(tile, remaining)
                } else {
                    0.0
                }
                if (upperNoDanger - dangerCost <= bestEv + EV_EPS) {
                    ++trialHand.concealed[tile]
                    continue
                }
                val acc = DeficiencyFast.acceptanceCountAfterDiscard(discardCtx, tile, remaining, plusOneDef)
                ++trialHand.concealed[tile]

                val winProb = completionProbability(plusOneDef, acc, liveWall)
                val ev = winProb * winValue + 0.015 * acc - dangerCost
                if (ev > bestEv + EV_EPS) {
                    bestEv = ev
                    bestIndices[0] = i
                    bestCount = 1
                } else if (ev >= bestEv - EV_EPS) {
                    bestIndices[bestCount++] = i
                }
            }
        }

        // Phase 2b-fold: unified defensive bailout from any shanten (including tenpai and
        // late 1-shanten) whenever the best offensive discard is strictly negative EV (< 0.05).
        // Never fold when trailing on the final hand (folding guarantees 0% match win).
        if (anyOppThreat && config.dangerWeight != 0.0 && bestEv < 0.05 && !matchTrailingFinalHand) {
            for (i in 0 until choices.size) {
                val choice = choices[i]
                if (choice.kind != ChoiceKind.Discard) continue
                val tile = choice.tile()
                if (hand.concealed[tile] <= 0) continue
                val d = discardDefs[tile]
                if (d <= minDef || (allowPlusOne && d == minDef + 1)) continue

                val dangerCost = config.dangerWeight * discardDanger(tile, remaining)
                // Prefer preserving lower shanten (mawashi) among equally safe bailout tiles.
                val ev = 0.05 - 0.01 * d - dangerCost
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
                        openMelds = openMelds,
                        remaining = remaining,
                        actor = actor,
                        eastSeat = eastSeat,
                        seatWind = seatWind,
                        liveWall = liveWall,
                        allowChickenHands = allowChicken,
                        withDanger = true,
                        defBuf = discardDefs,
                        ctx = discardCtx,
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
        val openMelds = Deficiency.countOpenMelds(hand)
        val postOpen = openMelds + 1
        val passDef = DeficiencyFast.handDeficiencyFast(hand, openMelds)
        var viableCount = 0
        var lastAppliedIdx = -1
        for (i in 0 until choices.size) {
            val kind = choices[i].kind
            if (kind != ChoiceKind.Chow && kind != ChoiceKind.Pung && kind != ChoiceKind.Kong) {
                continue
            }
            postCallHand.copyFrom(hand)
            if (!applyCallLocally(postCallHand, choices[i], discarded)) continue
            lastAppliedIdx = i
            val callDef = DeficiencyFast.handDeficiencyFast(postCallHand, postOpen)
            if (callDef <= passDef) {
                viableCallIndices[viableCount] = i
                viableCallDefs[viableCount] = callDef
                viableCount++
            }
        }
        if (viableCount == 0) {
            return intArrayOf(passIndex)
        }

        // Phase 2: at least one non-worsening call exists — run full apples-to-apples EV comparison.
        if (config.dangerWeight != 0.0) {
            analyzeOpponents(state, actor, liveWall)
        } else {
            anyOppThreat = false
        }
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

            if (i != lastAppliedIdx) {
                postCallHand.copyFrom(hand)
                if (!applyCallLocally(postCallHand, choice, discarded)) continue
                lastAppliedIdx = i
            }

            val callEv = if (kind == ChoiceKind.Kong) {
                val def = viableCallDefs[v]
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
                    openMelds = postOpen,
                    remaining = remaining,
                    actor = actor,
                    eastSeat = state.eastSeat,
                    seatWind = seatWind,
                    liveWall = liveWall,
                    allowChickenHands = state.allowChickenHands,
                    withDanger = true,
                    defBuf = postCallDefs,
                    ctx = postCallCtx,
                )
                val openPenalty = if (wasClosed && !matchClinchFinalHand) {
                    (if (kind == ChoiceKind.Chow) 1.1 else 0.6) * earlyFactor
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
        openMelds: Int,
        remaining: IntArray,
        actor: Int,
        eastSeat: Int,
        seatWind: Int,
        liveWall: Int,
        allowChickenHands: Boolean,
        withDanger: Boolean,
        defBuf: IntArray,
        ctx: DeficiencyFast.DiscardContext,
    ): Double {
        DeficiencyFast.discardDeficienciesFast(hand, openMelds, defBuf, ctx)
        var minDef = 99
        for (t in 0 until NUM_TILE_TYPES) {
            if (hand.concealed[t] > 0 && defBuf[t] < minDef) {
                minDef = defBuf[t]
            }
        }
        if (minDef >= 99) return Double.NEGATIVE_INFINITY

        trialHand.copyFrom(hand)
        trialHand.activeConcealedTileCount = -1
        val lockedBase = if (openMelds == 0) 0 else lockedPatternPoints(trialHand, seatWind)
        val use2Step = minDef == 1
        if (use2Step) tenpaiEvCache.clear()

        var best = Double.NEGATIVE_INFINITY
        for (tile in 0 until NUM_TILE_TYPES) {
            if (hand.concealed[tile] <= 0 || defBuf[tile] != minDef) continue
            --trialHand.concealed[tile]
            var ev = if (minDef <= 0) {
                evaluateTenpai(trialHand, remaining, actor, eastSeat, liveWall, allowChickenHands, openMelds)
            } else if (use2Step) {
                val accMask = DeficiencyFast.acceptanceMaskAfterDiscard(ctx, tile, remaining, 1, hand13Ctx)
                evaluate1Shanten2Step(
                    hand = trialHand,
                    accMask = accMask,
                    remaining = remaining,
                    actor = actor,
                    eastSeat = eastSeat,
                    seatWind = seatWind,
                    liveWall = liveWall,
                    allowChickenHands = allowChickenHands,
                    openMelds = openMelds,
                    lockedBase = lockedBase,
                )
            } else {
                val acc = DeficiencyFast.acceptanceCountAfterDiscard(ctx, tile, remaining, minDef)
                val estScore = estimatePatternScore(trialHand, seatWind, remaining, minDef, openMelds, lockedBase)
                val winProb = completionProbability(minDef, acc, liveWall)
                winProb * winValueEst(estScore) + 0.015 * acc
            }
            ++trialHand.concealed[tile]
            if (withDanger && anyOppThreat && config.dangerWeight != 0.0) {
                ev -= config.dangerWeight * discardDanger(tile, remaining)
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
        if (def == 1) {
            trialHand.copyFrom(hand)
            trialHand.activeConcealedTileCount = -1
            val accMask = DeficiencyFast.acceptanceMaskFast(trialHand, remaining, 1, openMelds, hand13Ctx)
            tenpaiEvCache.clear()
            return evaluate1Shanten2Step(
                hand = trialHand,
                accMask = accMask,
                remaining = remaining,
                actor = actor,
                eastSeat = eastSeat,
                seatWind = seatWind,
                liveWall = liveWall,
                allowChickenHands = allowChickenHands,
                openMelds = openMelds,
                lockedBase = lockedBase,
            )
        }

        val acc = DeficiencyFast.acceptanceCountFast(hand, remaining, def, openMelds)
        val estScore = estimatePatternScore(hand, seatWind, remaining, def, openMelds, lockedBase)
        val winProb = completionProbability(def, acc, liveWall)
        val winValue = winValueEst(estScore)

        // Small acceptance tie-breaker ensures monotonic preference for wider waits even
        // when probabilities are very small (high def / very late wall).
        return winProb * winValue + 0.015 * acc
    }

    /**
     * Exact tenpai (`deficiency == 0`) expected value using [HuCheck] to filter winning
     * waits before calling zero-allocation [Scoring.computeHandScoreValue].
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
        val meldsNeeded = max(0, 4 - openMelds)
        val isClosed = openMelds == 0
        val counts = hand.concealed
        var waitMask = HuCheck.winningWaitMask(counts, remaining, meldsNeeded, isClosed)
        if (waitMask == 0L) {
            // Dead / unscorable tenpai: treat as worse than a live 1-shanten hand.
            return 0.05
        }

        var totalOuts = 0
        var weightedWinValue = 0.0
        while (waitMask != 0L) {
            val y = waitMask.countTrailingZeroBits()
            waitMask = waitMask and (waitMask - 1L)
            val avail = remaining[y]
            ++counts[y]
            val score = Scoring.computeKnownWinningScoreValue(
                ps = hand,
                playerIndex = actor,
                eastSeat = eastSeat,
                allowChickenHands = allowChickenHands,
                knownNoMelds = isClosed,
                winningTile = y,
            )
            --counts[y]
            if (score > 0) {
                totalOuts += avail
                weightedWinValue += avail * winValueExact(score)
            }
        }

        if (totalOuts == 0) {
            return 0.05
        }

        val avgWinValue = weightedWinValue / totalOuts
        val pWin = tenpaiWinProbability(totalOuts, liveWall)
        return pWin * avgWinValue + 0.02 * totalOuts
    }

    /**
     * Exact 2-step 1-shanten (`def == 1`) evaluator: averages best post-draw tenpai value
     * over every live accepting tile `y` in [accMask], reusing [tenpaiEvCache] across
     * candidate discards within the same decision.
     */
    private fun evaluate1Shanten2Step(
        hand: PlayerState,
        accMask: Long,
        remaining: IntArray,
        actor: Int,
        eastSeat: Int,
        seatWind: Int,
        liveWall: Int,
        allowChickenHands: Boolean,
        openMelds: Int,
        lockedBase: Int,
    ): Double {
        if (accMask == 0L || liveWall <= 0) return 0.0

        var totalAcc = 0
        var m = accMask
        while (m != 0L) {
            val y = m.countTrailingZeroBits()
            totalAcc += remaining[y]
            m = m and (m - 1L)
        }
        if (totalAcc <= 0) return 0.0

        val counts = hand.concealed
        val zobrist = CONCEALED_ZOBRIST
        var baseHash = 0L
        for (t in 0 until NUM_TILE_TYPES) {
            val c = counts[t]
            if (c > 0) baseHash = baseHash xor zobrist[t * 5 + c]
        }

        var weightedVal = 0.0
        m = accMask
        while (m != 0L) {
            val y = m.countTrailingZeroBits()
            m = m and (m - 1L)
            val availY = remaining[y]
            if (availY <= 0) continue

            var d2Mask = DeficiencyFast.tenpaiDiscardMaskAfterAdd(hand13Ctx, y)
            if (d2Mask == 0L) continue

            val cy = counts[y]
            val yBase = y * 5
            val hashY = baseHash xor zobrist[yBase + cy] xor zobrist[yBase + cy + 1] xor Y_DRAW_ZOBRIST[y]
            counts[y] = cy + 1
            remaining[y] = availY - 1
            var bestVal = 0.0
            while (d2Mask != 0L) {
                val d2 = d2Mask.countTrailingZeroBits()
                d2Mask = d2Mask and (d2Mask - 1L)
                val cd2 = counts[d2]
                val d2Base = d2 * 5
                val key = hashY xor zobrist[d2Base + cd2] xor zobrist[d2Base + cd2 - 1]
                counts[d2] = cd2 - 1
                var v = tenpaiEvCache.getOrNaN(key)
                if (v.isNaN()) {
                    v = evaluateTenpai(hand, remaining, actor, eastSeat, liveWall, allowChickenHands, openMelds)
                    tenpaiEvCache.put(key, v)
                }
                counts[d2] = cd2
                if (v > bestVal) bestVal = v
            }
            remaining[y] = availY
            counts[y] = cy
            weightedVal += availY * bestVal
        }

        val unseenPool = (liveWall + 39).coerceAtLeast(14).toDouble()
        val effectiveDraws = min(liveWall * 0.34, 16.0)
        val stepAdvance = 1.0 - exp(-totalAcc.toDouble() * effectiveDraws / unseenPool)
        val postTenpaiScale = 0.21 + 0.49 * min(liveWall / 45.0, 1.0)
        val avgVal = weightedVal / totalAcc

        // Blend exact 2-step post-draw tenpai EV (45%) with smooth 1-ply pattern EV (55%):
        // captures exact wait width, dead tenpais, and post-draw Zung Jung scoring while
        // preserving multi-draw pattern continuity and scale alignment with def >= 2.
        val ev2 = stepAdvance * postTenpaiScale * avgVal + 0.015 * totalAcc
        val estScore = estimatePatternScore(hand, seatWind, remaining, 1, openMelds, lockedBase)
        val ev1 = completionProbability(1, totalAcc, liveWall) * winValueEst(estScore) +
            0.015 * totalAcc
        return 0.45 * ev2 + 0.55 * ev1
    }

    /** Zero-boxing generation-stamped open-addressed `Long -> Double` cache for tenpai EVs. */
    private class TenpaiEvCache(initialCapacity: Int) {
        private var mask: Int
        private var keys: LongArray
        private var values: DoubleArray
        private var stamps: IntArray
        private var generation: Int = 1
        private var count: Int = 0
        private var maxCount: Int

        init {
            var cap = 16
            while (cap < initialCapacity) cap = cap shl 1
            mask = cap - 1
            keys = LongArray(cap)
            values = DoubleArray(cap)
            stamps = IntArray(cap)
            maxCount = (cap * 2) / 3
        }

        fun clear() {
            generation++
            count = 0
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
        }

        fun getOrNaN(key: Long): Double {
            var slot = mix64(key) and mask
            val gen = generation
            while (true) {
                if (stamps[slot] != gen) return Double.NaN
                if (keys[slot] == key) return values[slot]
                slot = (slot + 1) and mask
            }
        }

        fun put(key: Long, value: Double) {
            if (count >= maxCount) grow()
            var slot = mix64(key) and mask
            val gen = generation
            while (stamps[slot] == gen) {
                if (keys[slot] == key) {
                    values[slot] = value
                    return
                }
                slot = (slot + 1) and mask
            }
            stamps[slot] = gen
            keys[slot] = key
            values[slot] = value
            count++
        }

        private fun grow() {
            val oldCap = keys.size
            val newCap = oldCap shl 1
            val newMask = newCap - 1
            val newKeys = LongArray(newCap)
            val newValues = DoubleArray(newCap)
            val newStamps = IntArray(newCap)
            val gen = generation
            for (i in 0 until oldCap) {
                if (stamps[i] != gen) continue
                val k = keys[i]
                var slot = mix64(k) and newMask
                while (newStamps[slot] == 1) slot = (slot + 1) and newMask
                newStamps[slot] = 1
                newKeys[slot] = k
                newValues[slot] = values[i]
            }
            keys = newKeys
            values = newValues
            stamps = newStamps
            mask = newMask
            generation = 1
            maxCount = (newCap * 2) / 3
        }

        private fun mix64(k: Long): Int {
            val x = k xor (k ushr 33)
            return (x xor (x ushr 17)).toInt()
        }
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
    internal fun tenpaiWinProbability(outs: Int, liveWall: Int): Double {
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
    internal fun completionProbability(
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
     * Single-pass O(34) expected pattern score + Seven Pairs parity evaluator for a
     * `def >= 1` hand.
     */
    internal fun estimatePatternScore(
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

        suitCounts[0] = 0
        suitCounts[1] = 0
        suitCounts[2] = 0
        openSuitCounts[0] = 0
        openSuitCounts[1] = 0
        openSuitCounts[2] = 0

        var openHonors = 0
        var totalHonors = 0
        var openTainted = 0
        var concealedTainted = 0
        var openChowTotal = 0
        var openPungKongTotal = 0
        var declaredConcealedKongs = 0
        var concealedTriplets = 0
        var totalTriplets = 0
        var suitedTriplets = 0
        var suitedLivePairs = 0
        var livePairs = 0
        var sp7Total = 0
        var sp7Odd = 0
        var openNonTermMeld = false
        var concealedSimples = 0
        var concealedMid = 0
        var hasAnyTerminal = false

        val concealed = ps.concealed
        val pungsKongs = ps.pungsKongs

        // Suited tiles (0..26): pattern counts + Seven Pairs parity in one pass.
        for (s in 0 until 3) {
            val base = s * 9
            var sc = 0
            var osc = 0
            for (r in 0 until 9) {
                val t = base + r
                val c = concealed[t]
                if (!isClosed) {
                    val pk = pungsKongs[t]
                    if (pk != PlayerState.PK_NONE) {
                        openPungKongTotal++
                        totalTriplets++
                        suitedTriplets++
                        if (pk == PlayerState.PK_CONCEALED_KONG) declaredConcealedKongs++
                        sc += 3
                        osc += 3
                        if (r == 0 || r == 8) {
                            openTainted += 3
                            hasAnyTerminal = true
                        } else {
                            openNonTermMeld = true
                        }
                    }
                }
                if (c <= 0) continue

                sc += c
                if (r == 0 || r == 8) {
                    concealedTainted += c
                    hasAnyTerminal = true
                } else {
                    concealedSimples += c
                    if (r in 3..5) concealedMid += c
                }
                sp7Total += c
                if ((c and 1) == 1) ++sp7Odd

                if (c >= 3) {
                    concealedTriplets++
                    totalTriplets++
                    suitedTriplets++
                } else if (c == 2 && remaining[t] >= 1) {
                    livePairs++
                    suitedLivePairs++
                }
            }
            suitCounts[s] = sc
            openSuitCounts[s] = osc
        }

        // Honor tiles (27..33): pattern counts + Value Honors + Dragons + Winds in one pass.
        var dragonSets = 0
        var openDragonSets = 0
        var dragonPairs = 0
        var windSets = 0
        var openWindSets = 0
        var windPairs = 0
        for (t in Tiles.EAST..Tiles.WHITE) {
            val c = concealed[t]
            val pk = if (isClosed) PlayerState.PK_NONE else pungsKongs[t]
            val isDragon = t >= Tiles.RED
            val isValue = isDragon || t == seatWind

            if (pk != PlayerState.PK_NONE) {
                openPungKongTotal++
                totalTriplets++
                if (pk == PlayerState.PK_CONCEALED_KONG) declaredConcealedKongs++
                totalHonors += 3
                openHonors += 3
                openTainted += 3
                if (isDragon) {
                    dragonSets++
                    openDragonSets++
                } else {
                    windSets++
                    openWindSets++
                }
            }

            if (c <= 0) continue
            totalHonors += c
            concealedTainted += c
            sp7Total += c
            if ((c and 1) == 1) ++sp7Odd

            if (c >= 3) {
                concealedTriplets++
                totalTriplets++
                if (pk == PlayerState.PK_NONE) {
                    if (isValue) score += 10.0
                    if (isDragon) dragonSets++ else windSets++
                }
            } else if (c == 2) {
                val rem = remaining[t]
                if (rem >= 1) livePairs++
                if (pk == PlayerState.PK_NONE) {
                    if (isValue) {
                        score += when {
                            rem >= 2 -> 6.5
                            rem == 1 -> 3.0
                            else -> 0.0
                        }
                    }
                    if (isDragon) dragonPairs++ else windPairs++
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
                if (r == 0 || r == 6) {
                    openTainted += n
                    hasAnyTerminal = true
                } else {
                    openNonTermMeld = true
                }
            }
        }

        // Small / Big Three Dragons (3.2.1 +40 / 3.2.2 +130)
        if (dragonSets >= 2 || (dragonSets == 1 && dragonPairs >= 2)) {
            val lockedDragon = if (openDragonSets >= 3) 130 else 0
            val estDragon = when {
                dragonSets >= 3 -> 125.0
                dragonSets == 2 && dragonPairs >= 1 -> 34.0
                dragonSets == 1 && dragonPairs >= 2 -> 10.0
                else -> 0.0
            }
            if (estDragon > lockedDragon) score += (estDragon - lockedDragon)
        }

        // Small / Big 3-4 Winds (3.3.1 +30 / 3.3.2 +120 / 3.3.3 +320 / 3.3.4 +400)
        if (windSets >= 2 || (windSets == 1 && windPairs >= 2)) {
            val lockedWind = when {
                openWindSets >= 4 -> 400
                openWindSets == 3 -> 120
                else -> 0
            }
            val estWind = when {
                windSets >= 4 -> 380.0
                windSets == 3 && windPairs >= 1 -> 290.0
                windSets == 3 -> 115.0
                windSets == 2 && windPairs >= 1 -> 28.0
                windSets == 2 -> 6.0
                windSets == 1 && windPairs >= 2 -> 7.0
                else -> 0.0
            }
            if (estWind > lockedWind) score += (estWind - lockedWind)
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

        // 7b. Triplet & Terminal patterns: Three Similar Triplets (6.2), Consecutive Triplets (7.2),
        //     and Mixed/Pure Lesser & Greater Terminals (2.4.1–2.4.4).
        if (suitedTriplets >= 2 || (suitedTriplets >= 1 && suitedLivePairs >= 2)) {
            score += estimateTripletPatterns(ps, isClosed)
        }
        if (!openNonTermMeld && hasAnyTerminal) {
            val greaterCredit = if (openChowTotal == 0) {
                when (concealedSimples) {
                    0 -> if (totalHonors == 0) 320.0 else 95.0
                    1 -> if (totalHonors == 0) 80.0 else 35.0
                    2 -> 10.0
                    else -> 0.0
                }
            } else {
                0.0
            }
            val lesserCredit = if (concealedMid <= 1) {
                var mismatch = concealedMid
                for (s in 0 until 3) {
                    val b = s * 9
                    val low = max(concealed[b + 1], concealed[b + 2])
                    if (low > concealed[b]) mismatch += low - concealed[b]
                    val high = max(concealed[b + 6], concealed[b + 7])
                    if (high > concealed[b + 8]) mismatch += high - concealed[b + 8]
                }
                when {
                    mismatch == 0 -> if (totalHonors == 0) 44.0 else 34.0
                    mismatch == 1 && concealedMid == 0 -> if (totalHonors == 0) 18.0 else 14.0
                    mismatch == 2 -> 5.0
                    else -> 0.0
                }
            } else {
                0.0
            }
            score += max(greaterCredit, lesserCredit)
        }

        // 8. Sequence Theme Patterns: Three Similar Sequences (6.1 +35),
        //    Identical Sequences (5.1.1–5.1.4), Nine-Tile Straight (7.1 +40).
        if (openPungKongTotal < 3) {
            score += estimateSequencePatterns(ps, remaining, openChowTotal > 0, openPungKongTotal)
        }

        // 9. Seven Pairs (8.1: +30, closed only)
        if (isClosed) {
            val sp7 = if (sp7Odd == 0) {
                if (sp7Total == 14) -1 else (14 - sp7Total + 1) / 2
            } else {
                (sp7Odd - 1) / 2
            }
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

    /** Three Similar Triplets (6.2.1 +30 / 6.2.2 +120) and Consecutive Triplets (7.2.1 +100 / 7.2.2 +200). */
    private fun estimateTripletPatterns(ps: PlayerState, isClosed: Boolean): Double {
        val concealed = ps.concealed
        val pk = ps.pungsKongs
        for (t in 0 until 27) {
            suitedTripletPresent[t] = when {
                !isClosed && pk[t] != PlayerState.PK_NONE -> 3
                concealed[t] >= 3 -> 2
                concealed[t] == 2 -> 1
                else -> 0
            }
        }

        var bonus = 0.0

        // 6.2 Three Similar Triplets (+30 small / +120 big)
        var lockedSim = 0
        var bestSim = 0.0
        for (r in 0 until 9) {
            val v0 = suitedTripletPresent[r]
            val v1 = suitedTripletPresent[9 + r]
            val v2 = suitedTripletPresent[18 + r]
            if (v0 == 3 && v1 == 3 && v2 == 3) lockedSim = 120
            val trips = (if (v0 >= 2) 1 else 0) + (if (v1 >= 2) 1 else 0) + (if (v2 >= 2) 1 else 0)
            val pairs = (if (v0 == 1) 1 else 0) + (if (v1 == 1) 1 else 0) + (if (v2 == 1) 1 else 0)
            val est = when {
                trips == 3 -> 115.0
                trips == 2 && pairs == 1 -> 28.0
                trips == 1 && pairs == 2 -> 6.0
                else -> 0.0
            }
            if (est > bestSim) bestSim = est
        }
        if (bestSim > lockedSim) bonus += (bestSim - lockedSim)

        // 7.2 Consecutive Triplets (+100 three / +200 four)
        var openMaxRun = 0
        var fullMaxRun = 0
        var nearConsec = false
        for (s in 0 until 3) {
            val b = s * 9
            var oRun = 0
            var fRun = 0
            for (r in 0 until 9) {
                val v = suitedTripletPresent[b + r]
                if (v == 3) {
                    oRun++
                    if (oRun > openMaxRun) openMaxRun = oRun
                } else {
                    oRun = 0
                }
                if (v >= 2) {
                    fRun++
                    if (fRun > fullMaxRun) fullMaxRun = fRun
                } else {
                    fRun = 0
                }
            }
            if (fullMaxRun < 3 && !nearConsec) {
                for (r in 0..6) {
                    val v0 = suitedTripletPresent[b + r]
                    val v1 = suitedTripletPresent[b + r + 1]
                    val v2 = suitedTripletPresent[b + r + 2]
                    val trips = (if (v0 >= 2) 1 else 0) + (if (v1 >= 2) 1 else 0) + (if (v2 >= 2) 1 else 0)
                    val pairs = (if (v0 == 1) 1 else 0) + (if (v1 == 1) 1 else 0) + (if (v2 == 1) 1 else 0)
                    if (trips == 2 && pairs == 1) {
                        nearConsec = true
                        break
                    }
                }
            }
        }
        val lockedConsec = when {
            openMaxRun >= 4 -> 200
            openMaxRun == 3 -> 100
            else -> 0
        }
        val estConsec = when {
            fullMaxRun >= 4 -> 190.0
            fullMaxRun == 3 -> 95.0
            nearConsec -> 20.0
            else -> 0.0
        }
        if (estConsec > lockedConsec) bonus += (estConsec - lockedConsec)

        return bonus
    }

    /**
     * Fused single-pass concealed + open sequence synergy: Three Similar Sequences (+35),
     * Pure Double Chow (+10), and Nine-Tile Straight (+40).
     */
    private fun estimateSequencePatterns(
        ps: PlayerState,
        remaining: IntArray,
        hasOpenChows: Boolean,
        openPungKongTotal: Int,
    ): Double {
        val c = ps.concealed
        val openChows = ps.openChows

        var maxOpenIdentical = 0
        var openPairGroups = 0
        if (hasOpenChows) {
            for (count in openChows) {
                if (count > maxOpenIdentical) maxOpenIdentical = count
                openPairGroups += count / 2
            }
        }
        val canMake3Chows = openPungKongTotal <= 1
        val check3Sim = canMake3Chows && suitCounts[0] > 0 && suitCounts[1] > 0 && suitCounts[2] > 0
        val checkStraightAny = canMake3Chows && (suitCounts[0] >= 7 || suitCounts[1] >= 7 || suitCounts[2] >= 7)
        val needPresence = check3Sim || checkStraightAny

        var maxTotalIdentical = maxOpenIdentical
        var totalPairGroups = 0
        var hasNearDouble = false
        for (s in 0 until 3) {
            if (suitCounts[s] == 0) {
                if (needPresence) {
                    val cb = s * 7
                    for (r in 0 until 7) chowPresence[cb + r] = 0
                }
                continue
            }
            val suitBase = s * 9
            val chowBase = s * 7
            for (r in 0 until 7) {
                val ci = chowBase + r
                val openCount = if (hasOpenChows) openChows[ci] else 0
                val t0 = suitBase + r
                val c0 = c[t0]
                val c1 = c[t0 + 1]
                val c2 = c[t0 + 2]

                if (needPresence) {
                    if (openCount > 0) {
                        chowPresence[ci] = 3
                    } else {
                        val h0 = if (c0 > 0) 1 else 0
                        val h1 = if (c1 > 0) 1 else 0
                        val h2 = if (c2 > 0) 1 else 0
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

                val concealedComplete = min(c0, min(c1, c2))
                val totalComplete = openCount + concealedComplete
                if (totalComplete > maxTotalIdentical) maxTotalIdentical = totalComplete
                totalPairGroups += totalComplete / 2
                if (!hasNearDouble && totalComplete == 1) {
                    val rem0 = if (c0 > concealedComplete) 1 else 0
                    val rem1 = if (c1 > concealedComplete) 1 else 0
                    val rem2 = if (c2 > concealedComplete) 1 else 0
                    if (rem0 + rem1 + rem2 >= 2) hasNearDouble = true
                }
            }
        }

        val lockedId = when {
            maxOpenIdentical >= 4 -> 480
            maxOpenIdentical == 3 -> 120
            openPairGroups >= 2 -> 60
            maxOpenIdentical == 2 -> 10
            else -> 0
        }
        val estId = when {
            maxTotalIdentical >= 4 -> 450.0
            maxTotalIdentical == 3 -> 115.0
            totalPairGroups >= 2 -> 56.0
            maxTotalIdentical == 2 -> 9.5
            hasNearDouble -> 4.0
            else -> 0.0
        }
        var bonus = max(0.0, estId - lockedId)

        // 6.1 Three Similar Sequences (+35)
        if (check3Sim) {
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
                if (total < 7) continue
                val minP = min(p0, min(p1, p2))
                val est = when {
                    total == 9 -> 33.0
                    total == 8 -> 17.0
                    minP >= 2 -> 6.5
                    else -> 2.5
                }
                if (est > best3Sim) best3Sim = est
            }
            if (!openHas3Sim) bonus += best3Sim
        }

        // 7.1 Nine-Tile Straight (+40)
        if (checkStraightAny) {
            var openHasStraight = false
            var bestStraight = 0.0
            for (s in 0 until 3) {
                if (suitCounts[s] < 7) continue
                val base = s * 7
                if (hasOpenChows && openChows[base] > 0 && openChows[base + 3] > 0 && openChows[base + 6] > 0) {
                    openHasStraight = true
                    break
                }
                val p0 = chowPresence[base]
                val p1 = chowPresence[base + 3]
                val p2 = chowPresence[base + 6]
                val total = p0 + p1 + p2
                if (total < 7) continue
                val minP = min(p0, min(p1, p2))
                val est = when {
                    total == 9 -> 37.0
                    total == 8 -> 18.0
                    minP >= 2 -> 6.5
                    else -> 2.5
                }
                if (est > bestStraight) bestStraight = est
            }
            if (!openHasStraight) bonus += bestStraight
        }

        return bonus
    }

    /** Zero-allocation locked open/kong pattern points (matches [DefaultEngine.strictLockedPatternPoints]). */
    internal fun lockedPatternPoints(ps: PlayerState, seatWind: Int): Int {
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
     * Public-only analysis of all opponents' visible threat, open flush suit, and scaled
     * deal-in liability. Reads ONLY `players[opp].openChows/pungsKongs` and `discards[opp]`.
     */
    private fun analyzeOpponents(state: GameState, actor: Int, liveWall: Int) {
        val lateFactor = ((56.0 - liveWall) / 48.0).coerceIn(0.0, 1.0)
        var stamp = ++discardStamp
        if (stamp == 0) {
            oppDiscardedStamp.fill(0)
            recentDiscardStamp.fill(0)
            stamp = 1
            discardStamp = 1
        }
        for (p in 0 until NUM_PLAYERS) {
            val river = state.discards[p]
            if (river.isNotEmpty()) {
                val lastT = river[river.size - 1]
                if (lastT in 0 until NUM_TILE_TYPES) {
                    recentDiscardStamp[lastT] = stamp
                }
            }
        }
        val ld = state.lastDiscarded
        if (ld in 0 until NUM_TILE_TYPES) {
            recentDiscardStamp[ld] = stamp
        }
        anyOppThreat = false
        maxOppScaledThreat = 0.0

        for (opp in 0 until NUM_PLAYERS) {
            if (opp == actor) {
                oppScaledThreat[opp] = 0.0
                oppFlushSuit[opp] = -1
                continue
            }

            val base = opp * NUM_TILE_TYPES
            for (t in state.discards[opp]) {
                if (t in 0 until NUM_TILE_TYPES) {
                    oppDiscardedStamp[base + t] = stamp
                }
            }

            // Single pass over open melds: counts melds, suit distribution, and pungs/chows.
            val ps = state.players[opp]
            val chows = ps.openChows
            val pk = ps.pungsKongs
            var s0 = 0
            var s1 = 0
            var s2 = 0
            var openChows = 0
            var openPungs = 0
            for (ci in 0 until NUM_CHOW_TYPES) {
                val n = chows[ci]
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
                if (pk[t] != PlayerState.PK_NONE) {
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

            val melds = openChows + openPungs
            if (melds == 0) {
                oppFlushSuit[opp] = -1
                // Empirically calibrated closed-hand tenpai probability & avg discarder cost (~22.1).
                val tenpaiProb = 0.01 + 0.44 * lateFactor * (0.45 + 0.55 * lateFactor)
                val penalty = if (matchActive) {
                    matchOppDealInPenalty(opp, 18)
                } else {
                    22.0
                }
                val scaled = tenpaiProb * penalty
                oppScaledThreat[opp] = scaled
                if (scaled > maxOppScaledThreat) maxOppScaledThreat = scaled
                if (scaled > 0.0) anyOppThreat = true
                continue
            }

            val oppWind = state.seatWindTile(opp)
            val locked = lockedPatternPoints(ps, oppWind)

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

            // Empirically calibrated P(opp is tenpai | openMelds, liveWall).
            val tenpaiProb = when {
                melds >= 3 -> 0.55 + 0.31 * lateFactor
                melds == 2 -> 0.22 + 0.52 * lateFactor
                else -> 0.07 + 0.59 * lateFactor
            }

            // Empirically calibrated expected discarder liability (Zung Jung >25 rule).
            val lockedCost = if (locked > 25) {
                locked + 2.0 * (locked - 25)
            } else {
                locked * 1.15
            }
            var dealInPenalty = max(lockedCost, if (melds == 1) 15.4 else 12.0)
            if (flushSuit >= 0) {
                dealInPenalty = max(dealInPenalty, max(32.0, lockedCost + 24.0))
            }
            if (openPungs >= 2 && openChows == 0) {
                dealInPenalty = max(dealInPenalty, max(35.0, lockedCost + 20.0))
            }
            if (matchActive) {
                val vOpp = when {
                    flushSuit >= 0 -> max(locked + 30, 45)
                    openPungs >= 2 && openChows == 0 -> max(locked + 25, 35)
                    else -> max(locked + 10, 16)
                }
                dealInPenalty = matchOppDealInPenalty(opp, vOpp)
            }

            val scaled = tenpaiProb * dealInPenalty
            oppScaledThreat[opp] = scaled
            if (scaled > maxOppScaledThreat) maxOppScaledThreat = scaled
            if (scaled > 0.0) anyOppThreat = true
        }
    }

    /**
     * Expected extra penalty of discarding [tile] into an opponent (relative to a safe discard).
     * Accounts for Zung Jung's discarder liability above 25 points (`3 * val - 50` vs `25`),
     * kabe (adjacent tile depletion), opponent-discarded safety, and recent table discards.
     */
    private fun discardDanger(tile: Int, remaining: IntArray): Double {
        val remAfter = remaining[tile]
        val isSuited = tile < 27
        val suit = if (isSuited) tile / 9 else -1

        // Base deal-in probability for this tile given an opponent is tenpai (invariant across opponents).
        var baseRisk = if (!isSuited) {
            when {
                remAfter == 0 -> 0.002 // 4th copy: safe against pungs & pair waits
                remAfter == 1 -> 0.015
                remAfter == 2 -> 0.045
                else -> 0.085
            }
        } else {
            val rankRisk = when (tile % 9) {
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

        // Kabe (no-chance / one-chance): depleted adjacent ranks sharply reduce chow-wait risk.
        if (isSuited) {
            val kabeMult = when (tile % 9) {
                0 -> when (remaining[tile + 1]) {
                    0 -> 0.45
                    1 -> 0.78
                    else -> 1.0
                }
                8 -> when (remaining[tile - 1]) {
                    0 -> 0.45
                    1 -> 0.78
                    else -> 1.0
                }
                1 -> when (remaining[tile + 1]) {
                    0 -> 0.50
                    1 -> 0.65
                    else -> 1.0
                }
                7 -> when (remaining[tile - 1]) {
                    0 -> 0.50
                    1 -> 0.65
                    else -> 1.0
                }
                else -> {
                    val zL = remaining[tile - 1] == 0
                    val zR = remaining[tile + 1] == 0
                    when {
                        zL && zR -> 0.50
                        zL || zR -> 0.75
                        else -> 1.0
                    }
                }
            }
            baseRisk *= kabeMult
        }

        val stamp = discardStamp
        val isRecent = recentDiscardStamp[tile] == stamp
        var totalDanger = 0.0
        for (opp in 0 until NUM_PLAYERS) {
            val scaled = oppScaledThreat[opp]
            if (scaled == 0.0) continue

            var tileRisk = baseRisk
            // Empirically calibrated genbutsu/pass safety: a tile previously discarded by this
            // opponent is ~15-40x safer even without furiten; a tile discarded anywhere on the
            // table in the last round rarely hits an already-tenpai opponent.
            if (oppDiscardedStamp[opp * NUM_TILE_TYPES + tile] == stamp) {
                tileRisk *= 0.06
            } else if (isRecent) {
                tileRisk *= 0.20
            }

            // Open flush multiplier: tiles in their flush suit and honors are hot, off-suit cool.
            val flushSuit = oppFlushSuit[opp]
            if (flushSuit >= 0) {
                tileRisk *= when {
                    !isSuited -> 1.35
                    suit == flushSuit -> 2.1
                    else -> 0.32
                }
            }

            totalDanger += scaled * tileRisk
        }

        return totalDanger
    }

    // -------------------------------------------------------------------------
    // Finite-match score awareness (Phase E)
    // -------------------------------------------------------------------------

    private fun shouldDeclineLosingFinalHandHu(
        state: GameState,
        actor: Int,
        liveWall: Int,
        huScore: Int,
    ): Boolean {
        if (!config.matchAware || state.matchHandsRemaining != 1) return false
        val isReact = state.decisionType == DecisionType.ReactToDiscard
        if (isReact) {
            if (liveWall <= 0) return false
        } else {
            if (liveWall < 4) return false
        }
        val discarder = if (isReact) state.lastDiscarder else -1
        val scores = state.matchScores
        val myAfter = scores[actor] + ZjSettlement.computeDeltaForSeat(huScore, actor, discarder, actor)
        var maxOppAfter = Int.MIN_VALUE
        for (seat in 0 until NUM_PLAYERS) {
            if (seat == actor) continue
            val oppAfter = scores[seat] + ZjSettlement.computeDeltaForSeat(huScore, actor, discarder, seat)
            if (oppAfter > maxOppAfter) maxOppAfter = oppAfter
        }
        return myAfter < maxOppAfter
    }

    private fun prepareMatchContext(state: GameState, actor: Int) {
        val handsRem = state.matchHandsRemaining
        if (!config.matchAware || handsRem <= 0) {
            matchActive = false
            matchTrailingFinalHand = false
            matchClinchFinalHand = false
            return
        }
        val scores = state.matchScores
        val s0 = scores[0]
        val s1 = scores[1]
        val s2 = scores[2]
        val s3 = scores[3]
        if (handsRem != cachedMatchHandsRem ||
            s0 != cachedMatchS0 || s1 != cachedMatchS1 || s2 != cachedMatchS2 || s3 != cachedMatchS3
        ) {
            cachedMatchHandsRem = handsRem
            cachedMatchS0 = s0
            cachedMatchS1 = s1
            cachedMatchS2 = s2
            cachedMatchS3 = s3

            matchScoresBuf[0] = s0
            matchScoresBuf[1] = s1
            matchScoresBuf[2] = s2
            matchScoresBuf[3] = s3
            matchHandsRem = handsRem

            val r = handsRem - 1
            matchTau = if (r == 0) 0.0 else MATCH_TAU_1 * sqrt(r.toDouble())
            matchEstTau = if (r == 0) MATCH_EST_TAU_0 else matchTau
            matchScale = computeMatchScale(matchTau)
            matchScaleEst = if (r == 0) computeMatchScale(matchEstTau) else matchScale

            seatMatchPrepared.fill(false)
            val nextStamp = ++matchWinStamp
            if (nextStamp == 0) {
                matchWinGainStamps.fill(0)
                matchWinEstStamps.fill(0)
                matchDealInStamps.fill(0)
                matchWinStamp = 1
            }
        }

        matchActor = actor
        matchActorWinBase = actor * MATCH_WIN_CACHE_SIZE
        if (!seatMatchPrepared[actor]) {
            val myScore = matchScoresBuf[actor]
            var bestOpp = Int.MIN_VALUE
            for (seat in 0 until NUM_PLAYERS) {
                if (seat != actor && matchScoresBuf[seat] > bestOpp) {
                    bestOpp = matchScoresBuf[seat]
                }
            }
            val clinchFinalHand = handsRem == 1 && myScore >= bestOpp - 3
            seatMatchTrailingFinalHand[actor] = handsRem == 1 && myScore < bestOpp
            seatMatchClinchFinalHand[actor] = clinchFinalHand
            val uNoWin = expectedUtilityRandomOppWin(actor, matchTau)
            seatMatchUNoWin[actor] = uNoWin
            seatMatchUCurr[actor] = if (handsRem == 1) {
                val uActorAvgWin = if (clinchFinalHand) {
                    1.0
                } else {
                    0.40 * expectedUtilityActorWin(8.0, 0.0) +
                        0.40 * expectedUtilityActorWin(20.0, 0.0) +
                        0.20 * expectedUtilityActorWin(50.0, 0.0)
                }
                0.25 * uActorAvgWin + 0.75 * uNoWin
            } else {
                matchUtility(
                    matchScoresBuf[0].toDouble(),
                    matchScoresBuf[1].toDouble(),
                    matchScoresBuf[2].toDouble(),
                    matchScoresBuf[3].toDouble(),
                    actor,
                    matchTau,
                )
            }
            seatMatchUNoWinEst[actor] = if (handsRem == 1 && !clinchFinalHand) {
                expectedUtilityRandomOppWin(actor, matchEstTau)
            } else {
                uNoWin
            }
            seatMatchPrepared[actor] = true
        }
        matchTrailingFinalHand = seatMatchTrailingFinalHand[actor]
        matchClinchFinalHand = seatMatchClinchFinalHand[actor]
        matchUCurr = seatMatchUCurr[actor]
        matchUNoWin = seatMatchUNoWin[actor]
        matchUNoWinEst = seatMatchUNoWinEst[actor]
        matchActive = true
    }

    private fun winValueExact(score: Int): Double {
        val linear = 3.0 * score + config.denialBonus
        if (!matchActive) return linear
        val stamp = matchWinStamp
        if (score in 0 until MATCH_WIN_CACHE_SIZE) {
            val idx = matchActorWinBase + score
            if (matchWinGainStamps[idx] == stamp) {
                return matchWinGainCache[idx]
            }
            val uWin = expectedUtilityActorWin(score.toDouble(), matchTau)
            val value = matchScale * max(0.0, uWin - matchUNoWin) + MATCH_TIE_BREAKER * linear
            matchWinGainStamps[idx] = stamp
            matchWinGainCache[idx] = value
            return value
        }
        val uWin = expectedUtilityActorWin(score.toDouble(), matchTau)
        return matchScale * max(0.0, uWin - matchUNoWin) + MATCH_TIE_BREAKER * linear
    }

    private fun winValueEstCachedInt(score: Int): Double {
        if (matchHandsRem > 1 || matchClinchFinalHand) return winValueExact(score)
        val stamp = matchWinStamp
        if (score in 0 until MATCH_WIN_CACHE_SIZE) {
            val idx = matchActorWinBase + score
            if (matchWinEstStamps[idx] == stamp) {
                return matchWinEstCache[idx]
            }
            val linear = 3.0 * score + config.denialBonus
            val uWin = expectedUtilityActorWin(score.toDouble(), matchEstTau)
            val value = matchScaleEst * max(0.0, uWin - matchUNoWinEst) + MATCH_TIE_BREAKER * linear
            matchWinEstStamps[idx] = stamp
            matchWinEstCache[idx] = value
            return value
        }
        val linear = 3.0 * score + config.denialBonus
        val uWin = expectedUtilityActorWin(score.toDouble(), matchEstTau)
        return matchScaleEst * max(0.0, uWin - matchUNoWinEst) + MATCH_TIE_BREAKER * linear
    }

    private fun winValueEst(estScore: Double): Double {
        val linear = 3.0 * estScore + config.denialBonus
        if (!matchActive) return linear
        val s = estScore.coerceIn(1.0, 200.0)
        val lo = s.toInt()
        if (lo + 1 < MATCH_WIN_CACHE_SIZE) {
            val frac = s - lo
            val vLo = winValueEstCachedInt(lo)
            if (frac <= 1e-6) return vLo
            return vLo + frac * (winValueEstCachedInt(lo + 1) - vLo)
        }
        if (matchHandsRem > 1 || matchClinchFinalHand) {
            val uWin = expectedUtilityActorWin(s, matchTau)
            return matchScale * max(0.0, uWin - matchUNoWin) + MATCH_TIE_BREAKER * linear
        }
        val uWin = expectedUtilityActorWin(s, matchEstTau)
        return matchScaleEst * max(0.0, uWin - matchUNoWinEst) + MATCH_TIE_BREAKER * linear
    }

    private fun matchOppDealInPenalty(opp: Int, vOpp: Int): Double {
        val stamp = matchWinStamp
        if (vOpp in 0 until MATCH_WIN_CACHE_SIZE) {
            val idx = ((matchActor shl 2) + opp) * MATCH_WIN_CACHE_SIZE + vOpp
            if (matchDealInStamps[idx] == stamp) {
                return matchDealInCache[idx]
            }
            val vLo = max(5, vOpp / 2).toDouble()
            val vMid = vOpp.toDouble()
            val vHi = max(vOpp + 15, (vOpp * 9) / 5).toDouble()
            val uDealIn = 0.30 * utilityAfterOppWin(opp, vLo, actorDiscarded = true, tau = matchTau) +
                0.45 * utilityAfterOppWin(opp, vMid, actorDiscarded = true, tau = matchTau) +
                0.25 * utilityAfterOppWin(opp, vHi, actorDiscarded = true, tau = matchTau)
            val penalty = matchScale * max(0.0, matchUCurr - uDealIn)
            matchDealInStamps[idx] = stamp
            matchDealInCache[idx] = penalty
            return penalty
        }
        val vLo = max(5, vOpp / 2).toDouble()
        val vMid = vOpp.toDouble()
        val vHi = max(vOpp + 15, (vOpp * 9) / 5).toDouble()
        val uDealIn = 0.30 * utilityAfterOppWin(opp, vLo, actorDiscarded = true, tau = matchTau) +
            0.45 * utilityAfterOppWin(opp, vMid, actorDiscarded = true, tau = matchTau) +
            0.25 * utilityAfterOppWin(opp, vHi, actorDiscarded = true, tau = matchTau)
        return matchScale * max(0.0, matchUCurr - uDealIn)
    }

    private fun expectedUtilityActorWin(score: Double, tau: Double): Double {
        if (score <= 25.0) {
            return utilityAfterActorWin(score, -1, tau)
        }
        var sum = utilityAfterActorWin(score, -1, tau)
        val actor = matchActor
        for (opp in 0 until NUM_PLAYERS) {
            if (opp != actor) {
                sum += utilityAfterActorWin(score, opp, tau)
            }
        }
        return 0.25 * sum
    }

    private fun utilityAfterActorWin(score: Double, discarder: Int, tau: Double): Double {
        val actor = matchActor
        val winOnDiscardBig = discarder >= 0 && score > 25.0
        val discLoss = if (winOnDiscardBig) 3.0 * score - 50.0 else score
        val otherLoss = if (winOnDiscardBig) 25.0 else score
        val s0 = matchScoresBuf[0] + if (actor == 0) 3.0 * score else if (discarder == 0) -discLoss else -otherLoss
        val s1 = matchScoresBuf[1] + if (actor == 1) 3.0 * score else if (discarder == 1) -discLoss else -otherLoss
        val s2 = matchScoresBuf[2] + if (actor == 2) 3.0 * score else if (discarder == 2) -discLoss else -otherLoss
        val s3 = matchScoresBuf[3] + if (actor == 3) 3.0 * score else if (discarder == 3) -discLoss else -otherLoss
        return matchUtility(s0, s1, s2, s3, actor, tau)
    }

    private fun expectedUtilityRandomOppWin(actor: Int, tau: Double): Double {
        var total = 0.0
        for (opp in 0 until NUM_PLAYERS) {
            if (opp == actor) continue
            val uOpp = 0.40 * utilityAfterOppWin(opp, 8.0, actorDiscarded = false, tau = tau) +
                0.40 * utilityAfterOppWin(opp, 20.0, actorDiscarded = false, tau = tau) +
                0.20 * utilityAfterOppWin(opp, 50.0, actorDiscarded = false, tau = tau)
            total += uOpp
        }
        return total / 3.0
    }

    private fun utilityAfterOppWin(
        opp: Int,
        score: Double,
        actorDiscarded: Boolean,
        tau: Double,
    ): Double {
        val actor = matchActor
        if (score <= 25.0) {
            val s0 = matchScoresBuf[0] + if (opp == 0) 3.0 * score else -score
            val s1 = matchScoresBuf[1] + if (opp == 1) 3.0 * score else -score
            val s2 = matchScoresBuf[2] + if (opp == 2) 3.0 * score else -score
            val s3 = matchScoresBuf[3] + if (opp == 3) 3.0 * score else -score
            return matchUtility(s0, s1, s2, s3, actor, tau)
        }
        val discLoss = 3.0 * score - 50.0
        if (actorDiscarded) {
            val s0 = matchScoresBuf[0] + if (opp == 0) 3.0 * score else if (actor == 0) -discLoss else -25.0
            val s1 = matchScoresBuf[1] + if (opp == 1) 3.0 * score else if (actor == 1) -discLoss else -25.0
            val s2 = matchScoresBuf[2] + if (opp == 2) 3.0 * score else if (actor == 2) -discLoss else -25.0
            val s3 = matchScoresBuf[3] + if (opp == 3) 3.0 * score else if (actor == 3) -discLoss else -25.0
            return matchUtility(s0, s1, s2, s3, actor, tau)
        }
        // Opp wins NOT off actor with score > 25: 1/3 self-draw, 2/3 off one of the other two seats.
        val sSelf0 = matchScoresBuf[0] + if (opp == 0) 3.0 * score else -score
        val sSelf1 = matchScoresBuf[1] + if (opp == 1) 3.0 * score else -score
        val sSelf2 = matchScoresBuf[2] + if (opp == 2) 3.0 * score else -score
        val sSelf3 = matchScoresBuf[3] + if (opp == 3) 3.0 * score else -score
        var sum = matchUtility(sSelf0, sSelf1, sSelf2, sSelf3, actor, tau)
        for (other in 0 until NUM_PLAYERS) {
            if (other == opp || other == actor) continue
            val s0 = matchScoresBuf[0] + if (opp == 0) 3.0 * score else if (other == 0) -discLoss else -25.0
            val s1 = matchScoresBuf[1] + if (opp == 1) 3.0 * score else if (other == 1) -discLoss else -25.0
            val s2 = matchScoresBuf[2] + if (opp == 2) 3.0 * score else if (other == 2) -discLoss else -25.0
            val s3 = matchScoresBuf[3] + if (opp == 3) 3.0 * score else if (other == 3) -discLoss else -25.0
            sum += matchUtility(s0, s1, s2, s3, actor, tau)
        }
        return sum / 3.0
    }

    private fun computeMatchScale(tau: Double): Double {
        if (tau <= 0.0) return 76.0
        val uWin20 = 1.0 / (1.0 + 3.0 * exp(-80.0 / tau))
        val uOpp20 = 1.0 / (1.0 + exp(80.0 / tau) + 2.0)
        val diff = uWin20 - uOpp20
        return if (diff > 1e-4) 76.0 / diff else 76.0
    }

    private fun matchUtility(
        s0: Double,
        s1: Double,
        s2: Double,
        s3: Double,
        actor: Int,
        tau: Double,
    ): Double {
        val my = when (actor) {
            0 -> s0
            1 -> s1
            2 -> s2
            else -> s3
        }
        if (tau <= 0.0) {
            var tied = 1
            if (actor != 0) {
                if (s0 > my) return 0.0
                if (s0 == my) tied++
            }
            if (actor != 1) {
                if (s1 > my) return 0.0
                if (s1 == my) tied++
            }
            if (actor != 2) {
                if (s2 > my) return 0.0
                if (s2 == my) tied++
            }
            if (actor != 3) {
                if (s3 > my) return 0.0
                if (s3 == my) tied++
            }
            return 1.0 / tied
        }
        val invTau = 1.0 / tau
        var denom = 1.0
        if (actor != 0) {
            val d = (s0 - my) * invTau
            if (d > 30.0) return 0.0
            if (d > -30.0) denom += exp(d)
        }
        if (actor != 1) {
            val d = (s1 - my) * invTau
            if (d > 30.0) return 0.0
            if (d > -30.0) denom += exp(d)
        }
        if (actor != 2) {
            val d = (s2 - my) * invTau
            if (d > 30.0) return 0.0
            if (d > -30.0) denom += exp(d)
        }
        if (actor != 3) {
            val d = (s3 - my) * invTau
            if (d > 30.0) return 0.0
            if (d > -30.0) denom += exp(d)
        }
        return 1.0 / denom
    }

    companion object {
        private const val EV_EPS = 1e-6
        private const val MATCH_WIN_CACHE_SIZE = 128
        private const val MATCH_TAU_1 = 90.0
        private const val MATCH_EST_TAU_0 = 65.0
        private const val MATCH_TIE_BREAKER = 0.03

        /** SplitMix64 Zobrist keys for O(1) incremental concealed-hand hashing in 2-step 1-shanten. */
        private val CONCEALED_ZOBRIST: LongArray = LongArray(NUM_TILE_TYPES * 5).also { arr ->
            var state = -7046029254386353131L
            for (t in 0 until NUM_TILE_TYPES) {
                arr[t * 5] = 0L // count == 0 contributes 0 so empty tiles can be skipped
                for (c in 1..4) {
                    state += -7046029254386353131L
                    var z = state
                    z = (z xor (z ushr 30)) * -4658895280553007687L
                    z = (z xor (z ushr 27)) * -7723592293110705685L
                    arr[t * 5 + c] = z xor (z ushr 31)
                }
            }
        }

        private val Y_DRAW_ZOBRIST: LongArray = LongArray(NUM_TILE_TYPES).also { arr ->
            var state = 0x517CC1B727220A95L
            for (t in 0 until NUM_TILE_TYPES) {
                state += -7046029254386353131L
                var z = state
                z = (z xor (z ushr 30)) * -4658895280553007687L
                z = (z xor (z ushr 27)) * -7723592293110705685L
                arr[t] = z xor (z ushr 31)
            }
        }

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
