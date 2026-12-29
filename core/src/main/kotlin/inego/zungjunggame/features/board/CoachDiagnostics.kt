package inego.zungjunggame.features.board

import com.badlogic.gdx.Gdx
import inego.zungjunggame.engine.*
import inego.zungjunggame.engines.nn.NnCoachEvaluation
import inego.zungjunggame.engines.nn.WinningCombo
import inego.zungjunggame.engines.nn.actionIndex
import inego.zungjunggame.render.hint.RecommendationTradeoff
import inego.zungjunggame.render.hint.StudyOverlay
import inego.zungjunggame.render.hint.TableHintState
import inego.zungjunggame.render.hint.formatChancePercent
import inego.zungjunggame.render.hint.expectedWinningTilesInWall
import inego.zungjunggame.render.hint.goal
import inego.zungjunggame.render.hint.recommendationTradeoff
import inego.zungjunggame.render.richtext.TileNotation
import inego.zungjunggame.render.ui.HandsTableText
import inego.zungjunggame.session.table.expandMelds
import kotlin.math.exp
import kotlin.math.round

/** Trace of one accepted human hint. Never run inference or inspect hidden tiles here. */
object CoachDiagnostics {
    var enabled = false

    internal fun log(
        model: LocalModelId, hand: Int, state: GameState, hints: TableHintState, result: NnCoachEvaluation?,
    ) {
        if (!enabled) return
        val study = hints.study ?: return
        val rec = study.recommendation ?: return
        val coach = hints.coach
        val grades = StudyOverlay.optionGrades(hints)
        val player = state.currentPlayer
        val concealed = study.hand.indices.joinToString("") { TileNotation.token(it).repeat(study.hand[it]) }
        val melds = expandMelds(state.players[player], player).joinToString(" ") { group ->
            group.tiles.joinToString("") { TileNotation.token(it.tileType) }
        }
        fun line(text: String) = Gdx.app.log("ZjCoach", text)
        line("HINT model=${model.value} hand=$hand wall=${state.liveWallSize} seat=${TileNotation.token(state.seatWindTile(player))} " +
            "patternless=${state.allowChickenHands} " +
            "tiles=$concealed melds=[$melds] decision=${state.decisionType} recommended=${rec.label()} " +
            "source=${if (result == null) "fallback" else "policy"}" +
            (if (state.decisionType == DecisionType.ReactToDiscard) " on=${TileNotation.token(state.lastDiscarded)}" else ""))
        line("summary=${StudyOverlay.summaryText(study, coach, rec, grades[rec])}")
        val goal = study.goal(coach)
        when (val tradeoff = study.recommendationTradeoff(coach)) {
            is RecommendationTradeoff.SkippedWin -> {
                val target = tradeoff.payoff
                line("Win skipped: ${tradeoff.winChoice.label()}" +
                    (if (target != null) " target=${target.combo.label()}" +
                        (target.percent?.let { " modelEstimate=${formatChancePercent(it)}" }.orEmpty()) else ""))
            }
            is RecommendationTradeoff.ReadySacrifice -> {
                line("Ready hand given up. " + tradeoff.alternatives.entries.joinToString { (move, reason) -> "${move.label()}=$reason" })
            }
            is RecommendationTradeoff.HigherScoringUpside -> {
                val target = tradeoff.payoff
                val over = if (tradeoff.alternatives.isEmpty()) "" else
                    " over " + tradeoff.alternatives.joinToString { it.label() }
                line("Higher-scoring upside$over: target=${target.combo.label()}" +
                    (target.percent?.let { " modelEstimate=${formatChancePercent(it)}" }.orEmpty()))
            }
            null -> Unit
        }
        if (goal != null) {
            val share = goal.percent?.let(::formatChancePercent)
                ?: coach?.prospects?.get(goal.combo)?.takeIf { goal.source == "model prospect" }
            line("goal=${goal.combo.label()} from ${goal.source}" +
                (if (share != null) " modelEstimate=$share" else ""))
        }
        if (study.excluded.isNotEmpty()) line("excludedPatterns=${study.excluded.joinToString()}")

        val forecast = coach?.forecast
        fun policy(choice: Choice) = result?.policyLogits?.get(actionIndex(state, choice))
        val best = policy(rec)
        for ((choice, preview) in study.previews.entries.sortedByDescending { policy(it.key) }) {
            val index = actionIndex(state, choice)
            val action = forecast?.actions?.get(choice)
            line(buildString {
                append("${choice.label()} ${grades[choice]}")
                if (choice != rec) append(" hover=\"${StudyOverlay.summaryText(study, coach, choice, grades[choice])}\"")
                if (best != null && result != null) {
                    val relative = exp((result.policyLogits[index] - best).toDouble())
                    append(" policyVsBest=${(100 * relative).rounded()}%")
                }
                forecast?.points(choice, rec)?.let { append(" deltaPtsVsRec=${it.rounded()}") }
                action?.outcomes?.let {
                    append(" win=${formatChancePercent(it.win)} draw=${formatChancePercent(it.draw)}")
                    append(" largeLoss=${formatChancePercent(it.largeLoss)}")
                }
                append(" shanten=${preview.shanten} improvingUnseen=${preview.unseen}")
                preview.followUp?.let { append(" followUpDiscard=${TileNotation.token(it)}") }
                for (wait in preview.waits) {
                    append(" wait=${TileNotation.token(wait.tileType)}x${wait.unseen}(self=${wait.score},claim=${wait.claimScore})")
                }
                if (choice.kind == ChoiceKind.Discard) {
                    coach?.expectedWinningTilesInWall(preview)?.let { append(" expectedWinningInWall=${it.rounded()}") }
                    coach?.dealInPercent?.get(choice.tile())?.let {
                        append(" dealIn=${formatChancePercent(it)}(${coach.danger[choice.tile()]})")
                    }
                    coach?.waitPercent?.get(choice.tile())?.let { waits ->
                        append(" oppWait(R/O/L)=" + waits.joinToString("/", transform = ::formatChancePercent))
                    }
                }
                val shares = action?.combosGivenWin.orEmpty()
                if (shares.isNotEmpty()) {
                    val over25 = shares.entries.sumOf { (combo, share) -> if (combo.score > 25) share else 0.0 }
                    append(" knownOver25GivenWin=${formatChancePercent(over25)} combosGivenWin=")
                    append(shares.entries.take(4).joinToString { (combo, share) ->
                        "${combo.label()}=${formatChancePercent(share)}"
                    })
                }
            })
        }
    }

    private fun Choice.label() = when (kind) {
        ChoiceKind.Pass -> "Pass"
        ChoiceKind.Hu -> "Hu($payload)"
        ChoiceKind.Chow -> "Chow(" + (payload..payload + 2).joinToString("") { TileNotation.token(it) } + ")"
        else -> "$kind(${TileNotation.token(tile())})"
    }

    private fun Double.rounded() = round(this * 100) / 100

    private fun WinningCombo.label() = if (ids.isEmpty()) "other" else
        ids.joinToString("+") { HandsTableText.patternName(it, honors.coerceAtLeast(1)) } + "(${score}pt)"

}
