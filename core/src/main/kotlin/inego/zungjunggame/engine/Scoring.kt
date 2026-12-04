package inego.zungjunggame.engine

/**
 * One scored pattern line on a winning hand.
 *
 * @param id stable reference page id / L10n key ([PatternIds]); never a display string
 * @param points points contributed by this pattern
 * @param formatArgs optional MessageFormat args (e.g. value-honor set count)
 */
data class HandScoreComponent(
    val id: String,
    val points: Int,
    val formatArgs: List<Any> = emptyList(),
)

data class HandScoreDetails(
    var totalScore: Int = 0,
    var uncappedTotal: Int = 0,
    val components: MutableList<HandScoreComponent> = mutableListOf(),
)

/**
 * Zung Jung hand scoring.
 *
 * Ported from zj-self-play `engine/scoring.*`.
 */
object Scoring {
    /**
     * Scores one hand.
     *
     * [claimedDiscard] is the winning tile when the hand was completed by a discard, already
     * folded into `ps.concealed` by the caller, and `-1` on a self-draw. It only matters to
     * series 4.2, where a pung counts as concealed only when all three of its tiles came from
     * the wall.
     *
     * [winningTile] is the tile that completed the hand. It is required for Nine Gates: the
     * hand must have been a 9-way call before that tile arrived. It defaults to
     * [claimedDiscard], so discard-win callers need only pass the claim.
     */
    fun computeHandScoreDetails(
        ps: PlayerState,
        playerIndex: Int,
        eastSeat: Int = 0,
        allowChickenHands: Boolean = true,
        claimedDiscard: Int = -1,
        winningTile: Int = claimedDiscard,
    ): HandScoreDetails {
        val facts = ScoringDetail.analyzeHand(ps)

        // Irregular fast path: Thirteen Terminals. It is a fully concealed 14-tile hand, so
        // it can never coexist with a declared meld; the fast scorer gates it the same way.
        if (facts.totalMeldedSets == 0 && HuCheck.isThirteenTerminalsHand(ps.concealed)) {
            return ScoringDetail.computeThirteenTerminalsDetails()
        }

        // Nine Gates listed-limit fast path. The winning tile is required: the
        // hand must have been a 9-way call before that tile arrived.
        if (facts.isConcealed && facts.pureOneSuit &&
            HuCheck.isNineGatesWin(ps.concealed, facts.singleSuit, winningTile)
        ) {
            return ScoringDetail.computeNineGatesDetails()
        }

        // Seven Pairs — may also admit a higher-scoring regular 4-sets+pair decomposition
        // (e.g. concealed Four Identical Sequences 5.1.4 or Two Identical Sequences Twice 5.1.2).
        if (facts.totalMeldedSets == 0 && HuCheck.isSevenPairsHand(ps.concealed)) {
            val sevenPairs = ScoringDetail.computeSevenPairsDetails(facts)
            if (HuCheck.canDecompose(ps.concealed, 4)) {
                val regular = ScoringDetail.computeBestRegularHandDetails(
                    ps,
                    facts,
                    SeatWinds.tileForPlayer(playerIndex, eastSeat),
                    allowChickenHands = allowChickenHands,
                    claimedDiscard = claimedDiscard,
                )
                if (regular.totalScore > sevenPairs.totalScore) return regular
            }
            return sevenPairs
        }

        return ScoringDetail.computeBestRegularHandDetails(
            ps,
            facts,
            SeatWinds.tileForPlayer(playerIndex, eastSeat),
            allowChickenHands = allowChickenHands,
            claimedDiscard = claimedDiscard,
        )
    }

    /**
     * True if [ps] forms a complete winning shape with 0 pattern points (chicken hand).
     */
    fun isPatternlessHand(
        ps: PlayerState,
        playerIndex: Int,
        eastSeat: Int = 0,
        winningTile: Int = -1,
    ): Boolean {
        val patterned = computeHandScoreDetails(
            ps,
            playerIndex,
            eastSeat,
            allowChickenHands = false,
            winningTile = winningTile,
        )
        if (patterned.totalScore > 0) return false
        val chicken = computeHandScoreDetails(
            ps,
            playerIndex,
            eastSeat,
            allowChickenHands = true,
            winningTile = winningTile,
        )
        return chicken.components.any { it.id == PatternIds.CHICKEN_HAND }
    }

    /**
     * Fast zero-allocation winning-shape check: true iff [counts] together with
     * [melds] declared sets forms a legal Zung Jung winning shape (regular, Seven
     * Pairs, Thirteen Terminals, or Nine Gates — which is also regular).
     */
    fun isWinningShape(counts: IntArray, melds: Int): Boolean {
        if (melds !in 0..4) return false
        if (HuCheck.canDecompose(counts, 4 - melds)) return true
        return melds == 0 &&
            (HuCheck.isSevenPairsHand(counts) || HuCheck.isThirteenTerminalsHand(counts))
    }

    /**
     * Zero-allocation exact score value matching `computeHandScoreDetails(...).totalScore`.
     * Preferred on hot paths (AI tenpai evaluation, legal-Hu enumeration).
     */
    fun computeHandScoreValue(
        ps: PlayerState,
        playerIndex: Int,
        eastSeat: Int = 0,
        allowChickenHands: Boolean = true,
        claimedDiscard: Int = -1,
        winningTile: Int = claimedDiscard,
    ): Int = ScoringDetail.computeHandScoreValue(
        ps = ps,
        seatWindTile = SeatWinds.tileForPlayer(playerIndex, eastSeat),
        allowChickenHands = allowChickenHands,
        claimedDiscard = claimedDiscard,
        winningTile = winningTile,
    )

    /**
     * Variant of [computeHandScoreValue] for callers that have already verified [ps] forms a
     * winning shape (e.g. via [HuCheck.winningWaitMask]), skipping redundant decomposition checks.
     */
    internal fun computeKnownWinningScoreValue(
        ps: PlayerState,
        playerIndex: Int,
        eastSeat: Int = 0,
        allowChickenHands: Boolean = true,
        claimedDiscard: Int = -1,
        knownNoMelds: Boolean = false,
        winningTile: Int = claimedDiscard,
    ): Int = ScoringDetail.computeHandScoreValue(
        ps = ps,
        seatWindTile = SeatWinds.tileForPlayer(playerIndex, eastSeat),
        allowChickenHands = allowChickenHands,
        claimedDiscard = claimedDiscard,
        knownWinningShape = true,
        knownNoMelds = knownNoMelds,
        winningTile = winningTile,
    )

    /**
     * Zero-allocation exact score value matching
     * `computeHandScoreDetails(state, winner, includeClaimedDiscard).totalScore`.
     */
    fun computeHandScoreValue(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): Int = ScoringDetail.computeHandScoreValue(state, winner, includeClaimedDiscard)

    /**
     * Score a Hu against a frozen discard/kong [context]. The claimed tile and the
     * reaction bonuses come from the context, not the live `last_*` fields.
     */
    internal fun computeHandScoreValue(
        state: GameState,
        winner: Int,
        context: ReactionContext,
    ): Int = ScoringDetail.computeHandScoreValue(state, winner, context)

    fun computeHandScoreDetails(
        state: GameState,
        winner: Int,
        includeClaimedDiscard: Boolean,
    ): HandScoreDetails {
        if (winner !in 0 until NUM_PLAYERS) return HandScoreDetails()
        if (includeClaimedDiscard && state.lastDiscarded !in 0 until NUM_TILE_TYPES) {
            return HandScoreDetails()
        }
        // Fast zero-allocation rejection for the >99% of checks that are not winning shapes.
        if (!ScoringDetail.isWinningShapeForState(state, winner, includeClaimedDiscard)) {
            return HandScoreDetails()
        }

        val scoredHand = state.players[winner].copy()
        var claimedDiscard = -1
        if (includeClaimedDiscard) {
            ++scoredHand.concealed[state.lastDiscarded]
            claimedDiscard = state.lastDiscarded
        }
        val winningTile = when {
            includeClaimedDiscard -> state.lastDiscarded
            state.lastDrawnPlayer == winner && state.lastDrawnTile in 0 until NUM_TILE_TYPES ->
                state.lastDrawnTile
            else -> -1
        }

        // Score patterns with chicken off first so a 9.x incidental (win on kong,
        // rob, final draw/discard, blessing) is not blocked by the 5-pt minimum,
        // and is not stacked on top of the 1-pt chicken residual.
        val patterned = computeHandScoreDetails(
            scoredHand,
            winner,
            state.eastSeat,
            allowChickenHands = false,
            claimedDiscard = claimedDiscard,
            winningTile = winningTile,
        )
        if (patterned.totalScore >= 320) return patterned

        val chickenDetails =
            if (patterned.totalScore > 0) {
                null
            } else {
                computeHandScoreDetails(
                    scoredHand,
                    winner,
                    state.eastSeat,
                    allowChickenHands = true,
                    claimedDiscard = claimedDiscard,
                    winningTile = winningTile,
                )
            }
        val winningShape = patterned.totalScore > 0 || (chickenDetails?.totalScore ?: 0) > 0
        if (!winningShape) return HandScoreDetails()

        val score =
            if (patterned.totalScore > 0) {
                ScoringDetail.buildScoreFromDetails(patterned)
            } else {
                ScoringDetail.ScoreBuildState()
            }
        ScoringDetail.applyContextualBonusPatterns(state, winner, includeClaimedDiscard, score)
        val built = score.build()
        if (built.totalScore > 0) return built
        if (state.allowChickenHands && chickenDetails != null && chickenDetails.totalScore > 0) {
            return chickenDetails
        }
        return HandScoreDetails()
    }

    /**
     * Pattern breakdown for the finished winning hand; empty on exhaustive draw.
     *
     * Mirrors zj-server's `GameState::settlement_score_details`: the discarder comes from
     * [GameState.winSource] first and only then from [GameState.decisionType] /
     * [GameState.lastDiscarder], and a discarder that is the winner themselves counts as a
     * self-draw.
     */
    fun computeHandScoreDetails(state: GameState): HandScoreDetails {
        if (state.handScore <= 0) return HandScoreDetails()

        val winner = if (state.winnerSeat >= 0) state.winnerSeat else state.currentPlayer
        if (winner !in 0 until NUM_PLAYERS) return HandScoreDetails()

        val discarder =
            when {
                state.winSource >= 0 -> state.winSource
                state.decisionType == DecisionType.ReactToDiscard && state.lastDiscarder >= 0 ->
                    state.lastDiscarder
                else -> -1
            }
        val isSelfDraw = discarder < 0 || discarder == winner
        return computeHandScoreDetails(state, winner, !isSelfDraw)
    }
}
