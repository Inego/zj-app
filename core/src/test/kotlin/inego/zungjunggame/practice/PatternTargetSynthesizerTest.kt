package inego.zungjunggame.practice

import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.HandScoreDetails
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.DefaultEngine
import inego.zungjunggame.persist.SessionSnapshot
import inego.zungjunggame.persist.SessionSnapshotSchema
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun invalidCombosRejected() {
        val invalid = listOf(
            emptySet(),
            setOf(PatternIds.FINAL_DRAW),
            setOf(PatternIds.CHICKEN_HAND),
            setOf(PatternIds.MIXED_ONE_SUIT, PatternIds.PURE_ONE_SUIT),
            setOf(PatternIds.ONE_KONG, PatternIds.TWO_KONGS),
            setOf(PatternIds.SMALL_THREE_DRAGONS, PatternIds.BIG_THREE_DRAGONS),
            setOf(PatternIds.SMALL_THREE_WINDS, PatternIds.BIG_FOUR_WINDS),
            setOf(PatternIds.ALL_SEQUENCES, PatternIds.ALL_TRIPLETS),
            setOf(PatternIds.NO_TERMINALS, PatternIds.ALL_HONORS),
            setOf(PatternIds.NO_TERMINALS, PatternIds.MIXED_LESSER_TERMINALS),
            setOf(PatternIds.NO_TERMINALS, PatternIds.VALUE_HONOR_SETS),
            setOf(PatternIds.SEVEN_PAIRS, PatternIds.ONE_KONG),
            setOf(PatternIds.SEVEN_PAIRS, PatternIds.ALL_TRIPLETS),
            setOf(PatternIds.SEVEN_PAIRS, PatternIds.CONCEALED_HAND),
            setOf(PatternIds.NINE_GATES, PatternIds.PURE_ONE_SUIT),
            setOf(PatternIds.BIG_FOUR_WINDS, PatternIds.ALL_TRIPLETS),
            setOf(PatternIds.ALL_HONORS, PatternIds.ALL_TRIPLETS),
            setOf(PatternIds.FOUR_CONCEALED_TRIPLETS, PatternIds.ALL_TRIPLETS),
            setOf(PatternIds.THIRTEEN_TERMINALS, PatternIds.NO_TERMINALS),
            setOf(PatternIds.TWO_CONCEALED_TRIPLETS, PatternIds.THREE_CONCEALED_TRIPLETS),
            setOf(PatternIds.ALL_TRIPLETS, PatternIds.TWO_IDENTICAL_SEQUENCES),
            setOf(PatternIds.ALL_SEQUENCES, PatternIds.THREE_CONCEALED_TRIPLETS),
            setOf(PatternIds.BIG_THREE_DRAGONS, PatternIds.BIG_THREE_WINDS),
            setOf(PatternIds.PURE_ONE_SUIT, PatternIds.SMALL_THREE_SIMILAR_TRIPLETS),
            setOf(PatternIds.PURE_ONE_SUIT, PatternIds.THREE_SIMILAR_TRIPLETS),
            setOf(PatternIds.MIXED_ONE_SUIT, PatternIds.SMALL_THREE_SIMILAR_TRIPLETS),
            setOf(PatternIds.MIXED_ONE_SUIT, PatternIds.THREE_SIMILAR_TRIPLETS),
            setOf(PatternIds.CONCEALED_HAND, PatternIds.THREE_IDENTICAL_SEQUENCES),
        )
        for (combo in invalid) {
            val result = PatternCatalog.validateCombo(combo)
            assertTrue(result is ComboValidation.Invalid, "$combo must be Invalid, was $result")
        }
        // Spot-check valid combos the builder must accept.
        val valid = listOf(
            setOf(PatternIds.ALL_SEQUENCES, PatternIds.NO_TERMINALS),
            setOf(PatternIds.NO_TERMINALS, PatternIds.SEVEN_PAIRS),
            setOf(PatternIds.CONCEALED_HAND, PatternIds.THREE_CONCEALED_TRIPLETS),
            setOf(PatternIds.ALL_TRIPLETS, PatternIds.TWO_KONGS),
        )
        for (combo in valid) {
            assertEquals(ComboValidation.Valid, PatternCatalog.validateCombo(combo), "$combo must be Valid")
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

    private fun encodeState(state: inego.zungjunggame.engine.GameState): ByteArray =
        SessionSnapshotSchema.encode(
            SessionSnapshot(emptyList(), state, (state.eastSeat + 1) % 4, false, 42L),
        )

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
        assertEquals(0, session.retryCount)
        assertTrue(session.playerMoves > 0)
        val ids = session.achievedScore!!.components.map { it.id }.toSet()
        assertTrue(ids.containsAll(game.achievedIds), "achieved $ids missing ${game.achievedIds}")
    }

    @Test
    fun sessionErrorTrackingAndUndo() {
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

        // Missed target win at the reference Hu, then undo and win.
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
                    assertTrue(session.undoLastPlayerMove())
                    assertEquals(1, session.retryCount)
                    assertEquals(ExerciseStatus.IN_PROGRESS, session.status)
                    missed = true
                } else {
                    session.submitPlayerChoice(hint)
                }
            }
            assertTrue(missed, "scripted game must reach a player Hu hint")
            replayToEnd(session)
            assertEquals(ExerciseStatus.SOLVED, session.status)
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

        // Undo byte-exact restore, then restart preserving counters.
        run {
            val session = newSession(game, game.achievedIds)
            val firstHint = session.referenceHint() ?: error("no first hint")
            session.submitPlayerChoice(firstHint)
            assertEquals(ExerciseStatus.IN_PROGRESS, session.status)
            val before = encodeState(session.state)
            val secondHint = session.referenceHint() ?: error("no second hint")
            session.submitPlayerChoice(secondHint)
            assertTrue(session.undoLastPlayerMove())
            assertEquals(1, session.retryCount)
            assertTrue(before.contentEquals(encodeState(session.state)), "undo must restore byte-exact state")
            assertEquals(ExerciseStatus.IN_PROGRESS, session.status)

            val errorsBefore = session.errorCount
            session.restartFromOpening()
            assertEquals(2, session.retryCount)
            assertEquals(errorsBefore, session.errorCount)
            assertEquals(ExerciseStatus.IN_PROGRESS, session.status)
            val fresh = newSession(game, game.achievedIds)
            assertTrue(
                encodeState(session.state).contentEquals(encodeState(fresh.state)),
                "restart must reproduce the opening player-turn state",
            )
        }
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
