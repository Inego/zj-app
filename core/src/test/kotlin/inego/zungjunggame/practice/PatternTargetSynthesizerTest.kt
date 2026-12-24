package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.HandScoreDetails
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.DefaultEngine
import kotlin.random.Random
import inego.zungjunggame.engine.DecisionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PatternTargetSynthesizerTest {

    // ---------------------------------------------------------------- catalog

    @Test
    fun catalogCoversStructuralPatternsOnly() {
        // PatternIds carries 38 non-situational ids (Series 1-8 tiers +
        // 10.1/10.2); the brief's "33" undercounts tier variants.
        assertEquals(38, PatternCatalog.ALL.size)
        assertEquals(PatternCatalog.ALL.size, PatternCatalog.SUPPORTED.size)
        for (excluded in listOf(
            PatternIds.FINAL_DRAW, PatternIds.FINAL_DISCARD, PatternIds.WIN_ON_KONG,
            PatternIds.ROBBING_A_KONG, PatternIds.BLESSING_OF_HEAVEN, PatternIds.BLESSING_OF_EARTH,
            PatternIds.CHICKEN_HAND, PatternIds.TERMINALS_GROUP, PatternIds.KONGS,
            PatternIds.WINDS, PatternIds.DRAGONS,
        )) {
            assertTrue(excluded !in PatternCatalog.SUPPORTED, "$excluded must be excluded")
        }
    }

    // ------------------------------------------------------------- synthesizer

    private fun assertSynthesizes(patterns: Set<String>, seed: Int) {
        val playerSeat = seed % 4
        val dealer = (seed + 1) % 4
        val target = PatternTargetSynthesizer.synthesize(
            patterns = patterns,
            difficulty = PracticeDifficulty.MEDIUM,
            playerSeat = playerSeat,
            dealer = dealer,
            allowChickenHands = false,
            rng = Random(1_000_003L * seed + patterns.hashCode()),
        )
        // Conservation: per-tile counts <= 4 across concealed + meld tiles
        // (plus the winning tile in discard-win mode).
        val counts = IntArray(34)
        for (tile in target.concealed) counts[tile]++
        var meldTiles = 0
        var kongMelds = 0
        for (meld in target.melds) {
            meldTiles += meld.tiles.size
            if (meld.kind == "kong" || meld.kind == "concealed_kong") kongMelds++
            for (tile in meld.tiles) counts[tile]++
        }
        if (target.discardWin) counts[target.winningTile]++
        assertTrue(counts.all { it <= 4 }, "conservation violated for $patterns seed=$seed: ${counts.toList()}")
        val physical = target.concealed.size + meldTiles + if (target.discardWin) 1 else 0
        assertEquals(14 + kongMelds, physical, "physical tile count for $patterns seed=$seed")

        // Open melds must carry a concrete `from` (null makes the Stage-1
        // meld_from mask all-false) and their slot index as `order`.
        for ((meldIndex, meld) in target.melds.withIndex()) {
            if (meld.kind == "concealed_kong") {
                assertEquals(null, meld.from, "concealed kong from for $patterns seed=$seed")
                assertEquals(null, meld.claimed, "concealed kong claimed for $patterns seed=$seed")
            } else {
                assertTrue(meld.from != null && meld.from != playerSeat, "open meld from for $patterns seed=$seed: $meld")
            }
            assertEquals(meldIndex, meld.order, "meld order for $patterns seed=$seed: $meld")
        }

        // Request shape mirrors the target.
        val seatObs = target.request.target.seats[playerSeat]
        assertEquals(target.concealed.sorted(), seatObs?.concealed)
        assertEquals(target.melds.size, seatObs?.melds?.size)
        assertEquals(target.phase, target.request.target.phase)
        assertEquals(32, target.request.target.liveRemaining?.min)
        assertEquals(45, target.request.target.liveRemaining?.max)
        if (PatternIds.VALUE_HONOR_SETS in patterns) {
            assertEquals(dealer, target.request.target.dealer, "dealer must be pinned for VALUE_HONOR_SETS")
        }

        // Ground truth: required patterns subset of scored components.
        val ps = PatternTargetSynthesizer.synthesizedPlayerState(target)
        var claimedDiscard = -1
        if (target.discardWin) {
            ps.concealed[target.winningTile]++
            claimedDiscard = target.winningTile
        }
        val details: HandScoreDetails = Scoring.computeHandScoreDetails(
            ps, playerSeat, dealer,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
            winningTile = target.winningTile,
        )
        val ids = details.components.map { it.id }.toSet()
        assertTrue(
            ids.containsAll(patterns),
            "$patterns seed=$seed scored $ids (total ${details.totalScore})",
        )
    }

    @Test
    fun allSinglePatternsSynthesize() {
        for (pattern in PatternCatalog.ALL) {
            for (seed in 1..5) {
                assertSynthesizes(setOf(pattern), seed)
            }
        }
    }

    @Test
    fun multiPatternCombosSynthesize() {
        val combos = listOf(
            setOf(PatternIds.ALL_SEQUENCES, PatternIds.NO_TERMINALS),
            setOf(PatternIds.ALL_SEQUENCES, PatternIds.CONCEALED_HAND, PatternIds.TWO_IDENTICAL_SEQUENCES),
            setOf(PatternIds.PURE_ONE_SUIT, PatternIds.ALL_TRIPLETS),
            setOf(PatternIds.MIXED_ONE_SUIT, PatternIds.VALUE_HONOR_SETS),
            setOf(PatternIds.ALL_TRIPLETS, PatternIds.SMALL_THREE_DRAGONS),
            setOf(PatternIds.NO_TERMINALS, PatternIds.SEVEN_PAIRS),
            setOf(PatternIds.PURE_ONE_SUIT, PatternIds.NINE_TILE_STRAIGHT),
            setOf(PatternIds.ALL_SEQUENCES, PatternIds.THREE_SIMILAR_SEQUENCES),
            setOf(PatternIds.CONCEALED_HAND, PatternIds.THREE_CONCEALED_TRIPLETS),
            setOf(PatternIds.ALL_TRIPLETS, PatternIds.TWO_KONGS),
            setOf(PatternIds.MIXED_LESSER_TERMINALS, PatternIds.CONCEALED_HAND),
            setOf(PatternIds.CONCEALED_HAND, PatternIds.ONE_KONG),
            setOf(PatternIds.ALL_TRIPLETS, PatternIds.TWO_CONCEALED_TRIPLETS),
            setOf(PatternIds.PURE_ONE_SUIT, PatternIds.SEVEN_PAIRS),
            setOf(PatternIds.MIXED_ONE_SUIT, PatternIds.ALL_TRIPLETS),
            setOf(PatternIds.THREE_IDENTICAL_SEQUENCES, PatternIds.ALL_SEQUENCES),
            setOf(PatternIds.PURE_LESSER_TERMINALS, PatternIds.CONCEALED_HAND),
            setOf(PatternIds.MIXED_GREATER_TERMINALS, PatternIds.CONCEALED_HAND),
        )
        for (combo in combos) {
            assertEquals(ComboValidation.Valid, PatternCatalog.validateCombo(combo), "$combo must validate")
            for (seed in 1..3) {
                assertSynthesizes(combo, seed + 40)
            }
        }
    }

    // ----------------------------------------------------------------- session
    //
    // Deterministic in-memory scripted traces: seeded self-play recorded
    // into RevEvents and re-verified through PracticeVerifier. No external
    // fixture files, so these tests always run in :core:test.

    private data class ScriptedGame(
        val verified: PracticeVerifier.VerifiedTrace,
        val winner: Int,
        val achievedIds: Set<String>,
    )

    private fun simulateScriptedGame(seed: Int): ScriptedGame? {
        val state = inego.zungjunggame.engine.GameState.generateRandom(
            Random(20261221L + seed), eastSeat = 0, allowChickenHands = true,
            wallMode = inego.zungjunggame.engine.WallMode.PERSONAL,
        )
        val wall = state.wall.copyOf()
        val events = mutableListOf<RevEvent>()
        val draws = mutableListOf<RevDraw>()
        val exposureSeats = mutableSetOf<Int>()
        val decisions = mutableMapOf<Int, Int>()
        val buf = inego.zungjunggame.engine.ChoiceList()
        var bids: MutableList<BidChoice?>? = null

        fun recordDraw(liveBefore: Int) {
            if (state.liveWallSize == liveBefore - 1) {
                draws += RevDraw(
                    seat = state.lastDrawnPlayer,
                    tile = state.lastDrawnTile,
                    kind = if (state.lastDrawWasKongSupplement) "supplement" else "ordinary",
                )
            }
        }

        var guard = 0
        while (!state.isTerminal() && guard++ < 4000) {
            val legalBuf = state.enumerateChoicesInto(buf)
            if (legalBuf.isEmpty()) break
            val legal = legalBuf.asList()
            val seat = state.currentPlayer
            val liveBefore = state.liveWallSize
            if (state.decisionType == inego.zungjunggame.engine.DecisionType.ActOnHand) {
                decisions[seat] = (decisions[seat] ?: 0) + 1
                if (legal.any { it.kind == ChoiceKind.PromoteKong }) exposureSeats += seat
                val choice = legal.firstOrNull { it.kind == ChoiceKind.Hu }
                    ?: legal.filter { it.kind == ChoiceKind.Discard }.minByOrNull { it.payload }
                    ?: legal.first()
                state.applyChoice(choice)
                recordDraw(liveBefore)
                val origin = if (choice.kind == ChoiceKind.Discard) {
                    (state.publicHistory.events.lastOrNull()
                        as? inego.zungjunggame.engine.PublicHandHistory.Event.Discard)
                        ?.origin?.name?.lowercase() ?: "unknown"
                } else "unknown"
                events += ActRevEvent(seat, choice.kind.name, choice.payload, origin)
            } else {
                val window = bids ?: MutableList<BidChoice?>(4) { null }.also { bids = it }
                val trivial = legal.size == 1 && legal[0].kind == ChoiceKind.Pass
                if (!trivial) decisions[seat] = (decisions[seat] ?: 0) + 1
                if (legal.any {
                        it.kind == ChoiceKind.Chow || it.kind == ChoiceKind.Pung || it.kind == ChoiceKind.Kong
                    }
                ) exposureSeats += seat
                val choice = legal.firstOrNull { it.kind == ChoiceKind.Hu } ?: Choice.pass()
                window[seat] = if (choice.kind == ChoiceKind.Pass) {
                    BidChoice("Pass", 0)
                } else {
                    BidChoice(choice.kind.name, choice.payload)
                }
                state.applyChoice(choice)
                recordDraw(liveBefore)
                if (state.isTerminal() ||
                    state.decisionType != inego.zungjunggame.engine.DecisionType.ReactToDiscard
                ) {
                    events += ReactRevEvent(window.toList())
                    bids = null
                }
            }
        }
        if (state.handScore <= 0) return null
        val winner = state.terminalWinnerSeat()
        if (winner !in 0..3) return null
        val achieved = Scoring.computeHandScoreDetails(state)
            .components.map { it.id }.toSet() intersect PatternCatalog.SUPPORTED
        if (achieved.isEmpty()) return null
        if (winner !in exposureSeats) return null
        if ((decisions[winner] ?: 0) < 3) return null
        val deal = PracticeDeal("personal", 0, wall, true)
        val verified = try {
            PracticeVerifier.verify(PracticeRequest(), PracticeLine(deal, events, 0, events.size), draws)
        } catch (_: Exception) {
            return null
        }
        if (verified.finalState.terminalWinnerSeat() != winner) return null
        return ScriptedGame(verified, winner, achieved)
    }

    private fun findScriptedGame(): ScriptedGame =
        (1..600).firstNotNullOfOrNull { simulateScriptedGame(it) }
            ?: error("no scripted game satisfied the session-test criteria in 600 seeds")

    private fun newSession(game: ScriptedGame, required: Set<String>) = PracticeExerciseSession(
        deal = game.verified.deal,
        requiredPatterns = required,
        playerSeat = game.winner,
        driver = GuidedWithFallback(game.verified.events, DefaultEngine()),
    )

    private fun replayToEnd(session: PracticeExerciseSession, maxMoves: Int = 600) {
        var moves = 0
        while (session.status == ExerciseStatus.IN_PROGRESS && moves < maxMoves) {
            val hint = session.referenceHint()
                ?: error("no reference hint at move $moves (status=${session.status})")
            session.submitPlayerChoice(hint)
            moves++
        }
        check(session.status != ExerciseStatus.IN_PROGRESS) { "replay did not terminate" }
    }

    @Test
    fun sessionGuidedReplaySolves() {
        val game = findScriptedGame()
        val session = newSession(game, game.achievedIds)
        replayToEnd(session)
        assertEquals(ExerciseStatus.SOLVED, session.status)
        assertEquals(0, session.errorCount)
        assertTrue(session.playerMoves > 0)
        val ids = session.achievedScore!!.components.map { it.id }.toSet()
        assertTrue(ids.containsAll(game.achievedIds), "achieved $ids missing ${game.achievedIds}")
    }

    @Test
    fun sessionErrorTracking() {
        val game = findScriptedGame()

        // Goal-breaking exposure under CONCEALED_HAND.
        run {
            val session = newSession(game, game.achievedIds + PatternIds.CONCEALED_HAND)
            var brokeGoal = false
            var guard = 0
            while (session.status == ExerciseStatus.IN_PROGRESS && guard++ < 600 && !brokeGoal) {
                val hint = session.referenceHint() ?: error("lost reference line")
                val exposure = session.legalPlayerChoices().firstOrNull {
                    it.kind in setOf(
                        ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Kong, ChoiceKind.PromoteKong,
                    ) && it != hint
                }
                if (exposure != null) {
                    val errorsBefore = session.errorCount
                    session.submitPlayerChoice(exposure)
                    assertEquals(ExerciseErrorKind.GOAL_INVARIANT_BROKEN, session.lastError?.kind)
                    assertEquals(errorsBefore + 1, session.errorCount)
                    brokeGoal = true
                } else {
                    session.submitPlayerChoice(hint)
                }
            }
            assertTrue(brokeGoal, "scripted game must offer the winner an exposing move")
        }

        // Missed target win at the reference Hu; play continues forward-only.
        run {
            val session = newSession(game, game.achievedIds)
            var missed = false
            var guard = 0
            while (session.status == ExerciseStatus.IN_PROGRESS && guard++ < 600 && !missed) {
                val hint = session.referenceHint() ?: error("lost reference line")
                if (hint.kind == ChoiceKind.Hu) {
                    val alternative = session.legalPlayerChoices()
                        .firstOrNull { it.kind == ChoiceKind.Discard }
                        ?: session.legalPlayerChoices().first { it.kind != ChoiceKind.Hu }
                    val errorsBefore = session.errorCount
                    session.submitPlayerChoice(alternative)
                    assertEquals(ExerciseErrorKind.MISSED_TARGET_WIN, session.lastError?.kind)
                    assertEquals(errorsBefore + 1, session.errorCount)
                    missed = true
                } else {
                    session.submitPlayerChoice(hint)
                }
            }
            assertTrue(missed, "scripted game must reach a player Hu hint")
        }

        // Wrong-combo win.
        run {
            val missing = if (PatternIds.BIG_THREE_DRAGONS !in game.achievedIds) {
                PatternIds.BIG_THREE_DRAGONS
            } else {
                PatternCatalog.ALL.first { it !in game.achievedIds }
            }
            val session = newSession(game, setOf(missing))
            replayToEnd(session)
            assertEquals(ExerciseStatus.FAILED_WRONG_WIN, session.status)
            assertTrue(session.errorCount >= 1)
            assertEquals(ExerciseErrorKind.WRONG_WIN, session.lastError?.kind)
        }
    }

    // ------------------------------------------------------------ happy-path recovery

    private fun newPacedSession(
        game: ScriptedGame,
        required: Set<String>,
        engine: inego.zungjunggame.engines.PlayingEngine = DefaultEngine(),
    ) = PracticeExerciseSession(
        deal = game.verified.deal,
        requiredPatterns = required,
        playerSeat = game.winner,
        driver = GuidedWithFallback(game.verified.events, engine),
        autoAdvance = false,
    )

    private data class Diverged(
        val session: PracticeExerciseSession,
        val snapshot: inego.zungjunggame.engine.GameState,
        val movesAtSnapshot: Int,
        val divergedInReaction: Boolean,
    )

    /**
     * A paced session driven off its reference line by one alternative
     * discard at player decision [decisionIndex] (optionally only during a
     * reaction window), with its recovery snapshot already begun.
     */
    private fun findDivergence(
        game: ScriptedGame,
        required: Set<String>,
        decisionIndex: Int,
        preferReaction: Boolean,
        engine: inego.zungjunggame.engines.PlayingEngine = DefaultEngine(),
    ): Diverged? {
        val session = newPacedSession(game, required, engine)
        repeat(decisionIndex) {
            session.advanceToPlayerTurn()
            val hint = session.referenceHint() ?: return null
            session.submitPlayerChoiceStep(hint)
        }
        session.advanceToPlayerTurn()
        if (session.status != ExerciseStatus.IN_PROGRESS) return null
        val hint = session.referenceHint() ?: return null
        val divergedInReaction = session.state.decisionType == DecisionType.ReactToDiscard
        if (preferReaction && !divergedInReaction) return null
        val alternative = session.legalPlayerChoices().firstOrNull {
            it.kind == ChoiceKind.Discard && it != hint
        } ?: return null
        session.submitPlayerChoiceStep(alternative)
        if (session.onReferenceLine) return null
        val snapshot = session.beginRecoverySnapshot() ?: return null
        return Diverged(session, snapshot, session.playerMoves, divergedInReaction)
    }

    /**
     * The exact policy that generated the scripted games (Hu > lowest
     * discard; Hu > Pass). Recovery tests drive both the session fallback
     * and the rollout with it: alignment requires the same deterministic
     * engine on both sides (production uses the NN engine), and the
     * heuristic DefaultEngine does not achieve the games' incidental
     * pattern combos even from the reference line.
     */
    private object ScriptedPolicyEngine : inego.zungjunggame.engines.PlayingEngine {
        override fun name(): String = "scripted-policy"
        override fun rank(
            state: inego.zungjunggame.engine.GameState,
            choices: inego.zungjunggame.engine.ChoiceList,
        ): IntArray {
            val legal = choices.asList()
            val pick = when (state.decisionType) {
                DecisionType.ActOnHand ->
                    legal.firstOrNull { it.kind == ChoiceKind.Hu }
                        ?: legal.filter { it.kind == ChoiceKind.Discard }.minByOrNull { it.payload }
                        ?: legal.first()
                DecisionType.ReactToDiscard ->
                    legal.firstOrNull { it.kind == ChoiceKind.Hu }
                        ?: legal.firstOrNull { it.kind == ChoiceKind.Pass }
                        ?: legal.first()
            }
            return intArrayOf(legal.indexOf(pick))
        }
        override fun clone() = this
    }

    private fun replayPacedToEnd(session: PracticeExerciseSession) {
        var guard = 0
        while (session.status == ExerciseStatus.IN_PROGRESS && guard++ < 600) {
            session.advanceToPlayerTurn()
            if (session.status != ExerciseStatus.IN_PROGRESS) break
            val hint = session.referenceHint()
                ?: error("no reference hint after recovery (status=${session.status})")
            session.submitPlayerChoiceStep(hint)
        }
        check(session.status != ExerciseStatus.IN_PROGRESS) { "replay did not terminate" }
    }

    @Test
    fun recoveryReacquiresHappyPathAfterDivergence() {
        var recovered = false
        var sawBeatsWhileSearching = false
        outer@ for (seed in 1..200) {
            val game = simulateScriptedGame(seed) ?: continue
            for (preferReaction in listOf(true, false)) {
                for (decision in 0..6) {
                    val diverged = findDivergence(
                        game, game.achievedIds, decision, preferReaction, ScriptedPolicyEngine,
                    ) ?: continue
                    val session = diverged.session
                    assertEquals(HappyPathState.Searching, session.happyPathState)
                    assertEquals(
                        null,
                        PracticePathRecovery.recover(
                            diverged.snapshot, session.goals, session.playerSeat,
                            ScriptedPolicyEngine, cancelled = { true },
                        ),
                        "a cancelled rollout must abort with null",
                    )
                    val events = PracticePathRecovery.recover(
                        diverged.snapshot, session.goals, session.playerSeat, ScriptedPolicyEngine,
                    ) ?: continue
                    // Opponent beats land while the search is "in flight";
                    // installation must prefix-align past them.
                    var beats = 0
                    while (beats < 10 && session.stepOneNonHuman() != null) beats++
                    if (beats > 0) sawBeatsWhileSearching = true
                    assertTrue(
                        session.installRecoveredPath(diverged.movesAtSnapshot, events),
                        "recovered path must install (seed=$seed decision=$decision beats=$beats)",
                    )
                    assertTrue(session.onReferenceLine)
                    assertEquals(HappyPathState.Known, session.happyPathState)
                    replayPacedToEnd(session)
                    assertEquals(ExerciseStatus.SOLVED, session.status)
                    recovered = true
                    break@outer
                }
            }
        }
        assertTrue(recovered, "no recoverable divergence found within the search bounds")
        assertTrue(sawBeatsWhileSearching, "install must be exercised after paced beats landed")
    }

    @Test
    fun recoveryResultDroppedWhenPlayerMovesAgain() {
        val game = findScriptedGame()
        val diverged = (0..12).firstNotNullOfOrNull { decision ->
            findDivergence(game, game.achievedIds, decision, preferReaction = false)
        } ?: error("scripted game must offer a diverging discard")
        val session = diverged.session
        session.advanceToPlayerTurn()
        val next = session.legalPlayerChoices().firstOrNull { it.kind == ChoiceKind.Discard }
            ?: session.legalPlayerChoices().first()
        session.submitPlayerChoiceStep(next)
        assertFalse(
            session.installRecoveredPath(diverged.movesAtSnapshot, emptyList()),
            "a result for a superseded move count must be dropped",
        )
        assertFalse(session.onReferenceLine)
    }

    @Test
    fun recoveryNeverStartsWhenGoalBroken() {
        val game = findScriptedGame()
        val session = newSession(game, game.achievedIds + PatternIds.CONCEALED_HAND)
        var brokeGoal = false
        var guard = 0
        while (session.status == ExerciseStatus.IN_PROGRESS && guard++ < 600 && !brokeGoal) {
            val hint = session.referenceHint() ?: error("lost reference line")
            val exposure = session.legalPlayerChoices().firstOrNull {
                it.kind in setOf(
                    ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Kong, ChoiceKind.PromoteKong,
                ) && it != hint
            }
            if (exposure != null) {
                session.submitPlayerChoice(exposure)
                brokeGoal = true
            } else {
                session.submitPlayerChoice(hint)
            }
        }
        assertTrue(brokeGoal, "scripted game must offer the winner an exposing move")
        assertTrue(session.isGoalBroken)
        assertEquals(null, session.beginRecoverySnapshot())
        assertEquals(HappyPathState.OffPath, session.happyPathState)
        assertFalse(session.installRecoveredPath(session.playerMoves, emptyList()))
    }

    @Test
    fun pureOneSuitAllowsPinPungWhileHoldingOneMan() {
        // Regression: handSuit() used to scan concealed tiles from 1m, so a
        // player still holding an un-discarded 1m was falsely flagged when
        // exposing a Pin pung under PURE_ONE_SUIT. Suit commitment must come
        // only from already-exposed melds. Search opening deals for a
        // reaction where seat 0 holds 1m concealed, has no melds, and can
        // pung a Pin discard, then inject that reaction state into a session.
        var foundState: inego.zungjunggame.engine.GameState? = null
        var foundTile = -1
        var foundEast = -1
        outer@ for (seed in 0 until 5000) {
            val wall = inego.zungjunggame.tutorial.samples.SampleScenarios.canonicalWall(Random(seed.toLong()))
            for (east in 1..3) {
                val opening = inego.zungjunggame.engine.GameState.fromWallOrder(wall, eastSeat = east)
                if (opening.currentPlayer != east) continue
                val hand = opening.players[0]
                if (hand.concealed[0] == 0 || hand.meldCount != 0) continue
                for (discard in opening.enumerateChoices().asList()
                    .filter { it.kind == ChoiceKind.Discard && it.payload in 9..17 }
                ) {
                    val tile = discard.payload
                    if (hand.concealed[tile] < 2) continue
                    val trial = opening.copy()
                    trial.applyChoice(discard)
                    if (trial.decisionType != inego.zungjunggame.engine.DecisionType.ReactToDiscard) continue
                    var guard = 0
                    while (trial.decisionType == inego.zungjunggame.engine.DecisionType.ReactToDiscard &&
                        trial.currentPlayer != 0 && guard++ < 8
                    ) {
                        val pass = trial.enumerateChoices().asList()
                            .firstOrNull { it.kind == ChoiceKind.Pass } ?: break
                        trial.applyChoice(pass)
                    }
                    if (trial.currentPlayer != 0 ||
                        trial.decisionType != inego.zungjunggame.engine.DecisionType.ReactToDiscard
                    ) continue
                    val legal = trial.enumerateChoices().asList()
                    if (legal.none { it.kind == ChoiceKind.Pung && it.payload == tile }) continue
                    if (legal.any { it.kind == ChoiceKind.Hu }) continue
                    foundState = trial
                    foundTile = tile
                    foundEast = east
                    break@outer
                }
            }
        }
        val reaction = foundState
            ?: error("no seed offered seat 0 a Pin pung while holding 1m concealed")
        val session = PracticeExerciseSession(
            deal = PracticeDeal("personal", foundEast, reaction.wall.copyOf(), false),
            requiredPatterns = setOf(PatternIds.PURE_ONE_SUIT),
            playerSeat = 0,
            driver = LiveOpponents(DefaultEngine()),
        )
        session.state.copyFrom(reaction)
        assertTrue(session.state.players[0].concealed[0] > 0, "fixture must hold 1m concealed")
        assertEquals(0, session.state.players[0].meldCount)
        val pung = session.legalPlayerChoices().first {
            it.kind == ChoiceKind.Pung && it.payload == foundTile
        }
        val errorsBefore = session.errorCount
        val outcome = session.submitPlayerChoice(pung)
        assertTrue(
            outcome.error?.kind != ExerciseErrorKind.GOAL_INVARIANT_BROKEN,
            "Pin pung flagged as goal-breaking while only holding 1m concealed: ${outcome.error}",
        )
        assertEquals(errorsBefore, session.errorCount)
    }
}
