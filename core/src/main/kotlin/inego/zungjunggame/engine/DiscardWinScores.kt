package inego.zungjunggame.engine

/** Scores possible on a discard from the acting player's view, with three or four exposed melds. */
internal object DiscardWinScores {
    /** Null means the position is outside the supported scope. An empty set rules out a win. */
    fun possible(state: GameState, opponent: Int, discard: Int): Set<HandScoreDetails>? {
        if (state.decisionType != DecisionType.ActOnHand || state.liveWallSize == 0) return null
        val player = state.players[opponent]
        val exposed = Deficiency.countExposedMelds(player)
        if (exposed !in 3..4 || exposed != Deficiency.countOpenMelds(player)) return null

        val hand = PlayerState()
        player.openChows.copyInto(hand.openChows)
        player.pungsKongs.copyInto(hand.pungsKongs)
        val unseen = state.unknownTileCountsByPlayer[state.currentPlayer]
        return buildSet {
            fun score(pair: Int) {
                hand.concealed[pair] += 2
                // The offered tile was already accounted for in the acting player's hand.
                if (hand.concealed[discard] > 0 && hand.concealed.indices.all { tile ->
                        hand.concealed[tile] <= unseen[tile] + if (tile == discard) 1 else 0
                    }
                ) {
                    val score = Scoring.computeHandScoreDetails(
                        hand, opponent, state.eastSeat, state.allowChickenHands, claimedDiscard = discard,
                    )
                    if (score.totalScore > 0) add(score)
                }
                hand.concealed[pair] -= 2
            }

            if (exposed == 4) {
                score(discard)
            } else {
                fun scoreWithSet(first: Int, second: Int, third: Int) {
                    hand.concealed[first]++
                    hand.concealed[second]++
                    hand.concealed[third]++
                    if (hand.concealed[discard] > 0) {
                        for (pair in hand.concealed.indices) score(pair)
                    } else {
                        score(discard)
                    }
                    hand.concealed[first]--
                    hand.concealed[second]--
                    hand.concealed[third]--
                }
                for (tile in hand.concealed.indices) scoreWithSet(tile, tile, tile)
                for (first in 0 until NUM_SUITED_TILES) {
                    if (first % 9 < 7) scoreWithSet(first, first + 1, first + 2)
                }
            }
        }
    }
}
