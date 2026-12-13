package inego.zungjunggame.engine

/** Public counterfactuals. Never resolve competing bids or peek at the next draw. */
data class StudyPreview(
    val shanten: Int,
    val improving: Map<Int, Int> = emptyMap(),
    val waits: List<ScoredWait> = emptyList(),
    val followUp: Int? = null,
    val win: HandScoreDetails? = null,
) {
    val unseen = improving.values.sum()
    val patterns = (waits.flatMap { it.components + it.claimComponents } + win?.components.orEmpty())
        .distinctBy { it.id }

    companion object {
        fun forChoice(state: GameState, seat: Int, choice: Choice): StudyPreview {
            val hand = state.players[seat].copy()
            val unseen = state.unknownTileCountsByPlayer[seat]
            val x = choice.payload
            when (choice.kind) {
                ChoiceKind.Hu -> return StudyPreview(-1, win = Scoring.computeHandScoreDetails(
                    state, seat, state.decisionType == DecisionType.ReactToDiscard,
                ))
                ChoiceKind.Discard -> hand.concealed[x]--
                ChoiceKind.Pass, ChoiceKind.Keep -> Unit
                ChoiceKind.Chow -> {
                    hand.openChows[x / 9 * 7 + x % 9]++
                    for (tile in x..x + 2) if (tile != state.lastDiscarded) hand.concealed[tile]--
                }
                ChoiceKind.Pung -> {
                    hand.concealed[x] -= 2
                    hand.pungsKongs[x] = PlayerState.PK_OPEN_PUNG
                }
                ChoiceKind.Kong, ChoiceKind.PromoteKong, ChoiceKind.ConcealedKong -> {
                    hand.concealed[x] = 0
                    hand.pungsKongs[x] = if (choice.kind == ChoiceKind.ConcealedKong)
                        PlayerState.PK_CONCEALED_KONG else PlayerState.PK_OPEN_KONG
                }
            }
            fun assess(discard: Int?): StudyPreview {
                hand.activeConcealedTileCount = -1
                val base = DeficiencyFast.handDeficiencyFast(hand)
                val improvements = linkedMapOf<Int, Int>()
                val waits = mutableListOf<ScoredWait>()
                for (tile in unseen.indices) {
                    if (unseen[tile] <= 0) continue
                    hand.concealed[tile]++
                    hand.activeConcealedTileCount = -1
                    if (DeficiencyFast.handDeficiencyFast(hand) < base) {
                        if (base == 0) waits += DiscardWaits.completion(
                            hand, seat, state.eastSeat, state.allowChickenHands, tile, unseen[tile],
                        )
                        if (base > 0 || waits.last().score > 0) improvements[tile] = unseen[tile]
                    }
                    hand.concealed[tile]--
                }
                return StudyPreview(base, improvements, waits, discard)
            }
            if (choice.kind !in listOf(ChoiceKind.Chow, ChoiceKind.Pung, ChoiceKind.Keep)) return assess(null)
            return hand.concealed.indices.filter { hand.concealed[it] > 0 }.map {
                hand.concealed[it]--
                val result = assess(it)
                hand.concealed[it]++
                result
            }.minWith(compareBy<StudyPreview> { it.shanten }.thenByDescending { it.unseen })
        }
    }
}
