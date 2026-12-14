package inego.zungjunggame.features.board

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.Choice
import inego.zungjunggame.engine.PatternIds
import inego.zungjunggame.engine.ChoiceKind
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.DecisionType
import inego.zungjunggame.engine.GameState
import inego.zungjunggame.engine.HintMode
import inego.zungjunggame.engine.LocalModelId
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.engine.Scoring
import inego.zungjunggame.engines.PlayingEngine
import inego.zungjunggame.engines.nn.NnPlayingEngine
import inego.zungjunggame.hints.OmniscientHintSearch
import inego.zungjunggame.hints.UcbFlatMcHintSearch
import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.net.PatternlessRule
import inego.zungjunggame.platform.McHints
import inego.zungjunggame.platform.SafeArea
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.handend.HandEndAction
import inego.zungjunggame.render.hint.*
import inego.zungjunggame.engine.StudyPreview
import inego.zungjunggame.engine.PlayerState
import inego.zungjunggame.render.hint.TableHintState
import inego.zungjunggame.render.online.LatencyLabel
import inego.zungjunggame.render.table.HudBand
import inego.zungjunggame.render.table.PlayTableView
import inego.zungjunggame.render.seats.PlayerLabels
import inego.zungjunggame.render.seats.NameTone
import inego.zungjunggame.features.score.ScoreBreakdownContent
import inego.zungjunggame.features.score.SettlementSeatLine
import inego.zungjunggame.session.board.BoardController
import inego.zungjunggame.session.hosts.FreePlayBreakdownPort
import inego.zungjunggame.session.GameSession
import inego.zungjunggame.session.snapshots.HandSnapshot
import inego.zungjunggame.session.LiveHand
import inego.zungjunggame.session.hosts.PlayHost
import inego.zungjunggame.ui.stack.SessionKind
import inego.zungjunggame.session.table.TableViewState
import inego.zungjunggame.session.snapshots.formatHandStatusLabel
import inego.zungjunggame.render.ui.AppPalette

/**
 * Presentation side of free play: top-right status badge, hand-end score
 * breakdown, and the desktop MC hint lifecycle.
 *
 * Lifted out of `session.FreePlayHost` so `session/` stays free of render
 * imports. Hand-end content is projected onto
 * [inego.zungjunggame.runtime.AppModel]; this presenter announces the
 * breakdown route. Session state remains on [GameSession] / [LiveHand].
 */
class FreePlayPresenter(
    private val session: GameSession,
    private val table: PlayTableView,
    private val breakdown: FreePlayBreakdownPort,
    private val board: BoardController,
    private val engine: PlayingEngine,
    /**
     * The linear, match-unaware Ev policy behind [HintMode.STRONG]. Same policy
     * the Strong bot level plays; ranking only, with no MC refinement.
     */
    private val strongEngine: PlayingEngine,
    private val opponentEngine: () -> PlayingEngine = { engine },
    private val neuralEngine: (LocalModelId) -> PlayingEngine = { strongEngine },
    private val noviceHintEngine: PlayingEngine = engine,
    private val beginnerHintEngine: PlayingEngine = engine,
    private val intermediateHintEngine: PlayingEngine = engine,
    private val sessionKind: () -> SessionKind,
    private val playHintChoice: (Choice) -> Boolean,
    private val requestFrame: () -> Unit = { Gdx.graphics?.requestRendering() },
) {
    /**
     * Background sequential UCB flat MC for the Standard bot HINT mode. Started
     * only where [McHints] allows it; never on the render thread.
     */
    private val mcHintSearch = UcbFlatMcHintSearch(engine = engine)

    /**
     * Background perfect-information SP-MCTS + Pattern Seekers for the
     * Omniscient HINT mode. Publishes at Phase 0 and ~1 Hz and wakes the render
     * loop via [requestFrame].
     */
    private val omniscientSearch = OmniscientHintSearch(onPublish = requestFrame)

    /** Accumulator for ~1 s MC label / highlight refresh. */
    private var mcHintUiRefreshSec: Float = 0f

    /** True once [omniscientSearch] has been kicked off for the current human turn. */
    private var omniscientTurnStarted: Boolean = false

    /** Last snapshot revision pushed for Omniscient mode. */
    private var lastAppliedOmniscientRev: Long = -1L

    /** Current hint presentation snapshot, published onto [TableRenderInputs]. */
    private var neuralHintRequest: Any? = null
    var hintState: TableHintState = TableHintState.Empty
        private set

    private var study = StudyState()
    private var studyMode: HintMode? = null
    private var decisionRevision = -1L
    val inspecting get() = study.inspecting && studyMode == session.gameConfig.hintMode

    private var selectedVisualId = -1

    /** Return true to consume a preview, false to let the normal commit path handle it. */
    fun preview(choice: Choice, visualId: Int = -1): Boolean {
        // Threats alone annotates the board without intercepting normal moves.
        if (!inspecting || !study.compare) return false
        if (decisionRevision != board.revision) return true
        if (choice in study.previews) {
            // Only discards need to distinguish physical copies of the same tile.
            if (choice == study.selected &&
                (choice.kind != ChoiceKind.Discard || visualId == selectedVisualId)
            ) return false
            selectedVisualId = visualId
            val pinDiscard = !study.blind && choice.kind == ChoiceKind.Discard
            study = study.copy(selected = choice, pin = if (pinDiscard) choice else study.pin, page = 0)
            publishStudy()
        }
        return true
    }

    private fun publishStudy() {
        val visible = if (study.hidden) study.copy(recommendation = null) else study
        hintState = hintState.copy(study = visible.copy(canUndo = board.canUndo))
        requestFrame()
    }

    fun study(action: StudyAction, hand: LiveHand) {
        val mode = session.gameConfig.hintMode
        val state = hand.state ?: return
        if (sessionKind() != SessionKind.FreePlay || mode == HintMode.OMNISCIENT ||
            mode == HintMode.NONE || !TableViewState.fromGameState(state, hand.humanSeat).isHumanInteractiveTurn
        ) return
        when (action) {
            StudyAction.More -> {
                if (study.expanded) {
                    study = study.copy(
                        expanded = false, compare = false, patterns = false, threats = false,
                        blind = false, focus = null, selected = null, pin = null, page = 0,
                    )
                } else {
                    study = study.copy(expanded = true, page = 0)
                    prepareStudy(hand, state, mode)
                }
            }
            StudyAction.Advanced -> study = study.copy(advanced = !study.advanced, page = 0)
            StudyAction.First, StudyAction.Second, StudyAction.Third, StudyAction.Fourth -> {
                val id = study.options(hintState.coach).getOrNull(action.ordinal - StudyAction.First.ordinal) ?: return
                study = study.copy(focus = id.takeUnless { study.focus == id }, page = 0)
            }
            StudyAction.Pin -> study = study.copy(pin = study.selected ?: return, page = 0)
            StudyAction.Next -> study = study.copy(page = study.page + 1)
            StudyAction.Compare, StudyAction.Patterns, StudyAction.Threats, StudyAction.Blind -> {
                stopMcHintSearch()
                study = when (action) {
                    StudyAction.Compare -> study.copy(expanded = true, compare = !study.compare, blind = false)
                    StudyAction.Patterns -> study.copy(expanded = true, patterns = !study.patterns, focus = null, page = 0)
                    StudyAction.Threats -> study.copy(expanded = true, threats = !study.threats)
                    else -> {
                        val entering = !study.blind
                        if (entering) hintState = hintState.copy(ui = HintUi.Off)
                        study.copy(expanded = true, compare = true, blind = entering, selected = null, pin = null, page = 0)
                    }
                }
                prepareStudy(hand, state, mode)
            }
            else -> return
        }
        publishStudy()
    }

    private fun excludedPatterns(state: GameState, player: PlayerState): Set<String> = buildSet {
        if (!state.allowChickenHands) add(PatternIds.CHICKEN_HAND)
        val chow = player.openChows.any { it > 0 }
        val set = player.pungsKongs.any { it != PlayerState.PK_NONE }
        if (chow) add(PatternIds.ALL_TRIPLETS)
        if (set) add(PatternIds.ALL_SEQUENCES)
        if (chow || player.pungsKongs.any { it == PlayerState.PK_OPEN_PUNG || it == PlayerState.PK_OPEN_KONG })
            add(PatternIds.CONCEALED_HAND)
        if (chow || set) {
            add(PatternIds.SEVEN_PAIRS)
            add(PatternIds.NINE_GATES)
            add(PatternIds.THIRTEEN_TERMINALS)
        }
    }

    private fun prepareStudy(hand: LiveHand, state: GameState, mode: HintMode) {
        studyMode = mode
        decisionRevision = board.revision
        study = study.copy(neural = mode is HintMode.Neural)
        if (!study.inspecting) {
            publishStudy()
            return
        }
        val seat = hand.humanSeat
        val legal = board.allowedChoices(state)
        if (legal.isEmpty()) return
        val seats = List(3) { offset ->
            val other = (seat + 1 + offset) % 4
            val player = state.players[other]
            val melds = List(player.meldCount) { slot ->
                val value = player.meldValue[slot]
                if (player.meldKind[slot] == PlayerState.MELD_CHOW) {
                    val first = value / 7 * 9 + value % 7
                    listOf(first, first + 1, first + 2)
                } else List(if (player.pungsKongs[value] == PlayerState.PK_OPEN_PUNG) 3 else 4) { value }
            }
            PublicSeat(melds, state.discards[other].toList())
        }
        val player = state.players[seat]
        val excluded = excludedPatterns(state, player)
        val previews = legal.associateWith { StudyPreview.forChoice(state, seat, it, study.patterns) }
        study = study.copy(hand = player.concealed.toList(), excluded = excluded, previews = previews,
            exactOptions = if (study.patterns) previews.values.winningOptions() else emptyList(), seats = seats)
        val choices = BoardController.toChoiceList(legal)
        when (mode) {
            is HintMode.Neural -> showNeuralHint(mode, hand, state, choices)
            HintMode.NOVICE -> showEngineHint(noviceHintEngine, state, choices)
            HintMode.BEGINNER -> showEngineHint(beginnerHintEngine, state, choices)
            HintMode.INTERMEDIATE -> showEngineHint(intermediateHintEngine, state, choices)
            HintMode.STRONG -> showEngineHint(strongEngine, state, choices)
            HintMode.STANDARD_BOT -> showEngineHint(engine, state, choices)
            else -> Unit
        }
        publishStudy()
    }

    private val statusGlyph = GlyphLayout()
    private val ruleGlyph = GlyphLayout()

    private companion object {
        const val MC_HINT_UI_REFRESH_SEC = 1.0f
    }

    /**
     * Hand-end content for a terminal board — a win or an exhaustive draw — or
     * null when the card should not be up. Both outcomes own the same card: a
     * draw is simply the zero-pattern, zero-payment case, so its settlement still
     * shows every seat's running total instead of a bare center banner. Free-play:
     * the primary CTA flips to New game after the last hand is recorded. Tutorial:
     * same pattern card + settlement (no Scores / Next hand — coach Next
     * continues).
     */
    fun buildPresentation(hand: HandSnapshot): ScoreBreakdownContent? {
        val kind = sessionKind()
        if (kind != SessionKind.FreePlay && kind != SessionKind.Tutorial) return null
        val state = hand.state
        if (!hand.active || state == null) return null
        if (!state.isTerminal()) return null
        val human = hand.humanSeat
        val winnerSeat = if (state.handScore > 0) state.currentPlayer else null
        val discarder = if (winnerSeat != null &&
            state.decisionType == DecisionType.ReactToDiscard &&
            state.lastDiscarder in 0 until NUM_PLAYERS
        ) {
            state.lastDiscarder
        } else {
            null
        }
        // The card header labels the verdict separately from the name, so the
        // name can be painted bright and the label muted. A draw's verdict is its
        // own label. The collapsed bar shows the same winner name (or draw label).
        val winTitle = winnerSeat?.let { PlayerLabels.winTitle(it, human) }
        val winSource = winnerSeat?.let { PlayerLabels.winSourceTitle(discarder, human) }
        val headline = winTitle?.name ?: L10n.get("hand.draw")
        val headlineLabel = winTitle?.label.orEmpty()
        val headlineTone = winTitle?.tone ?: NameTone.Neutral
        val headlineDetail = winSource?.name.orEmpty()
        val headlineDetailLabel = winSource?.label.orEmpty()
        val headlineDetailTone = winSource?.tone ?: NameTone.Neutral
        val winSourceLabel = winnerSeat?.let { PlayerLabels.winSourceLabel(discarder, human) }
        if (kind == SessionKind.Tutorial) {
            val deltas = state.computeScoreDeltas()
            return ScoreBreakdownContent(
                details = Scoring.computeHandScoreDetails(state),
                headline = headline,
                headlineLabel = headlineLabel,
                headlineTone = headlineTone,
                headlineDetail = headlineDetail,
                headlineDetailLabel = headlineDetailLabel,
                headlineDetailTone = headlineDetailTone,
                winSourceLabel = winSourceLabel,
                settlement = SettlementSeatLine.build(deltas, deltas, human),
                primaryAction = HandEndAction.NextHand,
                primaryLabel = "",
                showActions = false,
            )
        }
        val (primaryAction, primaryLabel) =
            if (session.isGameComplete() || session.isLastHandOfGame()) {
                HandEndAction.NewGame to L10n.get("hand.new_game")
            } else {
                HandEndAction.NextHand to L10n.get("hand.next")
            }
        return ScoreBreakdownContent(
            details = Scoring.computeHandScoreDetails(state),
            headline = headline,
            headlineLabel = headlineLabel,
            headlineTone = headlineTone,
            headlineDetail = headlineDetail,
            headlineDetailLabel = headlineDetailLabel,
            headlineDetailTone = headlineDetailTone,
            winSourceLabel = winSourceLabel,
            settlement = SettlementSeatLine.build(session.scores.rows().lastOrNull(), human),
            primaryAction = primaryAction,
            primaryLabel = primaryLabel,
        )
    }

    /**
     * Announce the breakdown route for a terminal board (win or exhaustive draw).
     */
    fun syncHandEndBreakdown(liveHand: LiveHand) {
        if (buildPresentation(HandSnapshot.from(liveHand)) != null) {
            breakdown.show()
        } else {
            breakdown.hide()
        }
    }

    /**
     * Top-right status: "N/M" when finite (the template carries the numbers
     * alone — no "Hand"/"Раздача" — so the mobile HUD stays narrow), "Hand N"
     * when unlimited, where a lone number has no denominator to explain it.
     * Tutorial shows a fixed label.
     *
     * The session detail — the online ping, or the restart clock once a shutdown
     * is announced — and the counter share **one line**, so the whole badge sits
     * in the free strip above the Opposite hand. It is right-aligned to
     * [rightBandInnerX], the Right seat's nominal tile band's inner face, not to
     * the menu button: the button is density-scaled chrome in the corner, while
     * the column is a short-side proportion, and anchoring to the button put the
     * digits on the outermost meld of the Right hand.
     *
     * The rule badge ([PatternlessRule]) is the counter's mirror image. In
     * landscape the Left seat is on the short edge, so its hand runs the full
     * height through the top-left corner: the badge sits on the felt right of it,
     * left-aligned to [leftBandInnerX], and the counter sits left of the Right
     * band. In portrait the table publishes a dedicated [HudBand]
     * under the menu ([hud]): the whole line hangs below the button, the rule
     * badge at the window's left safe edge and the counter at its right safe
     * edge, and the Opposite seat's label and row start below the band. Either
     * way the row anchors come from nominal geometry, so a claim rescaling a row
     * never drags the badges.
     *
     * The detail comes **first** and the counter last, flush against the anchor.
     * The ping is volatile (2↔3 digits), the hand number is not; putting the
     * counter on the right keeps it from sliding horizontally as the ping
     * changes.
     *
     * [labelScale] is the table's shared felt-label scale (see
     * [inego.zungjunggame.render.table.TableLayout.feltChrome]). Every HUD
     * line uses it, so the rule badge, hand counter and detail shrink with the
     * tiles and the seat labels instead of keeping their desktop size in a
     * narrow window.
     */
    fun renderHandStatusBadge(
        batch: SpriteBatch,
        screenW: Float,
        screenH: Float,
        leftBandInnerX: Float,
        rightBandInnerX: Float,
        hud: HudBand? = null,
        sessionKind: SessionKind,
        boardHosted: Boolean,
        labelScale: Float,
        playHost: PlayHost? = null,
        latencyMs: Int? = null,
    ) {
        if (!boardHosted || sessionKind == SessionKind.Tutorial) return
        Fonts.ensureCreated()
        val font = Fonts.label
        val pad = Fonts.px(16f)
        val safe = SafeArea.current()
        val topPad = kotlin.math.max(pad, safe.top + pad)
        // The portrait band places the whole line under the menu, edge to edge.
        // Landscape has no band: stop a gap short of the Left column on the felt
        // side, like the counter at the other end.
        val hudLeft = hud?.leftX ?: if (screenW > screenH) {
            leftBandInnerX + Fonts.px(10f)
        } else {
            kotlin.math.max(pad, safe.left + pad)
        }
        val hudRight = hud?.rightX ?: (rightBandInnerX - Fonts.px(10f))
        val handBaselineY = hud?.topY ?: (screenH - topPad)

        // Top rule badge: "Patternless OK" or "Min. 5 pts".
        val allowChicken = playHost?.allowChickenHands ?: session.gameConfig.rules.allowChickenHands
        val ruleText = PatternlessRule.standalone(allowChicken)

        val label = formatHandStatusLabel(
            sessionKind = sessionKind,
            handNumber = playHost?.currentHandNumber ?: session.currentHandNumber(),
            maxHands = playHost?.maxHands ?: session.gameConfig.rules.maxHands,
        )

        // The restart clock outranks the ping: both share the detail slot, and an
        // announced restart is the one the player must see.
        var detailText: String? = null
        var detailColor: Color? = null
        val shutdownPhase = playHost?.shutdownPhase
        val shutdownRemainingMs = playHost?.shutdownRemainingMs
        if (sessionKind == SessionKind.Online) {
            if (shutdownPhase != null && shutdownRemainingMs != null) {
                val totalSeconds = (shutdownRemainingMs / 1000L).coerceAtLeast(0L)
                val timeStr = "%d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
                detailText = L10n.format("online.shutdown_label", timeStr)
                detailColor = if (shutdownPhase == "final") {
                    AppPalette.danger
                } else {
                    AppPalette.warning
                }
            } else {
                // No sample is a dash in the same slot, not a vanished line: the
                // detail keeps its place while presence is between readings.
                detailText = LatencyLabel.text(latencyMs)
                detailColor = LatencyLabel.color(latencyMs)
            }
        }

        Fonts.withFaceScale(font, labelScale) {
            ruleGlyph.setText(font, ruleText)
            Fonts.drawText(batch, font, ruleText, hudLeft, handBaselineY, font.color)

            statusGlyph.setText(font, label)
        }
        val labelW = statusGlyph.width
        val ruleRight = hudLeft + ruleGlyph.width + Fonts.px(12f)

        val detail = detailText
        val detailFont = Fonts.small
        val lineGap = Fonts.px(8f)
        val detailW = if (detail != null) {
            Fonts.withFaceScale(detailFont, labelScale) {
                Fonts.textWidth(detailFont, detail)
            }
        } else {
            0f
        }
        // Drop the detail before it crowds the rule badge; the counter is the
        // primary readout. With the band anchor this only happens on a pane too
        // narrow for the whole line to fit.
        val detailLine = detail?.takeIf {
            detailW + lineGap + labelW <= hudRight - ruleRight
        }
        val lineW = if (detailLine != null) detailW + lineGap + labelW else labelW
        val lineLeft = (hudRight - lineW).coerceAtLeast(ruleRight)
        // The counter is last and flush with the anchor, so the volatile ping
        // changing digit count moves the detail's left edge, never the counter.
        val statusLeft = lineLeft + lineW - labelW

        Fonts.withFaceScale(font, labelScale) {
            Fonts.drawText(batch, font, label, statusLeft, handBaselineY, font.color)
        }
        if (detailLine != null) {
            // The detail face is smaller; share the counter's baseline (the draw
            // y is the cap top, so the difference of cap heights is the offset).
            val detailY = handBaselineY - (font.capHeight - detailFont.capHeight) * labelScale
            Fonts.withFaceScale(detailFont, labelScale) {
                Fonts.drawText(
                    batch,
                    detailFont,
                    detailLine,
                    lineLeft,
                    detailY,
                    detailColor ?: font.color,
                )
            }
        }
    }

    /**
     * HINT / H lifecycle:
     * - Off → classic [PlayingEngine.rank] co-best highlight immediately, and
     *   start background MC for every legal choice where the platform runs it
     *   ([McHints]: desktop only)
     * - After the first 1 s refresh (and each later 1 s): show avgΔ / n labels and
     *   switch highlight to best average score-delta arm(s)
     * - unique highlight → [HintUi.Active]; second press plays it
     * - multi highlight → [HintUi.Exhausted] (button greys; player chooses)
     * - Exhausted → further presses ignored until the turn clears the hint
     *
     * [HintMode.STRONG] uses the Ev policy's ranking directly and never starts
     * MC. Where MC is off (Android, WasmGC) the classic co-best highlight is the
     * whole Standard hint: no labels, no worker thread.
     */
    fun highlightEngineHint(liveHand: LiveHand) {
        // Hints are free-play only.
        if (sessionKind() != SessionKind.FreePlay) return
        val hintMode = session.gameConfig.hintMode
        if (hintMode == HintMode.NONE || inspecting) return
        val state = liveHand.state ?: return
        if (!TableViewState.fromGameState(state, liveHand.humanSeat).isHumanInteractiveTurn) return
        // Hint surface follows the same gate as human commits.
        val allowed = board.allowedChoices(state)
        if (allowed.isEmpty()) return
        val allowedList = BoardController.toChoiceList(allowed)

        when (val hint = hintState.ui) {
            is HintUi.Exhausted -> return
            is HintUi.Active -> {
                val rec = hint.choices[0]
                if (allowed.any { BoardController.matches(it, rec) }) {
                    playHintChoice(rec)
                }
            }
            HintUi.Off -> {
                if (hintMode != HintMode.NONE && hintMode != HintMode.OMNISCIENT &&
                    (study.previews.isEmpty() || study.hand.isEmpty())
                ) {
                    val player = state.players[liveHand.humanSeat]
                    val previews = allowed.associateWith { StudyPreview.forChoice(state, liveHand.humanSeat, it, false) }
                    study = study.copy(
                        neural = hintMode is HintMode.Neural,
                        hand = player.concealed.toList(),
                        excluded = excludedPatterns(state, player),
                        previews = previews,
                    )
                }
                when (hintMode) {
                    HintMode.NOVICE -> showEngineHint(noviceHintEngine, state, allowedList)
                    HintMode.BEGINNER -> showEngineHint(beginnerHintEngine, state, allowedList)
                    HintMode.INTERMEDIATE -> showEngineHint(intermediateHintEngine, state, allowedList)
                    HintMode.STANDARD_BOT -> startMcHintSearch(liveHand, state, allowedList)
                    HintMode.STRONG -> showEngineHint(strongEngine, state, allowedList)
                    is HintMode.Neural -> showNeuralHint(hintMode, liveHand, state, allowedList)
                    HintMode.OMNISCIENT -> {
                        if (!omniscientTurnStarted) {
                            startOmniscientSearch(liveHand, state, allowed)
                        }
                    }
                    HintMode.NONE -> Unit
                }
            }
        }
    }

    private fun showNeuralHint(mode: HintMode.Neural, liveHand: LiveHand, state: GameState, choices: ChoiceList) {
        val policy = neuralEngine(mode.model)
        if (policy !is NnPlayingEngine) {
            showEngineHint(policy, state, choices)
            return
        }
        if (neuralHintRequest != null) return
        val request = Any()
        neuralHintRequest = request
        val revision = board.revision
        policy.requestCoachEval(state, choices) { result ->
            if (neuralHintRequest !== request) return@requestCoachEval
            neuralHintRequest = null
            if (revision != board.revision || !liveHand.active || liveHand.state !== state || sessionKind() != SessionKind.FreePlay ||
                session.gameConfig.hintMode != mode ||
                !TableViewState.fromGameState(state, liveHand.humanSeat).isHumanInteractiveTurn ||
                board.allowedChoices(state) != choices.asList()
            ) return@requestCoachEval
            val best = policy.coachRank(state, choices, result)
            val recommendation = best.takeIf { it.isNotEmpty() }?.let { choices[policy.botIndex(state, choices, it)] }
            hintState = hintState.copy(coach = result?.let { NeuralCoachDetails.from(it, state, choices.asList()) })
            publishEngineHint(choices, best, recommendation)
            requestFrame()
        }
    }

    private fun showEngineHint(policy: PlayingEngine, state: GameState, choices: ChoiceList) {
        publishEngineHint(choices, policy.rank(state, choices))
    }

    /** Publish the co-best legal choices as the current hint. */
    private fun publishEngineHint(choices: ChoiceList, indices: IntArray, recommendation: Choice? = null) {
        val best = ArrayList<Choice>(indices.size)
        for (i in indices) {
            if (i in 0 until choices.size) best.add(choices[i])
        }
        study = study.copy(recommendation = recommendation ?: best.firstOrNull())
        if (!inspecting) hintState = hintState.copy(ui = TableHintState.uiFor(best))
        publishStudy()
    }

    private fun startMcHintSearch(liveHand: LiveHand, state: GameState, choices: ChoiceList) {
        if (sessionKind() != SessionKind.FreePlay) return
        // Classic DefaultEngine co-best: instant, and the whole hint wherever MC
        // playouts are off ([McHints]).
        showEngineHint(engine, state, choices)
        if (!McHints.enabled) return
        mcHintSearch.start(
            liveState = state,
            rootChoices = choices.asList(),
            humanSeat = liveHand.humanSeat,
            rngSeed = liveHand.choiceRng.nextLong(),
        )
        mcHintUiRefreshSec = 0f
    }

    private fun startOmniscientSearch(
        liveHand: LiveHand,
        state: GameState,
        allowed: List<Choice>,
    ) {
        if (sessionKind() != SessionKind.FreePlay) return
        hintState = hintState.copy(mcArms = emptyList())
        omniscientTurnStarted = true
        lastAppliedOmniscientRev = -1L
        omniscientSearch.start(
            liveState = state,
            rootChoices = allowed,
            humanSeat = liveHand.humanSeat,
            opponentEngine = opponentEngine(),
            rngSeed = liveHand.choiceRng.nextLong(),
        )
        applyOmniscientSnapshotIfChanged()
    }

    fun stopMcHintSearch() {
        decisionRevision = -1L
        selectedVisualId = -1
        study = StudyState(
            expanded = study.expanded, advanced = study.advanced,
            compare = study.compare, blind = study.blind, threats = study.threats, patterns = study.patterns,
        )
        neuralHintRequest = null
        mcHintSearch.stop()
        mcHintSearch.clearSnapshot()
        omniscientSearch.stop()
        omniscientSearch.clearSnapshot()
        omniscientTurnStarted = false
        lastAppliedOmniscientRev = -1L
        mcHintUiRefreshSec = 0f
        hintState = TableHintState.Empty
    }

    /**
     * Pull published MC stats and switch highlights to best avgΔ.
     * Called only on the 1 s UI refresh cadence (not on Hint press).
     */
    private fun applyMcHintSnapshotToTable() {
        val snap = mcHintSearch.snapshot()
        if (snap == null) {
            hintState = hintState.copy(mcArms = emptyList())
            return
        }
        val best = snap.bestChoices()
        hintState = hintState.copy(
            ui = if (best.isNotEmpty()) TableHintState.uiFor(best) else hintState.ui,
            mcArms = snap.arms,
        )
    }

    private fun applyOmniscientSnapshotIfChanged() {
        val snap = omniscientSearch.snapshot() ?: return
        if (snap.revision == lastAppliedOmniscientRev) return
        lastAppliedOmniscientRev = snap.revision
        val best = snap.bestChoices()
        hintState = hintState.copy(
            ui = if (best.isNotEmpty()) TableHintState.uiFor(best) else hintState.ui,
            omniscientArms = snap.arms,
            omniscientEvalsPerSec = if (snap.arms.isEmpty()) 0f else snap.evalsPerSec,
        )
    }

    /**
     * Advance active hint search (Standard bot MC or Omniscient SP-MCTS).
     *
     * Both search modes stay idle until the player presses HINT / H on the turn.
     * Once started, Omniscient pulls fresh 1 Hz snapshots whenever the worker
     * publishes one and stops cleanly as soon as the turn is no longer interactive.
     * Strong is a one-shot rank and has nothing to advance.
     */
    fun tickMcHintUi(deltaSec: Float, liveHand: LiveHand) {
        val hintMode = session.gameConfig.hintMode
        val state = liveHand.state
        val interactive = state != null && liveHand.active &&
            TableViewState.fromGameState(state, liveHand.humanSeat).isHumanInteractiveTurn

        if (studyMode != hintMode || (decisionRevision >= 0 && decisionRevision != board.revision)) {
            stopMcHintSearch()
            if (studyMode != hintMode) study = StudyState()
            studyMode = hintMode
        }
        if (interactive && hintMode != HintMode.NONE && hintMode != HintMode.OMNISCIENT &&
            decisionRevision != board.revision
        ) prepareStudy(liveHand, state, hintMode)

        if (hintMode == HintMode.NONE || !interactive) {
            if (mcHintSearch.isRunning || omniscientSearch.isRunning ||
                omniscientTurnStarted || neuralHintRequest != null || !hintState.isEmpty
            ) {
                stopMcHintSearch()
            }
            return
        }

        if (hintMode == HintMode.OMNISCIENT) {
            if (!omniscientTurnStarted) return
            omniscientSearch.setHoveredChoice(table.hoveredChoiceForHint())
            // On Web/WasmGC (no preemptive threads), advance a short per-frame slice
            // and keep scheduling frames while the search has work remaining.
            if (omniscientSearch.stepFrameSlice()) {
                requestFrame()
            }
            applyOmniscientSnapshotIfChanged()
            return
        }

        // Standard bot mode: MC runs only after HINT is pressed.
        if (!mcHintSearch.isRunning) return
        mcHintUiRefreshSec += deltaSec
        if (mcHintUiRefreshSec >= MC_HINT_UI_REFRESH_SEC) {
            mcHintUiRefreshSec = 0f
            applyMcHintSnapshotToTable()
        }
    }
}
