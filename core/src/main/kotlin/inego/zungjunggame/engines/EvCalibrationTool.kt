package inego.zungjunggame.engines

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
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Offline self-play empirical calibration collector for [EvEngine].
 *
 * Plays headless hands (with `allowChickenHands = true`, matching [EngineBattle]), records
 * public-information state features and [EvEngine] predictions at every ActOnHand discard,
 * and compares them against exact hand-end and opponent-hand ground truth.
 *
 * Never used at runtime by any engine; strictly a diagnostic / parameter-fitting CLI tool.
 */
object EvCalibrationTool {

    private class StatBucket {
        var n: Long = 0
        var wins: Long = 0
        var selfDrawWins: Long = 0
        var predProbSum: Double = 0.0
        var predScoreWinSum: Double = 0.0
        var actualScoreWinSum: Double = 0.0
        var netDeltaSum: Double = 0.0
        var nonWinDeltaSum: Double = 0.0
        var nonWinCount: Long = 0

        fun record(
            won: Boolean,
            selfDraw: Boolean,
            predProb: Double,
            predScore: Double,
            actualWinScore: Int,
            netDelta: Int,
        ) {
            n++
            predProbSum += predProb
            netDeltaSum += netDelta
            if (won) {
                wins++
                if (selfDraw) selfDrawWins++
                predScoreWinSum += predScore
                actualScoreWinSum += actualWinScore
            } else {
                nonWinCount++
                nonWinDeltaSum += netDelta
            }
        }
    }

    private class RiskBucket {
        var n: Long = 0
        var hits: Long = 0
        var huScoreHitSum: Double = 0.0
        var liabilityHitSum: Double = 0.0

        fun record(hit: Boolean, huScore: Int) {
            n++
            if (hit) {
                hits++
                huScoreHitSum += huScore
                val cost = if (huScore > 25) huScore + 2 * (huScore - 25) else huScore
                liabilityHitSum += cost
            }
        }
    }

    private class OppThreatBucket {
        var n: Long = 0
        var tenpai: Long = 0
        var tenpaiWaitScoreSum: Double = 0.0
        var tenpaiWaitCount: Long = 0
    }

    private class DiscardSnapshot {
        var actor: Int = 0
        var liveWall: Int = 0
        var openMelds: Int = 0
        var def: Int = 0
        var accOrOuts: Int = 0
        var predProb: Double = 0.0
        var predScore: Double = 0.0
    }

    private fun wallBucket(liveWall: Int): Int = when {
        liveWall < 16 -> 0
        liveWall < 32 -> 1
        liveWall < 48 -> 2
        else -> 3
    }

    private fun wallLabel(b: Int): String = when (b) {
        0 -> "00-15"
        1 -> "16-31"
        2 -> "32-47"
        else -> "48+  "
    }

    private fun outsBucket(outs: Int): Int = when {
        outs <= 2 -> 0
        outs <= 4 -> 1
        outs <= 6 -> 2
        outs <= 9 -> 3
        else -> 4
    }

    private fun outsLabel(b: Int): String = when (b) {
        0 -> "1-2  "
        1 -> "3-4  "
        2 -> "5-6  "
        3 -> "7-9  "
        else -> "10+  "
    }

    private fun accBucket(acc: Int): Int = when {
        acc <= 6 -> 0
        acc <= 12 -> 1
        acc <= 20 -> 2
        acc <= 32 -> 3
        else -> 4
    }

    private fun accLabel(b: Int): String = when (b) {
        0 -> "1-6  "
        1 -> "7-12 "
        2 -> "13-20"
        3 -> "21-32"
        else -> "33+  "
    }

    private fun scoreBucket(score: Double): Int = when {
        score < 8.0 -> 0
        score < 15.0 -> 1
        score < 25.0 -> 2
        score < 40.0 -> 3
        score < 65.0 -> 4
        else -> 5
    }

    private fun scoreLabel(b: Int): String = when (b) {
        0 -> "<8   "
        1 -> "8-15 "
        2 -> "15-25"
        3 -> "25-40"
        4 -> "40-65"
        else -> "65+  "
    }

    private fun tileClass(tile: Int): Int {
        if (tile >= 27) return 0
        val r = tile % 9
        return when {
            r == 0 || r == 8 -> 1
            r == 1 || r == 7 -> 2
            else -> 3
        }
    }

    private fun tileClassLabel(tc: Int): String = when (tc) {
        0 -> "Honor"
        1 -> "1/9  "
        2 -> "2/8  "
        else -> "3-7  "
    }

    @JvmStatic
    fun main(args: Array<String>) {
        var totalHands = 20_000
        var mode = "mix"
        var seed = 20261128L

        for (arg in args) {
            when {
                arg.startsWith("hands=") -> totalHands = arg.substringAfter('=').toInt()
                arg.startsWith("mode=") -> mode = arg.substringAfter('=').lowercase(Locale.ROOT)
                arg.startsWith("seed=") -> seed = arg.substringAfter('=').toLong()
            }
        }

        val ev = EvEngine()
        val defEngine = DefaultEngine()
        val predictor = EvEngine()

        // Offense stats
        val tenpaiGrid = Array(5) { Array(4) { StatBucket() } } // outsBucket x wallBucket
        val tenpaiOpenSplit = Array(2) { Array(4) { StatBucket() } } // closed/open x wallBucket
        val shanten1Grid = Array(5) { Array(4) { StatBucket() } } // accBucket x wallBucket
        val shanten1OpenSplit = Array(2) { Array(4) { StatBucket() } } // closed/open x wallBucket
        val shanten2Grid = Array(5) { Array(4) { StatBucket() } } // accBucket x wallBucket
        val shanten3Grid = Array(4) { StatBucket() } // wallBucket
        val defWallDenial = Array(4) { Array(4) { StatBucket() } } // def(0..3+) x wallBucket
        val scoreCalib = Array(4) { Array(6) { StatBucket() } } // def(0..3+) x scoreBucket

        // Opponent threat stats
        val oppTenpaiGrid = Array(4) { Array(4) { OppThreatBucket() } } // min(melds,3) x wallBucket
        // Opponent value categories when tenpai:
        // 0=closed, 1=1-meld, 2=2-meld normal, 3=3-meld normal, 4=open flush(2+m), 5=open all-pungs(2+p,0c)
        val oppValueCat = Array(6) { RiskBucket() }

        // Per-tile deal-in risk given opp is tenpai (over actor's legal discard tiles)
        val tileRemRisk = Array(4) { Array(4) { RiskBucket() } } // tileClass x min(rem,3)
        val oppDiscRisk = Array(4) { Array(2) { RiskBucket() } } // tileClass x oppDiscarded(0/1)
        val flushSuitRisk = Array(3) { RiskBucket() } // 0=sameSuit, 1=otherSuit, 2=honor (when oppFlushSuit>=0)
        val allPungsRisk = Array(2) { Array(4) { RiskBucket() } } // isSuited(0=honor,1=suited) x min(rem,3)
        // Kabe (no-chance / one-chance) for suited tiles:
        // 0=1/9 w/ rem(2/8)==0, 1=1/9 w/ rem(2/8)==1, 2=1/9 w/ rem(2/8)>=2
        // 3=2/8 w/ rem(3/7)==0, 4=2/8 w/ rem(3/7)==1, 5=2/8 w/ rem(3/7)>=2
        // 6=3-7 w/ both neighbors rem==0, 7=3-7 w/ one neighbor rem==0, 8=3-7 w/ both neighbors rem>0
        val kabeRisk = Array(9) { RiskBucket() }
        // Recent discard (any seat discarded this tile within last 4 or 8 discards of table)
        val recentDiscRisk = Array(3) { RiskBucket() } // 0=not recent, 1=5-8 turns ago, 2=last 4 turns
        // Suji risk (suited tiles, tile itself NOT discarded by opp):
        // 0=no suji, 1=1/9 w/ 4/6 disc, 2=2/8 w/ 5 disc, 3=3/7 w/ 6/4 disc, 4=4/5/6 w/ one side, 5=4/5/6 w/ both sides
        val sujiRisk = Array(6) { RiskBucket() }
        // OpenFlush breakdown: (0=2m-mixed, 1=2m-pure, 2=3m-mixed, 3=3m-pure) x (0=sameSuit, 1=otherSuit, 2=honor)
        val flushDetailRisk = Array(4) { Array(3) { RiskBucket() } }
        // Actual deal-in autopsy when ev-v3 throws a winning tile:
        // by actor (minDef 0..3) x (0=wall<=16, 1=wall>16)
        val dealInByDefWall = Array(4) { Array(2) { RiskBucket() } }
        // by actor minDef (0..3) x (0=score<=25, 1=score>25)
        val dealInByDefBig = Array(4) { Array(2) { RiskBucket() } }
        // by winner visible threat cat (0..5)
        val dealInByOppCat = Array(6) { RiskBucket() }

        val choices = ChoiceList()
        val trialHand = PlayerState()
        val oppTrialHand = PlayerState()
        val acceptBuf = BooleanArray(NUM_TILE_TYPES)
        val oppDiscardedFlag = IntArray(NUM_PLAYERS * NUM_TILE_TYPES)
        var oppStamp = 0
        val recentRing = IntArray(8) { -1 }
        var recentPos = 0
        var lastEvDiscardActor = -1
        var lastEvDiscardDef = 0
        var lastEvDiscardWall = 0
        val lastEvOppCat = IntArray(NUM_PLAYERS)

        val snapPool = Array(128) { DiscardSnapshot() }
        val startNanos = System.nanoTime()

        var handsWon = 0L
        var handsDraw = 0L
        var selfDrawTotal = 0L
        var discardWinTotal = 0L

        for (h in 0 until totalHands) {
            val useSelf = when (mode) {
                "self" -> true
                "vs-default" -> false
                else -> (h and 1) == 1
            }
            val engines = if (useSelf) listOf(ev) else listOf(ev, defEngine)
            val seatToEngine = if (useSelf) {
                intArrayOf(0, 0, 0, 0)
            } else {
                // Alternate seating pairs
                if (((h shr 1) and 1) == 0) intArrayOf(0, 1, 0, 1) else intArrayOf(1, 0, 1, 0)
            }

            val rng = Random(seed + h.toLong() * 0x9E3779B97F4A7C15UL.toLong())
            val state = GameState.generateRandom(
                rng = rng,
                eastSeat = h % NUM_PLAYERS,
                allowChickenHands = true,
            )

            var snapCount = 0
            recentRing.fill(-1)
            recentPos = 0
            lastEvDiscardActor = -1

            while (!state.isTerminal()) {
                state.enumerateChoicesInto(choices)
                if (choices.isEmpty()) break

                val actor = state.currentPlayer
                val engIdx = seatToEngine[actor]
                val decision = engines[engIdx].select(state, choices)
                val chosen = choices[decision.choiceIndex]

                if (state.decisionType == DecisionType.ReactToDiscard &&
                    chosen.kind == ChoiceKind.Hu &&
                    lastEvDiscardActor >= 0 &&
                    actor != lastEvDiscardActor
                ) {
                    val huSc = chosen.huScore()
                    val db = min(lastEvDiscardDef, 3)
                    val wb2 = if (lastEvDiscardWall <= 16) 0 else 1
                    dealInByDefWall[db][wb2].record(true, huSc)
                    dealInByDefBig[db][if (huSc > 25) 1 else 0].record(true, huSc)
                    dealInByOppCat[lastEvOppCat[actor]].record(true, huSc)
                    lastEvDiscardActor = -1
                } else if (state.decisionType == DecisionType.ActOnHand) {
                    lastEvDiscardActor = -1
                }

                if (state.decisionType == DecisionType.ActOnHand && chosen.kind == ChoiceKind.Discard) {
                    val liveWall = state.liveWallSize
                    val wb = wallBucket(liveWall)
                    val hand = state.players[actor]
                    val remaining = state.unknownTileCountsByPlayer[actor]
                    val tile = chosen.tile()

                    // 1. Offense snapshot (only on ev-v3 seats so offense reflects EvEngine policy)
                    if (engIdx == 0 && snapCount < snapPool.size && hand.concealed[tile] > 0) {
                        trialHand.copyFrom(hand)
                        trialHand.concealed[tile]--
                        trialHand.activeConcealedTileCount = -1
                        val openMelds = Deficiency.countOpenMelds(trialHand)
                        val def = DeficiencyFast.handDeficiencyFast(trialHand, openMelds)
                        val seatWind = state.seatWindTile(actor)

                        var accOrOuts = 0
                        var predProb = 0.0
                        var predScore = 0.0

                        if (def <= 0) {
                            DeficiencyFast.acceptanceTiles(trialHand, remaining, 0, acceptBuf)
                            val meldsNeeded = max(0, 4 - openMelds)
                            val isClosed = openMelds == 0
                            var outs = 0
                            var scoreSum = 0.0
                            for (y in 0 until NUM_TILE_TYPES) {
                                if (!acceptBuf[y]) continue
                                val avail = remaining[y]
                                if (avail <= 0) continue
                                trialHand.concealed[y]++
                                val isWin = HuCheck.canDecompose(trialHand.concealed, meldsNeeded) ||
                                    (isClosed && (HuCheck.isSevenPairsHand(trialHand.concealed) ||
                                        HuCheck.isThirteenTerminalsHand(trialHand.concealed)))
                                if (isWin) {
                                    val sc = Scoring.computeHandScoreValue(
                                        ps = trialHand,
                                        playerIndex = actor,
                                        eastSeat = state.eastSeat,
                                        allowChickenHands = state.allowChickenHands,
                                        winningTile = y,
                                    )
                                    if (sc > 0) {
                                        outs += avail
                                        scoreSum += avail * sc
                                    }
                                }
                                trialHand.concealed[y]--
                            }
                            accOrOuts = outs
                            predProb = predictor.tenpaiWinProbability(outs, liveWall)
                            predScore = if (outs > 0) scoreSum / outs else 0.0
                        } else {
                            val acc = DeficiencyFast.acceptanceCountFast(trialHand, remaining, def, openMelds)
                            val lockedBase = if (openMelds == 0) 0 else predictor.lockedPatternPoints(trialHand, seatWind)
                            accOrOuts = acc
                            predProb = predictor.completionProbability(def, acc, liveWall)
                            predScore = predictor.estimatePatternScore(
                                trialHand, seatWind, remaining, def, openMelds, lockedBase,
                            )
                        }

                        val snap = snapPool[snapCount++]
                        snap.actor = actor
                        snap.liveWall = liveWall
                        snap.openMelds = openMelds
                        snap.def = def
                        snap.accOrOuts = accOrOuts
                        snap.predProb = predProb
                        snap.predScore = predScore

                        lastEvDiscardActor = actor
                        lastEvDiscardDef = def
                        lastEvDiscardWall = liveWall
                        dealInByDefWall[min(def, 3)][if (liveWall <= 16) 0 else 1].n++
                    }

                    // 2. Opponent threat & per-tile deal-in risk ground truth (on ev-v3 seats)
                    if (engIdx == 0) {
                        var stamp = ++oppStamp
                        if (stamp == 0) {
                            oppDiscardedFlag.fill(0)
                            stamp = 1
                            oppStamp = 1
                        }
                        for (opp in 0 until NUM_PLAYERS) {
                            if (opp == actor) continue
                            val base = opp * NUM_TILE_TYPES
                            for (dt in state.discards[opp]) {
                                if (dt in 0 until NUM_TILE_TYPES) {
                                    oppDiscardedFlag[base + dt] = stamp
                                }
                            }
                            val oppPs = state.players[opp]
                            val oppOpenMelds = Deficiency.countOpenMelds(oppPs)
                            val oppDef = DeficiencyFast.handDeficiencyFast(oppPs, oppOpenMelds)
                            val mb = min(oppOpenMelds, 3)
                            val tb = oppTenpaiGrid[mb][wb]
                            tb.n++

                            // Classify opponent visible threat (always recorded for deal-in autopsy)
                            var s0 = 0
                            var s1 = 0
                            var s2 = 0
                            var openHonors = 0
                            var openChows = 0
                            var openPungs = 0
                            for (ci in 0 until NUM_CHOW_TYPES) {
                                val n = oppPs.openChows[ci]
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
                                if (oppPs.pungsKongs[t] != PlayerState.PK_NONE) {
                                    openPungs++
                                    if (t < 27) {
                                        when (t / 9) {
                                            0 -> s0++
                                            1 -> s1++
                                            else -> s2++
                                        }
                                    } else {
                                        openHonors++
                                    }
                                }
                            }
                            val nonZeroSuits = (if (s0 > 0) 1 else 0) + (if (s1 > 0) 1 else 0) + (if (s2 > 0) 1 else 0)
                            val flushSuit = if (oppOpenMelds >= 2 && nonZeroSuits == 1) {
                                when {
                                    s0 > 0 -> 0
                                    s1 > 0 -> 1
                                    else -> 2
                                }
                            } else {
                                -1
                            }
                            val isAllPungs = openPungs >= 2 && openChows == 0
                            val valCat = when {
                                flushSuit >= 0 -> 4
                                isAllPungs -> 5
                                oppOpenMelds == 0 -> 0
                                oppOpenMelds == 1 -> 1
                                oppOpenMelds == 2 -> 2
                                else -> 3
                            }
                            lastEvOppCat[opp] = valCat

                            if (oppDef <= 0) {
                                tb.tenpai++
                                val flushDetailIdx = if (flushSuit >= 0) {
                                    (if (oppOpenMelds >= 3) 2 else 0) + (if (openHonors == 0) 1 else 0)
                                } else {
                                    -1
                                }

                                // Evaluate every distinct tile in actor's hand against tenpai opp
                                oppTrialHand.copyFrom(oppPs)
                                oppTrialHand.activeConcealedTileCount = -1
                                val oppMeldsNeeded = max(0, 4 - oppOpenMelds)
                                val oppClosed = oppOpenMelds == 0
                                for (t in 0 until NUM_TILE_TYPES) {
                                    if (hand.concealed[t] <= 0) continue
                                    oppTrialHand.concealed[t]++
                                    val isOppWin = HuCheck.canDecompose(oppTrialHand.concealed, oppMeldsNeeded) ||
                                        (oppClosed && (HuCheck.isSevenPairsHand(oppTrialHand.concealed) ||
                                            HuCheck.isThirteenTerminalsHand(oppTrialHand.concealed)))
                                    val huScore = if (isOppWin) {
                                        Scoring.computeHandScoreValue(
                                            ps = oppTrialHand,
                                            playerIndex = opp,
                                            eastSeat = state.eastSeat,
                                            allowChickenHands = state.allowChickenHands,
                                            winningTile = t,
                                        )
                                    } else {
                                        -1
                                    }
                                    oppTrialHand.concealed[t]--
                                    val hit = huScore > 0
                                    val rem = min(remaining[t], 3)
                                    val tc = tileClass(t)

                                    tileRemRisk[tc][rem].record(hit, huScore)
                                    val oppDisc = if (oppDiscardedFlag[base + t] == stamp) 1 else 0
                                    oppDiscRisk[tc][oppDisc].record(hit, huScore)

                                    var inLast4 = false
                                    var inPrev4 = false
                                    for (k in 1..4) {
                                        if (recentRing[(recentPos - k) and 7] == t) inLast4 = true
                                    }
                                    if (!inLast4) {
                                        for (k in 5..8) {
                                            if (recentRing[(recentPos - k) and 7] == t) inPrev4 = true
                                        }
                                    }
                                    val recBucket = when {
                                        inLast4 -> 2
                                        inPrev4 -> 1
                                        else -> 0
                                    }
                                    recentDiscRisk[recBucket].record(hit, huScore)

                                    if (t < 27 && oppDisc == 0) {
                                        val r = t % 9
                                        val sujiB = when (r) {
                                            0 -> if (oppDiscardedFlag[base + t + 3] == stamp) 1 else 0
                                            8 -> if (oppDiscardedFlag[base + t - 3] == stamp) 1 else 0
                                            1 -> if (oppDiscardedFlag[base + t + 3] == stamp) 2 else 0
                                            7 -> if (oppDiscardedFlag[base + t - 3] == stamp) 2 else 0
                                            2 -> if (oppDiscardedFlag[base + t + 3] == stamp) 3 else 0
                                            6 -> if (oppDiscardedFlag[base + t - 3] == stamp) 3 else 0
                                            else -> {
                                                val dL = oppDiscardedFlag[base + t - 3] == stamp
                                                val dR = oppDiscardedFlag[base + t + 3] == stamp
                                                when {
                                                    dL && dR -> 5
                                                    dL || dR -> 4
                                                    else -> 0
                                                }
                                            }
                                        }
                                        sujiRisk[sujiB].record(hit, huScore)
                                    }

                                    if (hit) {
                                        tb.tenpaiWaitScoreSum += huScore
                                        tb.tenpaiWaitCount++
                                    }
                                    oppValueCat[valCat].record(hit, huScore)

                                    if (flushSuit >= 0) {
                                        val fb = when {
                                            t >= 27 -> 2
                                            t / 9 == flushSuit -> 0
                                            else -> 1
                                        }
                                        flushSuitRisk[fb].record(hit, huScore)
                                        flushDetailRisk[flushDetailIdx][fb].record(hit, huScore)
                                    }
                                    if (isAllPungs) {
                                        allPungsRisk[if (t < 27) 1 else 0][rem].record(hit, huScore)
                                    }
                                    if (t < 27) {
                                        val r = t % 9
                                        val sBase = t - r
                                        val kb = when (r) {
                                            0 -> min(remaining[sBase + 1], 2)
                                            8 -> min(remaining[sBase + 7], 2)
                                            1 -> 3 + min(remaining[sBase + 2], 2)
                                            7 -> 3 + min(remaining[sBase + 6], 2)
                                            else -> {
                                                val zLeft = remaining[t - 1] == 0
                                                val zRight = remaining[t + 1] == 0
                                                when {
                                                    zLeft && zRight -> 6
                                                    zLeft || zRight -> 7
                                                    else -> 8
                                                }
                                            }
                                        }
                                        kabeRisk[kb].record(hit, huScore)
                                    }
                                }
                            }
                        }
                    }

                    recentRing[recentPos] = tile
                    recentPos = (recentPos + 1) and 7
                }

                state.applyChoice(chosen)
            }

            // Back-attribute hand outcome to buffered offense snapshots
            val handScore = state.handScore
            val winnerSeat = if (handScore > 0) state.terminalWinnerSeat() else -1
            val discarderSeat = if (handScore > 0) state.terminalDiscarderSeat() else -1
            val isSelfDraw = winnerSeat >= 0 && (discarderSeat < 0 || discarderSeat == winnerSeat)
            val deltas = state.computeScoreDeltas()

            if (winnerSeat >= 0) {
                handsWon++
                if (isSelfDraw) selfDrawTotal++ else discardWinTotal++
            } else {
                handsDraw++
            }

            for (s in 0 until snapCount) {
                val snap = snapPool[s]
                val won = snap.actor == winnerSeat
                val wb = wallBucket(snap.liveWall)
                val db = min(snap.def, 3)
                val openIdx = if (snap.openMelds == 0) 0 else 1

                defWallDenial[db][wb].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])
                scoreCalib[db][scoreBucket(snap.predScore)].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])

                when (snap.def) {
                    0 -> {
                        if (snap.accOrOuts > 0) {
                            tenpaiGrid[outsBucket(snap.accOrOuts)][wb].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])
                            tenpaiOpenSplit[openIdx][wb].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])
                        }
                    }
                    1 -> {
                        if (snap.accOrOuts > 0) {
                            shanten1Grid[accBucket(snap.accOrOuts)][wb].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])
                            shanten1OpenSplit[openIdx][wb].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])
                        }
                    }
                    2 -> {
                        if (snap.accOrOuts > 0) {
                            shanten2Grid[accBucket(snap.accOrOuts)][wb].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])
                        }
                    }
                    else -> {
                        shanten3Grid[wb].record(won, isSelfDraw, snap.predProb, snap.predScore, handScore, deltas[snap.actor])
                    }
                }
            }
        }

        val elapsed = (System.nanoTime() - startNanos) / 1_000_000_000.0
        println(
            String.format(
                Locale.US,
                "=== EvEngine Empirical Calibration (%d hands, mode=%s, seed=%d, %.2fs = %.0f hands/s) ===",
                totalHands, mode, seed, elapsed, totalHands / elapsed,
            ),
        )
        println(
            String.format(
                Locale.US,
                "Hand outcomes: wins=%d (%.1f%%: selfDraw=%.1f%%, discard=%.1f%%), draws=%d (%.1f%%)",
                handsWon, 100.0 * handsWon / totalHands,
                100.0 * selfDrawTotal / max(1L, handsWon),
                100.0 * discardWinTotal / max(1L, handsWon),
                handsDraw, 100.0 * handsDraw / totalHands,
            ),
        )

        // 1. Tenpai win probability & score
        println("\n--- 1. TENPAI (def=0): P(win) actual vs pred, E[winScore] actual vs pred ---")
        println("Outs  | Wall  |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (ob in 0 until 5) {
            for (wb in 0 until 4) {
                printStatRow("${outsLabel(ob)} | ${wallLabel(wb)}", tenpaiGrid[ob][wb])
            }
        }
        println("\n--- 1b. TENPAI Closed vs Open by Wall ---")
        println("State  | Wall  |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (oi in 0..1) {
            val lbl = if (oi == 0) "Closed" else "Open  "
            for (wb in 0 until 4) {
                printStatRow("$lbl | ${wallLabel(wb)}", tenpaiOpenSplit[oi][wb])
            }
        }

        // 2. 1-shanten
        println("\n--- 2. 1-SHANTEN (def=1): P(win) actual vs pred, E[winScore] actual vs pred ---")
        println("Acc   | Wall  |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (ab in 0 until 5) {
            for (wb in 0 until 4) {
                printStatRow("${accLabel(ab)} | ${wallLabel(wb)}", shanten1Grid[ab][wb])
            }
        }
        println("\n--- 2b. 1-SHANTEN Closed vs Open by Wall ---")
        println("State  | Wall  |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (oi in 0..1) {
            val lbl = if (oi == 0) "Closed" else "Open  "
            for (wb in 0 until 4) {
                printStatRow("$lbl | ${wallLabel(wb)}", shanten1OpenSplit[oi][wb])
            }
        }

        // 3. 2-shanten & 3+-shanten
        println("\n--- 3. 2-SHANTEN (def=2): P(win) actual vs pred ---")
        println("Acc   | Wall  |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (ab in 0 until 5) {
            for (wb in 0 until 4) {
                printStatRow("${accLabel(ab)} | ${wallLabel(wb)}", shanten2Grid[ab][wb])
            }
        }
        println("\n--- 3b. 3+-SHANTEN (def>=3) by Wall ---")
        println("Wall  |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (wb in 0 until 4) {
            printStatRow(wallLabel(wb), shanten3Grid[wb])
        }

        // 4. Score calibration (predScore vs actual win score) & Empirical Denial Bonus
        println("\n--- 4. SCORE CALIBRATION (def x predScore bucket): actual winScore vs predScore ---")
        println("Def | PredSc |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (db in 0 until 4) {
            for (sb in 0 until 6) {
                val b = scoreCalib[db][sb]
                if (b.n < 50) continue
                printStatRow("d=$db | ${scoreLabel(sb)}", b)
            }
        }
        println("\n--- 4b. EMPIRICAL DENIAL VALUE (-E[delta | did NOT win]) by def x wall ---")
        println("Def | Wall  |       N |  ActualP |    PredP | Ratio | ActSc | PredSc | E[delta] | NonWinLoss")
        for (db in 0 until 4) {
            for (wb in 0 until 4) {
                printStatRow("d=$db | ${wallLabel(wb)}", defWallDenial[db][wb])
            }
        }

        // 5. Opponent Tenpai probability
        println("\n--- 5. OPPONENT TENPAI PROBABILITY P(oppDef==0 | melds, wall) ---")
        println("Melds | Wall  |       N |  ActTenp | PredTenp | AvgWaitSc")
        for (m in 0..3) {
            for (wb in 0 until 4) {
                val tb = oppTenpaiGrid[m][wb]
                if (tb.n == 0L) continue
                val midWall = when (wb) {
                    0 -> 8.0
                    1 -> 24.0
                    2 -> 40.0
                    else -> 58.0
                }
                val late = ((56.0 - midWall) / 48.0).coerceIn(0.0, 1.0)
                val pred = when (m) {
                    0 -> 0.02 + 0.24 * late
                    1 -> 0.04 + 0.28 * late
                    2 -> 0.18 + 0.42 * late
                    else -> 0.50 + 0.35 * late
                }
                val avgSc = if (tb.tenpaiWaitCount > 0) tb.tenpaiWaitScoreSum / tb.tenpaiWaitCount else 0.0
                println(
                    String.format(
                        Locale.US,
                        "m=%d   | %s | %7d | %7.2f%% | %7.2f%% | %8.2f",
                        m, wallLabel(wb), tb.n, 100.0 * tb.tenpai / tb.n, 100.0 * pred, avgSc,
                    ),
                )
            }
        }

        // 6. Opponent Deal-in Value by Threat Category
        println("\n--- 6. OPPONENT DEAL-IN VALUE & HIT RATE BY THREAT CATEGORY (given opp tenpai) ---")
        val catNames = arrayOf("Closed(0m)", "1-meld    ", "2m-normal ", "3m-normal ", "OpenFlush ", "OpenPungs ")
        println("Category   |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (c in catNames.indices) {
            printRiskRow(catNames[c], oppValueCat[c])
        }

        // 7. Per-tile Deal-in Risk (given opp tenpai)
        println("\n--- 7. PER-TILE DEAL-IN RISK P(hit | opp tenpai) BY CLASS x REMAINING ---")
        println("Class | Rem |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (tc in 0..3) {
            for (rem in 0..3) {
                printRiskRow("${tileClassLabel(tc)} | r=$rem", tileRemRisk[tc][rem])
            }
        }

        println("\n--- 7b. OPPONENT-DISCARDED MULTIPLIER (same tile previously discarded by opp) ---")
        println("Class | OppDisc |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (tc in 0..3) {
            for (d in 0..1) {
                printRiskRow("${tileClassLabel(tc)} | disc=$d ", oppDiscRisk[tc][d])
            }
        }

        println("\n--- 7c. OPEN FLUSH SUIT MULTIPLIER (when oppFlushSuit >= 0) ---")
        val fNames = arrayOf("SameSuit ", "OtherSuit", "Honor    ")
        println("Relation  |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (f in 0..2) {
            printRiskRow(fNames[f], flushSuitRisk[f])
        }

        println("\n--- 7d. OPEN ALL-PUNGS RISK (openPungs>=2, openChows==0) BY SUITED x REMAINING ---")
        println("Type   | Rem |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (su in 0..1) {
            val tl = if (su == 0) "Honor " else "Suited"
            for (rem in 0..3) {
                printRiskRow("$tl | r=$rem", allPungsRisk[su][rem])
            }
        }

        println("\n--- 7e. KABE / NO-CHANCE / ONE-CHANCE RISK (suited tiles) ---")
        val kNames = arrayOf(
            "1/9 rem(2/8)=0 ", "1/9 rem(2/8)=1 ", "1/9 rem(2/8)=2+",
            "2/8 rem(3/7)=0 ", "2/8 rem(3/7)=1 ", "2/8 rem(3/7)=2+",
            "3-7 bothAdj=0  ", "3-7 oneAdj=0   ", "3-7 bothAdj>0  ",
        )
        println("Kabe Bucket     |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (k in kNames.indices) {
            printRiskRow(kNames[k], kabeRisk[k])
        }

        println("\n--- 7f. RECENT TABLE DISCARD (discarded by any seat in last 4 / 5-8 turns) ---")
        println("Recent    |        N |  HitRate | AvgHuSc | AvgDiscCost")
        printRiskRow("None      ", recentDiscRisk[0])
        printRiskRow("Turns 5-8 ", recentDiscRisk[1])
        printRiskRow("Turns 1-4 ", recentDiscRisk[2])

        println("\n--- 7g. SUJI SAFETY (suited, not opp-discarded) ---")
        val sNames = arrayOf("NoSuji        ", "1/9 (4/6 disc)", "2/8 (5 disc)  ", "3/7 (6/4 disc)", "4-6 (one side)", "4-6 (both)    ")
        println("Suji Bucket    |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (i in sNames.indices) {
            printRiskRow(sNames[i], sujiRisk[i])
        }

        println("\n--- 7h. OPEN FLUSH DETAIL (2m/3m x mixed/pure) ---")
        val fdNames = arrayOf("2m-mixed", "2m-pure ", "3m-mixed", "3m-pure ")
        println("FlushType | Relation  |        N |  HitRate | AvgHuSc | AvgDiscCost")
        for (fd in 0..3) {
            for (f in 0..2) {
                printRiskRow("${fdNames[fd]}  | ${fNames[f]}", flushDetailRisk[fd][f])
            }
        }

        println("\n--- 8. EV-V3 ACTUAL DEAL-IN AUTOPSY (by own def x wall & >25 liability) ---")
        println("Def | Wall   | Discards | DealIns | DealIn% | AvgHuSc | AvgCost | TotalCost")
        for (d in 0..3) {
            for (w in 0..1) {
                val b = dealInByDefWall[d][w]
                if (b.n == 0L) continue
                val wl = if (w == 0) "<=16  " else ">16   "
                val avgHu = if (b.hits > 0) b.huScoreHitSum / b.hits else 0.0
                val avgCost = if (b.hits > 0) b.liabilityHitSum / b.hits else 0.0
                println(
                    String.format(
                        Locale.US,
                        "d=%d | %s | %8d | %7d | %6.2f%% | %7.2f | %7.2f | %9.0f",
                        d, wl, b.n, b.hits, 100.0 * b.hits / b.n, avgHu, avgCost, b.liabilityHitSum,
                    ),
                )
            }
        }
        println("\n--- 8b. EV-V3 DEAL-INS BY DEF x BIG(>25) ---")
        println("Def | Size | DealIns | AvgHuSc | AvgCost | TotalCost")
        for (d in 0..3) {
            for (big in 0..1) {
                val b = dealInByDefBig[d][big]
                if (b.hits == 0L) continue
                val sl = if (big == 0) "<=25" else ">25 "
                println(
                    String.format(
                        Locale.US,
                        "d=%d | %s | %7d | %7.2f | %7.2f | %9.0f",
                        d, sl, b.hits, b.huScoreHitSum / b.hits, b.liabilityHitSum / b.hits, b.liabilityHitSum,
                    ),
                )
            }
        }
        println("\n--- 8c. EV-V3 DEAL-INS BY WINNER VISIBLE THREAT CATEGORY ---")
        println("WinnerCat  | DealIns | AvgHuSc | AvgCost | TotalCost")
        for (c in catNames.indices) {
            val b = dealInByOppCat[c]
            if (b.hits == 0L) continue
            println(
                String.format(
                    Locale.US,
                    "%s | %7d | %7.2f | %7.2f | %9.0f",
                    catNames[c], b.hits, b.huScoreHitSum / b.hits, b.liabilityHitSum / b.hits, b.liabilityHitSum,
                ),
            )
        }
    }

    private fun printStatRow(prefix: String, b: StatBucket) {
        if (b.n == 0L) return
        val actP = b.wins.toDouble() / b.n
        val predP = b.predProbSum / b.n
        val ratio = if (predP > 1e-6) actP / predP else 0.0
        val actSc = if (b.wins > 0) b.actualScoreWinSum / b.wins else 0.0
        val predSc = if (b.wins > 0) b.predScoreWinSum / b.wins else 0.0
        val avgDelta = b.netDeltaSum / b.n
        val nonWinLoss = if (b.nonWinCount > 0) -b.nonWinDeltaSum / b.nonWinCount else 0.0
        println(
            String.format(
                Locale.US,
                "%s | %7d | %7.2f%% | %7.2f%% | %5.2f | %5.1f | %6.1f | %+8.2f | %10.2f",
                prefix, b.n, 100.0 * actP, 100.0 * predP, ratio, actSc, predSc, avgDelta, nonWinLoss,
            ),
        )
    }

    private fun printRiskRow(prefix: String, b: RiskBucket) {
        if (b.n == 0L) return
        val rate = 100.0 * b.hits / b.n
        val avgHu = if (b.hits > 0) b.huScoreHitSum / b.hits else 0.0
        val avgCost = if (b.hits > 0) b.liabilityHitSum / b.hits else 0.0
        println(
            String.format(
                Locale.US,
                "%s | %8d | %7.2f%% | %7.2f | %11.2f",
                prefix, b.n, rate, avgHu, avgCost,
            ),
        )
    }
}
