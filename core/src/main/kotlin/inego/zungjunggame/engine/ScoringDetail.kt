package inego.zungjunggame.engine

import kotlin.math.max
import kotlin.math.min

/** Internal scoring helpers (patterns, regular decomposition, contextual bonuses). */
internal object ScoringDetail {

    class ScoreBuildState {
        var additiveScore: Int = 0

        /** Highest listed-limit pattern (>= 320). When set, only that pattern scores. */
        var maxOverCapScore: Int = 0
        var maxOverCapId: String = ""
        var maxOverCapArgs: List<Any> = emptyList()
        val components = mutableListOf<HandScoreComponent>()

        fun applyPattern(id: String, patternScore: Int, vararg formatArgs: Any) {
            if (patternScore <= 0) return
            val args = if (formatArgs.isEmpty()) emptyList() else formatArgs.toList()

            // A pattern worth 320 or more makes this a Listed Limit hand: only
            // the single highest-valued pattern scores (official ZJ v3.3).
            if (patternScore >= 320) {
                if (patternScore > maxOverCapScore) {
                    maxOverCapScore = patternScore
                    maxOverCapId = id
                    maxOverCapArgs = args
                }
                return
            }

            additiveScore += patternScore
            components.add(HandScoreComponent(id, patternScore, args))
        }

        fun build(): HandScoreDetails {
            val details = HandScoreDetails()
            if (maxOverCapScore > 0) {
                details.totalScore = maxOverCapScore
                details.uncappedTotal = maxOverCapScore
                details.components.add(
                    HandScoreComponent(maxOverCapId, maxOverCapScore, maxOverCapArgs),
                )
                return details
            }

            details.totalScore = min(additiveScore, 320)
            details.uncappedTotal = additiveScore
            details.components.addAll(components)
            return details
        }
    }

    class HandFacts {
        var meldedPungsKongs: Int = 0
        var meldedChows: Int = 0
        var totalMeldedSets: Int = 0

        /**
         * Sets exposed before the win (open pungs/kongs, open chows). A concealed kong
         * is a melded set but is NOT exposed, so it does not break Concealed Hand (1.2).
         */
        var openMelds: Int = 0
        var singleSuit: Int = -1
        var kongCount: Int = 0
        var isConcealed: Boolean = false
        var noTerminals: Boolean = true
        var hasHonor: Boolean = false
        var mixedOneSuit: Boolean = false
        var pureOneSuit: Boolean = false
        var allHonors: Boolean = true
        var onlyTerminalsOrHonors: Boolean = true

        /** A terminal (1/9) occurs anywhere, including inside an open 123/789 chow. */
        var hasTerminals: Boolean = false
        var openDragonSets: Int = 0
        var openWindSets: Int = 0
        var openConcealedKongs: Int = 0
        var openSuitedTriplets: Int = 0
        var openMeldsAllTerminalOrHonor: Boolean = true
    }

    private class ScoringScratch {
        val countsCheck = IntArray(NUM_TILE_TYPES)
        val workCounts = IntArray(NUM_TILE_TYPES)
        val chowCounts = IntArray(NUM_CHOW_TYPES)
        val tripletCounts = IntArray(NUM_SUITED_TILES)
        val setTypes = IntArray(4)
        val setBases = IntArray(4)
        val facts = HandFacts()
        val scoredHand = PlayerState()
        var chowCountsDirty: Boolean = false
        var tripletCountsDirty: Boolean = false
    }

    private const val SET_PUNG = 0
    private const val SET_CHOW = 1

    private val scoringScratch = ThreadLocal.withInitial { ScoringScratch() }

    fun analyzeHand(ps: PlayerState): HandFacts {
        val facts = HandFacts()
        analyzeHandInto(ps, facts)
        return facts
    }

    fun analyzeHandInto(ps: PlayerState, facts: HandFacts, noMelds: Boolean = false) {
        facts.meldedPungsKongs = 0
        facts.meldedChows = 0
        facts.totalMeldedSets = 0
        facts.openMelds = 0
        facts.singleSuit = -1
        facts.kongCount = 0
        facts.isConcealed = false
        facts.noTerminals = true
        facts.hasHonor = false
        facts.mixedOneSuit = false
        facts.pureOneSuit = false
        facts.allHonors = true
        facts.onlyTerminalsOrHonors = true
        facts.hasTerminals = false
        facts.openDragonSets = 0
        facts.openWindSets = 0
        facts.openConcealedKongs = 0
        facts.openSuitedTriplets = 0
        facts.openMeldsAllTerminalOrHonor = true

        var sawSuitedTile = false
        var mixedSuits = false

        val concealed = ps.concealed
        val pungsKongs = ps.pungsKongs
        for (tile in 0 until NUM_TILE_TYPES) {
            val concealedCount = concealed[tile]
            val pungOrKong = if (noMelds) 0 else pungsKongs[tile]

            if (pungOrKong > 0) {
                ++facts.meldedPungsKongs
                if (pungOrKong == PlayerState.PK_OPEN_PUNG ||
                    pungOrKong == PlayerState.PK_OPEN_KONG
                ) {
                    ++facts.openMelds
                }
                if (pungOrKong >= PlayerState.PK_OPEN_KONG) ++facts.kongCount
                if (pungOrKong == PlayerState.PK_CONCEALED_KONG) ++facts.openConcealedKongs
                if (tile >= 27) {
                    if (tile >= Tiles.RED) ++facts.openDragonSets else ++facts.openWindSets
                } else {
                    ++facts.openSuitedTriplets
                    if (!isTerminalTile(tile)) facts.openMeldsAllTerminalOrHonor = false
                }
            }

            if (concealedCount <= 0 && pungOrKong <= 0) continue

            if (tile >= 27) {
                facts.hasHonor = true
                facts.noTerminals = false
                continue
            }

            facts.allHonors = false
            val suit = tile / 9
            if (!sawSuitedTile) {
                facts.singleSuit = suit
                sawSuitedTile = true
            } else if (facts.singleSuit != suit) {
                mixedSuits = true
            }

            if (!Tiles.isSimple(tile)) facts.noTerminals = false
            if (isTerminalTile(tile)) {
                facts.hasTerminals = true
            } else {
                facts.onlyTerminalsOrHonors = false
            }
        }

        if (!noMelds) {
            for (chowIndex in 0 until NUM_CHOW_TYPES) {
                val chowCount = ps.openChows[chowIndex]
                if (chowCount <= 0) continue

                facts.meldedChows += chowCount
                facts.openMelds += chowCount
                facts.allHonors = false
                facts.onlyTerminalsOrHonors = false

                val suit = chowIndex / 7
                if (!sawSuitedTile) {
                    facts.singleSuit = suit
                    sawSuitedTile = true
                } else if (facts.singleSuit != suit) {
                    mixedSuits = true
                }

                val suitPos = chowIndex % 7
                if (suitPos == 0 || suitPos == 6) {
                    // 123/789: the terminal lives in `openChows`, not in `concealed`.
                    facts.noTerminals = false
                    facts.hasTerminals = true
                } else {
                    facts.openMeldsAllTerminalOrHonor = false
                }
            }
        }

        if (mixedSuits) facts.singleSuit = -1

        facts.totalMeldedSets = facts.meldedPungsKongs + facts.meldedChows
        facts.isConcealed = facts.openMelds == 0
        facts.mixedOneSuit = facts.singleSuit != -1 && facts.hasHonor
        facts.pureOneSuit = facts.singleSuit != -1 && !facts.hasHonor
    }

    fun isWinningShapeForState(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): Boolean {
        val ps = state.players[winner]
        val s = scoringScratch.get()
        val counts = s.countsCheck
        System.arraycopy(ps.concealed, 0, counts, 0, NUM_TILE_TYPES)
        if (includeClaimedDiscard) {
            ++counts[state.lastDiscarded]
        }
        val melds = Deficiency.countOpenMelds(ps)
        return Scoring.isWinningShape(counts, melds)
    }

    /** Zero-allocation exact score matching `Scoring.computeHandScoreDetails(state, ...).totalScore`. */
    fun computeHandScoreValue(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): Int = computeHandScoreValue(state, winner, includeClaimedDiscard, reactionContext = null)

    /** Score a Hu against a frozen discard/kong [context]. */
    internal fun computeHandScoreValue(
        state: GameState,
        winner: Int,
        context: ReactionContext,
    ): Int = computeHandScoreValue(
        state = state,
        winner = winner,
        includeClaimedDiscard = true,
        reactionContext = context,
    )

    private fun computeHandScoreValue(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
        reactionContext: ReactionContext?,
    ): Int {
        if (!winner.isRealSeat()) return 0
        val includeClaimed = reactionContext != null || includeClaimedDiscard
        val claimedTile = reactionContext?.tile ?: state.lastDiscarded
        if (includeClaimed && claimedTile !in 0 until NUM_TILE_TYPES) return 0

        val ps = state.players[winner]
        val s = scoringScratch.get()
        val counts = s.countsCheck
        System.arraycopy(ps.concealed, 0, counts, 0, NUM_TILE_TYPES)
        if (includeClaimed) {
            ++counts[claimedTile]
        }
        val melds = Deficiency.countOpenMelds(ps)
        if (!Scoring.isWinningShape(counts, melds)) return 0

        val scoredHand = s.scoredHand
        scoredHand.copyFrom(ps)
        var claimedDiscard = -1
        if (includeClaimed) {
            ++scoredHand.concealed[claimedTile]
            claimedDiscard = claimedTile
        }
        val winningTile = when {
            includeClaimed -> claimedTile
            state.lastDrawnPlayer == winner && state.lastDrawnTile in 0 until NUM_TILE_TYPES ->
                state.lastDrawnTile
            else -> -1
        }

        val seatWindTile = SeatWinds.tileForPlayer(winner, state.eastSeat)
        val patterned = computeHandScoreValue(
            ps = scoredHand,
            seatWindTile = seatWindTile,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
            knownWinningShape = true,
            winningTile = winningTile,
        )
        if (patterned >= 320) return patterned

        var contextualBonus = 0
        if (reactionContext == null) {
            if (isFinalDrawContext(state, winner, includeClaimed)) contextualBonus += 10
            if (isFinalDiscardContext(state, includeClaimed)) contextualBonus += 10
            if (isWinOnKongContext(state, winner, includeClaimed)) contextualBonus += 10
            if (isRobbingKongContext(state, includeClaimed)) contextualBonus += 10
            if (isBlessingOfHeavenContext(state, winner, includeClaimed)) contextualBonus += 155
            if (isBlessingOfEarthContext(state, winner, includeClaimed)) contextualBonus += 155
        } else {
            if (isFinalDiscardContext(state, reactionContext)) contextualBonus += 10
            if (reactionContext.kongRobWindow) contextualBonus += 10
            if (isBlessingOfEarthContext(state, winner, reactionContext)) contextualBonus += 155
        }

        val combined = min(patterned + contextualBonus, 320)
        if (combined > 0) return combined
        return if (state.allowChickenHands) Scoring.CHICKEN_HAND_SCORE else 0
    }

    /** Zero-allocation exact score matching `Scoring.computeHandScoreDetails(ps, ...).totalScore`. */
    fun computeHandScoreValue(
        ps: PlayerState,
        seatWindTile: Int,
        allowChickenHands: Boolean,
        claimedDiscard: Int,
        knownWinningShape: Boolean = false,
        knownNoMelds: Boolean = false,
        winningTile: Int = claimedDiscard,
    ): Int {
        val s = scoringScratch.get()
        val facts = s.facts
        analyzeHandInto(ps, facts, noMelds = knownNoMelds)

        if (facts.totalMeldedSets == 0 && HuCheck.isThirteenTerminalsHand(ps.concealed)) {
            return 160
        }

        if (facts.isConcealed && facts.pureOneSuit &&
            HuCheck.isNineGatesWin(ps.concealed, facts.singleSuit, winningTile)
        ) {
            return 480
        }

        val sevenPairsScore =
            if (facts.totalMeldedSets == 0 && HuCheck.isSevenPairsHand(ps.concealed)) {
                var add = 30
                var overCap = 0
                if (facts.noTerminals) add += 5
                if (facts.allHonors) add += 320
                if (facts.mixedOneSuit) add += 40
                if (facts.pureOneSuit) add += 80
                val term = greaterTerminalsGroupScore(facts)
                if (term >= 320) overCap = max(overCap, term) else add += term
                val score = if (overCap > 0) overCap else min(add, 320)
                // Almost all Seven Pairs hands cannot also form 4 sets + pair; check cheaply
                // (even when `knownWinningShape` is true, since that may hold via Seven Pairs
                // alone) before falling through to regular decomposition.
                if (!HuCheck.canDecompose(ps.concealed, 4)) return score
                score
            } else {
                0
            }

        val setsNeeded = 4 - facts.totalMeldedSets
        if (setsNeeded !in 0..4) return 0
        if (sevenPairsScore == 0 && !knownWinningShape && !HuCheck.canDecompose(ps.concealed, setsNeeded)) {
            return 0
        }

        System.arraycopy(ps.concealed, 0, s.workCounts, 0, NUM_TILE_TYPES)
        if (facts.meldedChows > 0) {
            System.arraycopy(ps.openChows, 0, s.chowCounts, 0, NUM_CHOW_TYPES)
            s.chowCountsDirty = true
        } else if (s.chowCountsDirty) {
            s.chowCounts.fill(0)
            s.chowCountsDirty = false
        }
        if (facts.openSuitedTriplets > 0) {
            for (tile in 0 until NUM_SUITED_TILES) {
                s.tripletCounts[tile] = if (ps.pungsKongs[tile] > 0) 1 else 0
            }
            s.tripletCountsDirty = true
        } else if (s.tripletCountsDirty) {
            s.tripletCounts.fill(0)
            s.tripletCountsDirty = false
        }

        val best = traverseRegularValue(
            ps = ps,
            facts = facts,
            counts = s.workCounts,
            posIn = 0,
            setsRemaining = setsNeeded,
            needPair = true,
            setCount = 0,
            pairTile = -1,
            seatWindTile = seatWindTile,
            claimedDiscard = claimedDiscard,
            s = s,
            bestSoFar = if (sevenPairsScore > 0) sevenPairsScore else -1,
        )
        if (best < 0) return 0
        if (best == 0) return if (allowChickenHands) Scoring.CHICKEN_HAND_SCORE else 0
        return best
    }

    private fun traverseRegularValue(
        ps: PlayerState,
        facts: HandFacts,
        counts: IntArray,
        posIn: Int,
        setsRemaining: Int,
        needPair: Boolean,
        setCount: Int,
        pairTile: Int,
        seatWindTile: Int,
        claimedDiscard: Int,
        s: ScoringScratch,
        bestSoFar: Int,
    ): Int {
        var p = posIn
        while (p < NUM_TILE_TYPES && counts[p] == 0) ++p

        if (p == NUM_TILE_TYPES) {
            if (setsRemaining == 0 && !needPair) {
                val leafScore = scoreRegularLeafValue(
                    ps = ps,
                    facts = facts,
                    setCount = setCount,
                    setTypes = s.setTypes,
                    setBases = s.setBases,
                    pairTile = pairTile,
                    seatWindTile = seatWindTile,
                    chowCounts = s.chowCounts,
                    tripletCounts = s.tripletCounts,
                    claimedDiscard = claimedDiscard,
                )
                return max(bestSoFar, leafScore)
            }
            return bestSoFar
        }

        var best = bestSoFar

        if (needPair && counts[p] >= 2) {
            counts[p] -= 2
            best = traverseRegularValue(
                ps, facts, counts, p, setsRemaining, false,
                setCount, p, seatWindTile, claimedDiscard, s, best,
            )
            counts[p] += 2
        }

        if (setsRemaining > 0) {
            if (counts[p] >= 3) {
                counts[p] -= 3
                s.setTypes[setCount] = SET_PUNG
                s.setBases[setCount] = p
                if (p < NUM_SUITED_TILES) ++s.tripletCounts[p]
                best = traverseRegularValue(
                    ps, facts, counts, p, setsRemaining - 1, needPair,
                    setCount + 1, pairTile, seatWindTile, claimedDiscard, s, best,
                )
                if (p < NUM_SUITED_TILES) --s.tripletCounts[p]
                counts[p] += 3
            }

            if (p < 27 && (p % 9) <= 6 && counts[p + 1] >= 1 && counts[p + 2] >= 1) {
                --counts[p]
                --counts[p + 1]
                --counts[p + 2]
                s.setTypes[setCount] = SET_CHOW
                s.setBases[setCount] = p
                val ci = chowIndexForBaseTile(p)
                ++s.chowCounts[ci]
                best = traverseRegularValue(
                    ps, facts, counts, p, setsRemaining - 1, needPair,
                    setCount + 1, pairTile, seatWindTile, claimedDiscard, s, best,
                )
                --s.chowCounts[ci]
                ++counts[p]
                ++counts[p + 1]
                ++counts[p + 2]
            }
        }

        return best
    }

    private fun scoreRegularLeafValue(
        ps: PlayerState,
        facts: HandFacts,
        setCount: Int,
        setTypes: IntArray,
        setBases: IntArray,
        pairTile: Int,
        seatWindTile: Int,
        chowCounts: IntArray,
        tripletCounts: IntArray,
        claimedDiscard: Int,
    ): Int {
        var add = 0
        var overCap = 0

        if (facts.isConcealed) add += 5

        var allSequences = facts.meldedPungsKongs == 0
        var allTriplets = facts.meldedChows == 0
        var totalChows = facts.meldedChows
        var totalSuitedTriplets = facts.openSuitedTriplets
        var valueHonorSets = facts.openDragonSets +
            if (facts.meldedPungsKongs > 0 && ps.pungsKongs[seatWindTile] > 0) 1 else 0
        var dragonSets = facts.openDragonSets
        var windSets = facts.openWindSets
        var concealedTriplets = facts.openConcealedKongs

        for (i in 0 until setCount) {
            val type = setTypes[i]
            val base = setBases[i]
            if (type == SET_CHOW) {
                allTriplets = false
                ++totalChows
            } else {
                allSequences = false
                if (base < NUM_SUITED_TILES) {
                    ++totalSuitedTriplets
                } else {
                    if (base == seatWindTile || isDragonTile(base)) ++valueHonorSets
                    if (isDragonTile(base)) ++dragonSets else ++windSets
                }
                val fromWall = ps.concealed[base] - if (claimedDiscard == base) 1 else 0
                if (fromWall >= 3) ++concealedTriplets
            }
        }

        if (allSequences) add += 5
        if (allTriplets) add += 30
        if (facts.noTerminals) add += 5
        if (facts.allHonors) add += 320
        if (facts.mixedOneSuit) add += 40
        if (facts.pureOneSuit) add += 80
        if (valueHonorSets > 0) add += PatternValues.VALUE_HONOR_POINTS * valueHonorSets

        when (dragonSets) {
            3 -> add += 130
            2 if isDragonTile(pairTile) -> add += 40
        }

        val windPairEyes = isWindTile(pairTile)
        when (windSets) {
            4 -> if (400 > overCap) overCap = 400
            3 if windPairEyes -> add += 320
            3 -> add += 120
            2 if windPairEyes -> add += 30
        }

        when (facts.kongCount) {
            4 -> if (480 > overCap) overCap = 480
            3 -> add += 120
            2 -> add += 20
            1 -> add += 5
        }

        if (totalChows >= 2) {
            val idSeq = identicalSequencesGroupScore(chowCounts)
            if (idSeq >= 320) {
                if (idSeq > overCap) overCap = idSeq
            } else {
                add += idSeq
            }
        }

        if (totalChows >= 3) {
            if (hasThreeSimilarSequences(chowCounts)) add += 35
            if (hasNineTileStraight(chowCounts)) add += 40
        }

        val term = terminalsGroupScorePrimitive(facts, totalChows > 0, setCount, setTypes, setBases, pairTile)
        if (term >= 320) {
            if (term > overCap) overCap = term
        } else {
            add += term
        }

        if (totalSuitedTriplets >= 2) {
            add += similarTripletsGroupScore(tripletCounts, pairTile)
        }
        if (totalSuitedTriplets >= 3) {
            add += consecutiveTripletsScore(tripletCounts)
        }

        when (concealedTriplets) {
            4 -> add += 125
            3 -> add += 30
            2 -> add += 5
        }

        return if (overCap > 0) overCap else min(add, 320)
    }

    private fun terminalsGroupScorePrimitive(
        facts: HandFacts,
        hasChows: Boolean,
        setCount: Int,
        setTypes: IntArray,
        setBases: IntArray,
        pairTile: Int,
    ): Int {
        if (!hasChows && facts.onlyTerminalsOrHonors) {
            if (facts.hasTerminals && !facts.hasHonor) return 400
            if (facts.hasTerminals) return 100
        }

        if (!facts.openMeldsAllTerminalOrHonor || !Tiles.isTerminalOrHonor(pairTile)) return 0

        // 8.1.1/8.1.2 need a terminal. `hasTerminals` includes terminals inside
        // open 123/789 chows, whose tiles are not in `concealed`.
        if (!facts.hasTerminals) return 0

        for (i in 0 until setCount) {
            val base = setBases[i]
            if (setTypes[i] == SET_PUNG) {
                if (!Tiles.isTerminalOrHonor(base)) return 0
            } else {
                val rank = base % 9
                if (rank != 0 && rank != 6) return 0
            }
        }
        return if (facts.hasHonor) 40 else 50
    }

    fun computeThirteenTerminalsDetails(): HandScoreDetails {
        val score = ScoreBuildState()
        score.applyPattern(PatternIds.THIRTEEN_TERMINALS, 160)
        return score.build()
    }

    fun computeNineGatesDetails(): HandScoreDetails {
        val score = ScoreBuildState()
        score.applyPattern(PatternIds.NINE_GATES, 480)
        return score.build()
    }

    fun computeSevenPairsDetails(facts: HandFacts): HandScoreDetails {
        val score = ScoreBuildState()
        score.applyPattern(PatternIds.SEVEN_PAIRS, 30)

        if (facts.noTerminals) score.applyPattern(PatternIds.NO_TERMINALS, 5)
        if (facts.allHonors) score.applyPattern(PatternIds.ALL_HONORS, 320)
        if (facts.mixedOneSuit) score.applyPattern(PatternIds.MIXED_ONE_SUIT, 40)
        if (facts.pureOneSuit) score.applyPattern(PatternIds.PURE_ONE_SUIT, 80)

        val terminalsScore = greaterTerminalsGroupScore(facts)
        if (terminalsScore > 0) {
            score.applyPattern(greaterTerminalsGroupId(facts), terminalsScore)
        }

        return score.build()
    }

    fun scoreRegularDecompositionDetails(
        ps: PlayerState,
        facts: HandFacts,
        sets: List<HuCheck.ConcealedSet>,
        pairTile: Int,
        seatWindTile: Int,
        chowCounts: IntArray,
        tripletCounts: IntArray,
        claimedDiscard: Int,
    ): HandScoreDetails {
        val score = ScoreBuildState()

        if (facts.isConcealed) score.applyPattern(PatternIds.CONCEALED_HAND, 5)

        var allSequences = facts.meldedPungsKongs == 0
        if (allSequences) {
            for ((type) in sets) {
                if (type != HuCheck.SetType.Chow) {
                    allSequences = false
                    break
                }
            }
        }
        if (allSequences) score.applyPattern(PatternIds.ALL_SEQUENCES, 5)

        var allTriplets = facts.meldedChows == 0
        if (allTriplets) {
            for ((type) in sets) {
                if (type != HuCheck.SetType.Pung) {
                    allTriplets = false
                    break
                }
            }
        }
        if (allTriplets) score.applyPattern(PatternIds.ALL_TRIPLETS, 30)

        if (facts.noTerminals) score.applyPattern(PatternIds.NO_TERMINALS, 5)
        if (facts.allHonors) score.applyPattern(PatternIds.ALL_HONORS, 320)
        if (facts.mixedOneSuit) score.applyPattern(PatternIds.MIXED_ONE_SUIT, 40)
        if (facts.pureOneSuit) score.applyPattern(PatternIds.PURE_ONE_SUIT, 80)

        val valueHonorSets = countValueHonorSets(ps, sets, seatWindTile)
        if (valueHonorSets > 0) {
            score.applyPattern(
                PatternIds.VALUE_HONOR_SETS,
                PatternValues.VALUE_HONOR_POINTS * valueHonorSets,
                valueHonorSets,
            )
        }

        val dragonSets = countDragonSets(ps, sets)
        when (dragonSets) {
            3 -> score.applyPattern(dragonGroupId(130), 130)
            2 if hasDragonPairEyes(pairTile) ->
                score.applyPattern(dragonGroupId(40), 40)
        }

        val windSets = countWindSets(ps, sets)
        val windPairEyes = hasWindPairEyes(pairTile)
        when (windSets) {
            4 -> score.applyPattern(windGroupId(400), 400)
            3 if windPairEyes -> score.applyPattern(windGroupId(320), 320)
            3 -> score.applyPattern(windGroupId(120), 120)
            2 if windPairEyes -> score.applyPattern(windGroupId(30), 30)
        }

        when (facts.kongCount) {
            4 -> score.applyPattern(kongsGroupId(480), 480)
            3 -> score.applyPattern(kongsGroupId(120), 120)
            2 -> score.applyPattern(kongsGroupId(20), 20)
            1 -> score.applyPattern(kongsGroupId(5), 5)
        }

        val identicalSequencesScore = identicalSequencesGroupScore(chowCounts)
        if (identicalSequencesScore > 0) {
            score.applyPattern(
                identicalSequencesGroupId(identicalSequencesScore),
                identicalSequencesScore,
            )
        }

        if (hasThreeSimilarSequences(chowCounts)) {
            score.applyPattern(PatternIds.THREE_SIMILAR_SEQUENCES, 35)
        }
        if (hasNineTileStraight(chowCounts)) {
            score.applyPattern(PatternIds.NINE_TILE_STRAIGHT, 40)
        }

        val terminalsScore = terminalsGroupScore(ps, sets, pairTile)
        if (terminalsScore > 0) {
            score.applyPattern(terminalsGroupId(terminalsScore), terminalsScore)
        }
        val similarTripletsScore = similarTripletsGroupScore(tripletCounts, pairTile)
        if (similarTripletsScore > 0) {
            score.applyPattern(similarTripletsGroupId(similarTripletsScore), similarTripletsScore)
        }
        val consecutiveTriplets = consecutiveTripletsScore(tripletCounts)
        if (consecutiveTriplets > 0) {
            score.applyPattern(consecutiveTripletsGroupId(consecutiveTriplets), consecutiveTriplets)
        }

        val concealedTriplets = countConcealedTriplets(ps, sets, claimedDiscard)
        when (concealedTriplets) {
            4 -> score.applyPattern(concealedTripletsGroupId(125), 125)
            3 -> score.applyPattern(concealedTripletsGroupId(30), 30)
            2 -> score.applyPattern(concealedTripletsGroupId(5), 5)
        }

        return score.build()
    }

    fun computeBestRegularHandDetails(
        ps: PlayerState,
        facts: HandFacts,
        seatWindTile: Int,
        allowChickenHands: Boolean = true,
        claimedDiscard: Int = -1,
    ): HandScoreDetails {
        val chowCounts = ps.openChows.copyOf()
        val tripletCounts = seedSuitedTripletCounts(ps)
        var maxScore = 0
        var bestDetails = HandScoreDetails()

        val traversal = HuCheck.DecompositionTraversal(
            onSetEnter = { set ->
                applySetToRunningSummaries(set, chowCounts, tripletCounts, +1)
            },
            onSetExit = { set ->
                applySetToRunningSummaries(set, chowCounts, tripletCounts, -1)
            },
            onLeaf = { sets, pairTile ->
                val currentDetails = scoreRegularDecompositionDetails(
                    ps,
                    facts,
                    sets,
                    pairTile,
                    seatWindTile,
                    chowCounts,
                    tripletCounts,
                    claimedDiscard,
                )
                val currentScore = currentDetails.totalScore
                if (currentScore > maxScore) maxScore = currentScore
                if (currentScore >= maxScore) bestDetails = currentDetails
            },
        )

        val setsNeeded = 4 - facts.totalMeldedSets
        val found = HuCheck.traverseDecompositions(ps.concealed, setsNeeded, traversal)
        if (!found) return HandScoreDetails()

        if (maxScore == 0) {
            // Pure chicken: complete shape with no scoring patterns.
            if (!allowChickenHands) return HandScoreDetails()
            return HandScoreDetails(
                totalScore = Scoring.CHICKEN_HAND_SCORE,
                uncappedTotal = Scoring.CHICKEN_HAND_SCORE,
                components = mutableListOf(HandScoreComponent(PatternIds.CHICKEN_HAND, Scoring.CHICKEN_HAND_SCORE)),
            )
        }

        return bestDetails
    }

    fun buildScoreFromDetails(details: HandScoreDetails): ScoreBuildState {
        val score = ScoreBuildState()
        for ((id, points, formatArgs) in details.components) {
            if (formatArgs.isEmpty()) {
                score.applyPattern(id, points)
            } else {
                score.applyPattern(
                    id,
                    points,
                    *formatArgs.toTypedArray(),
                )
            }
        }
        return score
    }

    fun applyContextualBonusPatterns(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
        score: ScoreBuildState,
    ) {
        if (isFinalDrawContext(state, winner, includeClaimedDiscard)) {
            score.applyPattern(PatternIds.FINAL_DRAW, 10)
        }
        if (isFinalDiscardContext(state, includeClaimedDiscard)) {
            score.applyPattern(PatternIds.FINAL_DISCARD, 10)
        }
        if (isWinOnKongContext(state, winner, includeClaimedDiscard)) {
            score.applyPattern(PatternIds.WIN_ON_KONG, 10)
        }
        if (isRobbingKongContext(state, includeClaimedDiscard)) {
            score.applyPattern(PatternIds.ROBBING_A_KONG, 10)
        }
        if (isBlessingOfHeavenContext(state, winner, includeClaimedDiscard)) {
            score.applyPattern(PatternIds.BLESSING_OF_HEAVEN, 155)
        }
        if (isBlessingOfEarthContext(state, winner, includeClaimedDiscard)) {
            score.applyPattern(PatternIds.BLESSING_OF_EARTH, 155)
        }
    }

    // --- private helpers -------------------------------------------------

    private fun isTerminalTile(tile: Int): Boolean =
        tile < 27 && (tile % 9 == 0 || tile % 9 == 8)

    private fun isDragonTile(tile: Int): Boolean =
        tile in Tiles.RED..Tiles.WHITE

    private fun isWindTile(tile: Int): Boolean =
        tile in Tiles.EAST..Tiles.NORTH

    private fun countValueHonorSets(
        ps: PlayerState,
        sets: List<HuCheck.ConcealedSet>,
        seatWindTile: Int,
    ): Int {
        var count = 0
        if (ps.pungsKongs[seatWindTile] > 0) ++count
        for (tile in Tiles.RED..Tiles.WHITE) {
            if (ps.pungsKongs[tile] > 0) ++count
        }
        for ((type, baseTile) in sets) {
            if (type != HuCheck.SetType.Pung) continue
            if (baseTile == seatWindTile || isDragonTile(baseTile)) ++count
        }
        return count
    }

    private fun countDragonSets(ps: PlayerState, sets: List<HuCheck.ConcealedSet>): Int {
        var count = 0
        for (tile in Tiles.RED..Tiles.WHITE) {
            if (ps.pungsKongs[tile] > 0) ++count
        }
        for ((type, baseTile) in sets) {
            if (type == HuCheck.SetType.Pung && isDragonTile(baseTile)) ++count
        }
        return count
    }

    private fun hasDragonPairEyes(pairTile: Int): Boolean = isDragonTile(pairTile)

    private fun countWindSets(ps: PlayerState, sets: List<HuCheck.ConcealedSet>): Int {
        var count = 0
        for (tile in Tiles.EAST..Tiles.NORTH) {
            if (ps.pungsKongs[tile] > 0) ++count
        }
        for ((type, baseTile) in sets) {
            if (type == HuCheck.SetType.Pung && isWindTile(baseTile)) ++count
        }
        return count
    }

    private fun hasWindPairEyes(pairTile: Int): Boolean = isWindTile(pairTile)

    /**
     * Counts the triplets that score for series 4.2.
     *
     * A pung is concealed only when all three of its tiles came from the wall. The claimed
     * winning tile is already folded into [PlayerState.concealed] by the caller, so a pung it
     * completed has to give that one tile back before it can be counted. A discard claim makes
     * the triplet exposed even though the tile finished the hand.
     */
    private fun countConcealedTriplets(
        ps: PlayerState,
        sets: List<HuCheck.ConcealedSet>,
        claimedDiscard: Int,
    ): Int {
        var count = 0
        for ((type, baseTile) in sets) {
            if (type != HuCheck.SetType.Pung) continue
            val fromWall = ps.concealed[baseTile] - if (claimedDiscard == baseTile) 1 else 0
            if (fromWall >= 3) ++count
        }
        for (pk in ps.pungsKongs) {
            if (pk == PlayerState.PK_CONCEALED_KONG) ++count
        }
        return count
    }

    private fun chowIndexForBaseTile(baseTile: Int): Int {
        val suitIndex = baseTile / 9
        val suitPos = baseTile % 9
        return suitIndex * 7 + suitPos
    }

    private fun identicalSequencesGroupScore(chowCounts: IntArray): Int {
        var maxIdentical = 0
        var pairGroups = 0
        for (count in chowCounts) {
            maxIdentical = max(maxIdentical, count)
            pairGroups += count / 2
        }
        return when {
            maxIdentical >= 4 -> 480
            maxIdentical == 3 -> 120
            pairGroups >= 2 -> 60
            maxIdentical == 2 -> 10
            else -> 0
        }
    }

    private fun hasThreeSimilarSequences(chowCounts: IntArray): Boolean {
        for (suitPos in 0 until 7) {
            val chars = chowCounts[suitPos]
            val dots = chowCounts[7 + suitPos]
            val bamboos = chowCounts[14 + suitPos]
            if (chars > 0 && dots > 0 && bamboos > 0) return true
        }
        return false
    }

    private fun hasNineTileStraight(chowCounts: IntArray): Boolean {
        for (suit in 0 until 3) {
            val base = suit * 7
            if (chowCounts[base] > 0 && chowCounts[base + 3] > 0 && chowCounts[base + 6] > 0) {
                return true
            }
        }
        return false
    }

    private fun applySetToRunningSummaries(
        set: HuCheck.ConcealedSet,
        chowCounts: IntArray,
        tripletCounts: IntArray,
        delta: Int,
    ) {
        if (set.type == HuCheck.SetType.Chow) {
            chowCounts[chowIndexForBaseTile(set.baseTile)] += delta
            return
        }
        if (set.baseTile < NUM_SUITED_TILES) {
            tripletCounts[set.baseTile] += delta
        }
    }

    private fun similarTripletsGroupScore(tripletCounts: IntArray, pairTile: Int): Int {
        for (rank in 0 until 9) {
            val suitsWithTriplet =
                (if (tripletCounts[rank] > 0) 1 else 0) +
                    (if (tripletCounts[9 + rank] > 0) 1 else 0) +
                    (if (tripletCounts[18 + rank] > 0) 1 else 0)
            if (suitsWithTriplet == 3) return 120
        }

        if (pairTile in 0 until 27) {
            val pairSuit = pairTile / 9
            val pairRank = pairTile % 9
            var otherSuitsWithTriplet = 0
            for (suit in 0 until 3) {
                if (suit == pairSuit) continue
                if (tripletCounts[suit * 9 + pairRank] > 0) ++otherSuitsWithTriplet
            }
            if (otherSuitsWithTriplet == 2) return 30
        }
        return 0
    }

    private fun consecutiveTripletsScore(tripletCounts: IntArray): Int {
        var maxConsecutive = 0
        for (suit in 0 until 3) {
            var current = 0
            for (rank in 0 until 9) {
                if (tripletCounts[suit * 9 + rank] > 0) {
                    ++current
                    maxConsecutive = max(maxConsecutive, current)
                } else {
                    current = 0
                }
            }
        }
        return when {
            maxConsecutive >= 4 -> 200
            maxConsecutive == 3 -> 100
            else -> 0
        }
    }

    private fun greaterTerminalsGroupScore(facts: HandFacts): Int {
        if (!facts.onlyTerminalsOrHonors || !facts.hasTerminals) return 0
        return if (facts.hasHonor) 100 else 400
    }

    private fun greaterTerminalsGroupId(facts: HandFacts): String =
        if (facts.hasHonor) PatternIds.MIXED_GREATER_TERMINALS else PatternIds.PURE_GREATER_TERMINALS

    private fun terminalsGroupId(score: Int): String = when (score) {
        400 -> PatternIds.PURE_GREATER_TERMINALS
        100 -> PatternIds.MIXED_GREATER_TERMINALS
        50 -> PatternIds.PURE_LESSER_TERMINALS
        40 -> PatternIds.MIXED_LESSER_TERMINALS
        else -> PatternIds.TERMINALS_GROUP
    }

    private fun identicalSequencesGroupId(score: Int): String = when (score) {
        480 -> PatternIds.FOUR_IDENTICAL_SEQUENCES
        120 -> PatternIds.THREE_IDENTICAL_SEQUENCES
        60 -> PatternIds.TWO_IDENTICAL_SEQUENCES_TWICE
        10 -> PatternIds.TWO_IDENTICAL_SEQUENCES
        else -> PatternIds.IDENTICAL_SEQUENCES
    }

    private fun similarTripletsGroupId(score: Int): String = when (score) {
        120 -> PatternIds.THREE_SIMILAR_TRIPLETS
        30 -> PatternIds.SMALL_THREE_SIMILAR_TRIPLETS
        else -> PatternIds.SIMILAR_TRIPLETS
    }

    private fun consecutiveTripletsGroupId(score: Int): String = when (score) {
        200 -> PatternIds.FOUR_CONSECUTIVE_TRIPLETS
        100 -> PatternIds.THREE_CONSECUTIVE_TRIPLETS
        else -> PatternIds.CONSECUTIVE_TRIPLETS
    }

    private fun kongsGroupId(score: Int): String = when (score) {
        480 -> PatternIds.FOUR_KONGS
        120 -> PatternIds.THREE_KONGS
        20 -> PatternIds.TWO_KONGS
        5 -> PatternIds.ONE_KONG
        else -> PatternIds.KONGS
    }

    private fun concealedTripletsGroupId(score: Int): String = when (score) {
        125 -> PatternIds.FOUR_CONCEALED_TRIPLETS
        30 -> PatternIds.THREE_CONCEALED_TRIPLETS
        5 -> PatternIds.TWO_CONCEALED_TRIPLETS
        else -> PatternIds.CONCEALED_TRIPLETS
    }

    private fun windGroupId(score: Int): String = when (score) {
        400 -> PatternIds.BIG_FOUR_WINDS
        320 -> PatternIds.SMALL_FOUR_WINDS
        120 -> PatternIds.BIG_THREE_WINDS
        30 -> PatternIds.SMALL_THREE_WINDS
        else -> PatternIds.WINDS
    }

    private fun dragonGroupId(score: Int): String = when (score) {
        130 -> PatternIds.BIG_THREE_DRAGONS
        40 -> PatternIds.SMALL_THREE_DRAGONS
        else -> PatternIds.DRAGONS
    }

    private fun terminalsGroupScore(
        ps: PlayerState,
        sets: List<HuCheck.ConcealedSet>,
        pairTile: Int,
    ): Int {
        var hasChows = false
        for (count in ps.openChows) {
            if (count > 0) hasChows = true
        }
        for ((type) in sets) {
            if (type == HuCheck.SetType.Chow) hasChows = true
        }

        var onlyTerminalsOrHonors = true
        var hasHonors = false
        var hasTerminals = false

        for (tile in 0 until NUM_TILE_TYPES) {
            if (ps.concealed[tile] > 0 || ps.pungsKongs[tile] > 0) {
                when {
                    tile >= 27 -> hasHonors = true
                    isTerminalTile(tile) -> hasTerminals = true
                    else -> onlyTerminalsOrHonors = false
                }
            }
        }
        if (hasChows) onlyTerminalsOrHonors = false

        if (onlyTerminalsOrHonors) {
            if (hasTerminals && !hasHonors) return 400
            if (hasTerminals) return 100
        }

        var allElementsPass = true

        fun elementPass(type: HuCheck.SetType, baseTile: Int): Boolean {
            if (type == HuCheck.SetType.Pung) return Tiles.isTerminalOrHonor(baseTile)
            val rank = baseTile % 9
            return rank == 0 || rank == 6
        }

        for (tile in 0 until NUM_TILE_TYPES) {
            if (ps.pungsKongs[tile] > 0) {
                if (!elementPass(HuCheck.SetType.Pung, tile)) allElementsPass = false
            }
        }
        for (chowIndex in 0 until NUM_CHOW_TYPES) {
            if (ps.openChows[chowIndex] > 0) {
                val suit = chowIndex / 7
                val rank = chowIndex % 7
                if (elementPass(HuCheck.SetType.Chow, suit * 9 + rank)) {
                    // A passing chow is 123/789, so it contains a terminal even
                    // though those tiles are not in `concealed`.
                    hasTerminals = true
                } else {
                    allElementsPass = false
                }
            }
        }
        for ((type, baseTile) in sets) {
            if (!elementPass(type, baseTile)) allElementsPass = false
        }
        if (!Tiles.isTerminalOrHonor(pairTile)) allElementsPass = false

        // 8.1.1/8.1.2 require a terminal. An all-honors hand has none and is
        // already covered by All Honors (3.4).
        if (allElementsPass && hasTerminals) return if (hasHonors) 40 else 50
        return 0
    }

    private fun seedSuitedTripletCounts(ps: PlayerState): IntArray {
        val tripletCounts = IntArray(NUM_SUITED_TILES)
        for (tile in 0 until NUM_SUITED_TILES) {
            if (ps.pungsKongs[tile] > 0) ++tripletCounts[tile]
        }
        return tripletCounts
    }

    /**
     * Self-draw on the **seabed**: the last live wall tile, won by the seat that drew
     * it. Requires the wall to run out on that draw and [winner] to still hold the
     * draw — a claim leaves [GameState.lastDrawnPlayer] unset, so a claimer cannot
     * claim this pattern.
     */
    private fun isFinalDrawContext(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): Boolean =
        !includeClaimedDiscard &&
            state.decisionType == DecisionType.ActOnHand &&
            state.liveWallSize == 0 &&
            state.lastDrawnPlayer == winner

    /**
     * Win on the **riverbed**: the discard of the seat that drew the seabed.
     *
     * Keys on [GameState.seabedPlayer], not on the empty wall alone. The riverbed may
     * only be won (no pung/kong/chow claims once the live wall is empty), so this is
     * the only empty-wall discard it can match.
     */
    private fun isFinalDiscardContext(state: GameState, includeClaimedDiscard: Boolean): Boolean =
        includeClaimedDiscard &&
            state.decisionType == DecisionType.ReactToDiscard &&
            !state.kongRobWindow &&
            state.liveWallSize == 0 &&
            state.lastDiscarded in 0 until NUM_TILE_TYPES &&
            state.seabedPlayer >= 0 &&
            state.lastDiscarder == state.seabedPlayer

    private fun isFinalDiscardContext(state: GameState, context: ReactionContext): Boolean =
        !context.kongRobWindow &&
            context.liveWallSize == 0 &&
            state.seabedPlayer >= 0 &&
            context.sourceSeat == state.seabedPlayer

    /**
     * Win on a **kong supplement** (9.2): the replacement tile drawn after a kong.
     *
     * Like [isFinalDrawContext] this requires [winner] to be the seat that actually drew
     * the tile — every kong-supplement path goes through `drawWallTileToPlayer`, which
     * sets `lastDrawnPlayer` to the drawer. Without that guard, scoring any seat during
     * another seat's supplement turn added `Win on Kong (+10)`.
     */
    private fun isWinOnKongContext(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): Boolean =
        !includeClaimedDiscard &&
            state.decisionType == DecisionType.ActOnHand &&
            state.lastDrawWasKongSupplement &&
            state.lastDrawnPlayer == winner

    private fun isRobbingKongContext(state: GameState, includeClaimedDiscard: Boolean): Boolean =
        includeClaimedDiscard &&
            state.decisionType == DecisionType.ReactToDiscard &&
            state.kongRobWindow &&
            state.lastDiscarded in 0 until NUM_TILE_TYPES

    private fun isBlessingOfHeavenContext(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): Boolean {
        val dealer = ((state.eastSeat % NUM_PLAYERS) + NUM_PLAYERS) % NUM_PLAYERS
        return !includeClaimedDiscard &&
            winner == dealer &&
            state.decisionType == DecisionType.ActOnHand &&
            state.lastDiscarder == -1 &&
            state.lastDiscarded == -1 &&
            state.isOpeningTableUntouched()
    }

    private fun isBlessingOfEarthContext(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): Boolean {
        val dealer = ((state.eastSeat % NUM_PLAYERS) + NUM_PLAYERS) % NUM_PLAYERS
        return includeClaimedDiscard &&
            winner != dealer &&
            state.decisionType == DecisionType.ReactToDiscard &&
            !state.kongRobWindow &&
            state.lastDiscarder == dealer &&
            state.lastDiscarded in 0 until NUM_TILE_TYPES &&
            state.isOpeningTableUntouched()
    }

    private fun isBlessingOfEarthContext(
        state: GameState,
        winner: Int,
        context: ReactionContext,
    ): Boolean {
        val dealer = ((state.eastSeat % NUM_PLAYERS) + NUM_PLAYERS) % NUM_PLAYERS
        return winner != dealer &&
            !context.kongRobWindow &&
            context.sourceSeat == dealer &&
            state.isOpeningTableUntouched(
                context.liveWallSize,
                context.lastDrawWasKongSupplement,
            )
    }
}
