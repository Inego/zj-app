package inego.zungjunggame.engine

/** Public counterfactuals. Never resolve competing bids or peek at the next draw. */
data class StudyPreview(
    val shanten: Int,
    val improving: Map<Int, Int> = emptyMap(),
    val waits: List<ScoredWait> = emptyList(),
    val followUp: Int? = null,
    val lines: List<Line> = emptyList(),
    val win: HandScoreDetails? = null,
) {
    data class Line(val draw: Int, val drawUnseen: Int, val discard: Int, val wait: ScoredWait)
    val unseen = improving.values.sum()
    val patterns = (waits.flatMap { it.components + it.claimComponents } + win?.components.orEmpty())
        .distinctBy { it.id }

    companion object {
        fun forChoice(state: GameState, seat: Int, choice: Choice, explore: Boolean = false): StudyPreview {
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
                val lines = mutableListOf<Line>()
                if (explore && base == 1) for (draw in improvements.keys) {
                    hand.concealed[draw]++
                    for (drop in hand.concealed.indices) {
                        if (drop == draw || hand.concealed[drop] == 0) continue
                        hand.concealed[drop]--
                        hand.activeConcealedTileCount = -1
                        if (DeficiencyFast.handDeficiencyFast(hand) == 0) {
                            for (last in unseen.indices) {
                                val left = unseen[last] - if (last == draw) 1 else 0
                                if (left <= 0) continue
                                hand.concealed[last]++
                                hand.activeConcealedTileCount = -1
                                if (DeficiencyFast.handDeficiencyFast(hand) == -1) {
                                    val wait = DiscardWaits.completion(hand, seat, state.eastSeat,
                                        state.allowChickenHands, last, left)
                                    if (wait.score > 0) lines += Line(draw, unseen[draw], drop, wait)
                                }
                                hand.concealed[last]--
                            }
                        }
                        hand.concealed[drop]++
                    }
                    hand.concealed[draw]--
                }
                return StudyPreview(base, improvements, waits, discard, lines)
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
