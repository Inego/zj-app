package inego.zungjunggame.render.table

import com.badlogic.gdx.graphics.g2d.GlyphLayout
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import inego.zungjunggame.engine.ChoiceList
import inego.zungjunggame.engine.NUM_PLAYERS
import inego.zungjunggame.render.claim.ClaimActionPanel
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.hint.HintButtonOverlay
import inego.zungjunggame.render.hint.HintUi
import inego.zungjunggame.render.hint.OmniscientHintLabels
import inego.zungjunggame.render.hint.TableHintOverlays
import inego.zungjunggame.render.hint.TableHintState
import inego.zungjunggame.render.seats.SeatLabelDrawer
import inego.zungjunggame.render.seats.SeatSide
import inego.zungjunggame.render.tiles.TileDrawer
import inego.zungjunggame.render.tiles.TileFocusGlow
import inego.zungjunggame.render.tiles.VisualTile
import inego.zungjunggame.session.table.TableViewState
import kotlin.math.hypot
import kotlin.math.max

/**
 * Stateless table render pass: active-seat felt emphasis, board tiles + wall
 * marker + connector curves, seat labels, claim panel, hint hand labels,
 * patternless notice, HINT button, and turn status banner.
 *
 * Holds no mutable state; GL resources and scene collaborators are owned by
 * [PlayTableView].
 */
internal class TableRenderer(
    private val drawer: TileDrawer,
    private val glyphLayout: GlyphLayout,
    private val activeSeatTriangle: ActiveSeatTriangle,
    private val winCurveDrawer: ConnectorCurveDrawer,
    private val seatLabels: SeatLabelDrawer,
    private val claimPanel: ClaimActionPanel,
    private val hintButton: HintButtonOverlay,
    private val sceneMotion: TableSceneMotion,
    private val pointerState: TablePointerState,
    private val anchors: TableAnchors,
) {
    private val font get() = Fonts.body

    fun render(
        batch: SpriteBatch,
        view: TableViewState,
        frame: TableFrameLayout,
        inputs: TableRenderInputs,
        status: TableStatusInputs,
        pointerWorldX: Float,
        pointerWorldY: Float,
        live: Boolean,
        highlightLiveWall: Boolean,
        readyDiscardTypes: Set<Int>,
        tileAspect: Float,
        hoverLiftFraction: Float,
        hoverScale: Float,
    ) {
        val hints = if (inputs.hintsEnabled && live) inputs.hints else TableHintState.Empty
        val layout = frame.layout
        val seats = frame.seats
        val screenW = layout.screenW
        val screenH = layout.screenH
        val hoverBoard = live && !hintButton.study.blocksHover(pointerWorldX, pointerWorldY)
        val hoverX = if (hoverBoard) pointerWorldX else Float.NaN
        val hoverY = if (hoverBoard) pointerWorldY else Float.NaN
        val humanDiscarding = view.isHumanDiscardTurn
        val humanClaiming = view.isHumanClaimTurn
        val humanActPanel = view.isHumanActOnHandPanel
        val wallCx = screenW * 0.5f
        val wallCy = layout.feltCenterY

        drawActiveSeatFelt(batch, view, layout, seats, wallCx, wallCy)

        val showClaimPanel = humanClaiming && sceneMotion.claimPanelLatched
        val humanChoices: ChoiceList? =
            if (showClaimPanel || humanActPanel) view.myChoices else null

        val recChoices = hints.highlightedChoices()
        val recDiscardTypes = hints.recommendedDiscardTypes()

        val isWinOnDiscard = view.winnerSeat in 0 until NUM_PLAYERS &&
            view.winSource in 0 until NUM_PLAYERS &&
            view.winnerSeat != view.winSource &&
            view.handScore > 0

        val hasWinCurve = isWinOnDiscard &&
            !seats.pendingDiscardX.isNaN() &&
            !seats.pendingDiscardY.isNaN() &&
            !seats.winnerHandAnchorX.isNaN() &&
            !seats.winnerHandAnchorY.isNaN() &&
            !sceneMotion.isAnimating()

        val panelTileH = layout.handH * 0.72f
        val anchorY = layout.humanRowTopY + layout.rowGap + panelTileH * 1.15f
        val hasClaimCurve = showClaimPanel &&
            !seats.pendingDiscardX.isNaN() &&
            !seats.pendingDiscardY.isNaN() &&
            !sceneMotion.isAnimating() &&
            humanChoices != null &&
            humanChoices.size > 0

        val hasDiscardCurve = hasWinCurve || hasClaimCurve
        val isDiscardTile: (VisualTile) -> Boolean = { v ->
            v.focusGlow == TileFocusGlow.Soft || v.focusGlow == TileFocusGlow.WinDiscard
        }
        val isNonDiscardTile: (VisualTile) -> Boolean = { v -> !isDiscardTile(v) }

        // Pass 1: Settled hands → residual wall FX → marker → in-flight draws → outlines.
        // When a connector curve is active, defer the pending discarded tile to Pass 3 so
        // the curve sits above every other tile but underneath the discarded tile itself.
        drawBoardPass(
            batch = batch,
            view = view,
            layout = layout,
            wallCx = wallCx,
            wallCy = wallCy,
            highlightLiveWall = highlightLiveWall,
            recDiscardTypes = recDiscardTypes,
            readyDiscardTypes = readyDiscardTypes,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
            filter = if (hasDiscardCurve) isNonDiscardTile else null,
        )

        if (hasDiscardCurve) {
            // Pass 2: Connector curve OVER all other tiles.
            drawConnectorCurve(
                batch = batch,
                view = view,
                layout = layout,
                seats = seats,
                hasWinCurve = hasWinCurve,
                panelTileH = panelTileH,
                anchorY = anchorY,
            )
            // Pass 3: Pending discarded tile ON TOP OF the curve.
            drawBoardLayers(
                batch = batch,
                recommendedTileTypes = recDiscardTypes,
                readyDiscardTypes = readyDiscardTypes,
                hoverLiftFraction = hoverLiftFraction,
                hoverScale = hoverScale,
                drawSettled = true,
                drawFlying = true,
                drawTiles = true,
                drawOutlines = true,
                filter = isDiscardTile,
            )
        }

        drawSeatLabels(batch, view, layout, seats, inputs)

        val optionGrades = if (inputs.hintsEnabled && live && hints.study != null && view.isHumanInteractiveTurn) {
            inego.zungjunggame.render.hint.StudyOverlay.optionGrades(hints)
        } else {
            emptyMap()
        }
        val parkArea = layout.parkBounds
        if (humanChoices != null) {
            claimPanel.render(
                batch = batch,
                view = view,
                choices = humanChoices,
                screenW = screenW,
                screenH = screenH,
                anchorY = anchorY,
                tileH = panelTileH,
                tileAspect = tileAspect,
                pointerWorldX = hoverX,
                pointerWorldY = hoverY,
                recommended = recChoices,
                optionGrades = optionGrades,
                mcHintArms = hints.mcArms,
                omniscientHintArms = hints.omniscientArms,
                discardedTileX = Float.NaN,
                discardedTileY = Float.NaN,
                interactive = live,
                decisionTimeLeftMs = status.decisionTimeLeftMs,
                decisionSlackMs = status.decisionSlackMs,
                decisionBaseMs = status.decisionBaseMs,
                preparing = status.decisionPreparing,
                bounds = parkArea,
            )
        } else {
            claimPanel.clear()
        }

        val handHits = pointerState.handHits
        if (hints.hasArms) {
            TableHintOverlays.drawHandLabels(
                batch = batch,
                hints = hints,
                handHits = handHits,
                glyphLayout = glyphLayout,
                pressedVisualId = pointerState.pressedVisualId,
                hoveredVisualId = pointerState.hoveredVisualId,
                recommendedDiscardTypes = recDiscardTypes,
                hoverLiftFraction = hoverLiftFraction,
                hoverScale = hoverScale,
            )
        }

        if (PatternlessNotice.isApplicable(view, inputs.allowChickenHands) && live) {
            val handCenterX = if (handHits.isNotEmpty()) {
                (handHits.minOf { it.worldX - it.w * 0.5f } + handHits.maxOf { it.worldX + it.w * 0.5f }) * 0.5f
            } else {
                screenW * 0.5f
            }
            val rowCenterY = if (seats.humanRowCenterY.isNaN()) {
                layout.humanEdgeInsetBottom
            } else {
                seats.humanRowCenterY
            }
            val handTop = if (seats.humanRowCenterY.isNaN()) {
                layout.humanRowTopY
            } else {
                rowCenterY + layout.humanMetrics.handTileH * 0.5f
            }
            val gap = if (hints.hasArms) Fonts.px(26f) else Fonts.px(10f)
            PatternlessNotice.draw(
                batch = batch,
                font = font,
                handCenterX = handCenterX,
                bottomY = handTop + gap,
                screenW = screenW,
                scale = layout.chromeScale,
            )
        }

        if (inputs.hintsEnabled && live && view.isHumanInteractiveTurn && hints.study?.inspecting != true) {
            hintButton.render(
                batch = batch,
                rowRightX = seats.humanRightmostTileX,
                rowCenterY = seats.humanRowCenterY,
                handH = layout.humanMetrics.handTileH,
                screenW = screenW,
                screenH = screenH,
                edgeInsetBottom = layout.humanEdgeInsetBottom,
                pointerWorldX = hoverX,
                pointerWorldY = hoverY,
                mode = when (hints.ui) {
                    HintUi.Off -> HintButtonOverlay.Mode.Idle
                    is HintUi.Active -> HintButtonOverlay.Mode.Active
                    is HintUi.Exhausted -> HintButtonOverlay.Mode.Exhausted
                },
                metricText = if (hints.omniscientArms.isNotEmpty()) {
                    OmniscientHintLabels.formatEvalsPerSec(hints.omniscientEvalsPerSec)
                } else {
                    null
                },
                bounds = parkArea,
            )
        } else {
            hintButton.clear()
        }

        if (status.showTurnStatus) {
            TurnStatusBanner.draw(
                batch = batch,
                font = font,
                view = view,
                screenW = screenW,
                humanSeat = inputs.humanSeat,
                humanDiscarding = humanDiscarding,
                humanClaiming = showClaimPanel,
                wallCountTopY = sceneMotion.liveWallMarker.countTopY(wallCy, layout.handH, layout.chromeScale),
                feltTopY = screenH - layout.edgeInsetOpposite - layout.handH,
                labelScale = layout.chromeScale,
                decisionTimeLeftMs = status.decisionTimeLeftMs,
                decisionSlackMs = status.decisionSlackMs,
                decisionBaseMs = status.decisionBaseMs,
                decisionPreparing = status.decisionPreparing,
                connectionStatus = status.connectionStatus,
                feedback = status.statusFeedback,
                shutdownPhase = status.shutdownPhase,
                shutdownRemainingMs = status.shutdownRemainingMs,
                shutdownMessage = status.shutdownMessage,
            )
        }
        if (inputs.hintsEnabled && live && hints.study != null && view.isHumanInteractiveTurn) {
            val hover = claimPanel.hoveredChoice() ?: pointerState.hoveredHand?.let {
                inego.zungjunggame.engine.Choice.discard(it.tileType)
            }
            val hintHit = if (hints.study.inspecting) null else hintButton.hitBox(
                rowRightX = seats.humanRightmostTileX,
                rowCenterY = seats.humanRowCenterY,
                handH = layout.humanMetrics.handTileH,
                screenW = screenW,
                screenH = screenH,
                edgeInsetBottom = layout.humanEdgeInsetBottom,
                bounds = parkArea,
            )
            val cells = hintButton.study.layout(
                hints, layout, hover, painting = true, hintHit = hintHit,
                pointerX = pointerWorldX, pointerY = pointerWorldY,
            )
            if (optionGrades.isNotEmpty() && !hints.hasArms) {
                hintButton.drawOptionBars(
                    batch = batch,
                    grades = optionGrades,
                    hits = handHits,
                    pressedVisualId = pointerState.pressedVisualId,
                    hoveredVisualId = pointerState.hoveredVisualId,
                    recommendedDiscardTypes = recDiscardTypes,
                    hoverLiftFraction = hoverLiftFraction,
                    hoverScale = hoverScale,
                )
            }
            if (hints.study.threats || hints.study.patterns) TableHintOverlays.drawThreats(batch, hints, handHits)
            hintButton.drawStudy(batch, drawer, cells, pointerWorldX, pointerWorldY)
        } else {
            hintButton.study.clear()
        }
    }

    private fun drawActiveSeatFelt(
        batch: SpriteBatch,
        view: TableViewState,
        layout: TableLayout,
        seats: SeatSlots,
        wallCx: Float,
        wallCy: Float,
    ) {
        val activeSide = SeatSide.forRelativeSeat(view.activeSeat - view.mySeat)
        seats.seatBounds[view.activeSeat]?.let { activeBounds ->
            val panel = ActiveSeatFelt.band(
                activeSide,
                layout.screenW,
                layout.screenH,
                activeBounds,
                layout.safeInsets,
            )
            if (panel != null) {
                activeSeatTriangle.draw(
                    batch,
                    sceneMotion.activeSeatSweep.sample(
                        activeSide,
                        panel,
                        wallCx,
                        wallCy,
                        sceneMotion.moveDurationSec,
                    ),
                    wallCx,
                    wallCy,
                )
            }
        }
    }

    private fun drawBoardPass(
        batch: SpriteBatch,
        view: TableViewState,
        layout: TableLayout,
        wallCx: Float,
        wallCy: Float,
        highlightLiveWall: Boolean,
        recDiscardTypes: Set<Int>,
        readyDiscardTypes: Set<Int>,
        hoverLiftFraction: Float,
        hoverScale: Float,
        filter: ((VisualTile) -> Boolean)?,
    ) {
        drawBoardLayers(
            batch = batch,
            recommendedTileTypes = recDiscardTypes,
            readyDiscardTypes = readyDiscardTypes,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
            drawOutlines = false,
            filter = filter,
        )
        sceneMotion.handoffFx.draw(batch, drawer)
        anchors.recordLiveWall(
            cx = wallCx,
            cy = wallCy,
            w = layout.handW * LiveWallMarker.TILE_SCALE,
            h = layout.handH * LiveWallMarker.TILE_SCALE,
        )
        sceneMotion.liveWallMarker.render(
            batch,
            view.liveWallSize,
            wallCx,
            wallCy,
            layout.handW,
            layout.handH,
            alpha = sceneMotion.handoffFx.markerAlpha,
            highlight = highlightLiveWall && sceneMotion.handoffFx.markerAlpha > 0.4f,
            labelScale = layout.chromeScale,
        )
        drawBoardLayers(
            batch = batch,
            recommendedTileTypes = recDiscardTypes,
            readyDiscardTypes = readyDiscardTypes,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
            drawSettled = false,
            drawFlying = true,
            drawOutlines = false,
            filter = filter,
        )
        drawBoardLayers(
            batch = batch,
            recommendedTileTypes = recDiscardTypes,
            readyDiscardTypes = readyDiscardTypes,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
            drawSettled = true,
            drawFlying = true,
            drawTiles = false,
            drawOutlines = true,
            filter = filter,
        )
    }

    private fun drawConnectorCurve(
        batch: SpriteBatch,
        view: TableViewState,
        layout: TableLayout,
        seats: SeatSlots,
        hasWinCurve: Boolean,
        panelTileH: Float,
        anchorY: Float,
    ) {
        if (hasWinCurve) {
            val winTileH = layout.handH * 0.72f
            val winStyle = ConnectorCurveDrawer.CurveStyle.forWinOnDiscard(
                winnerSeat = view.winnerSeat,
                winSource = view.winSource,
                playerSeat = view.mySeat,
            )
            winCurveDrawer.drawArc(
                batch = batch,
                x0 = seats.pendingDiscardX,
                y0 = seats.pendingDiscardY,
                x1 = seats.winnerHandAnchorX,
                y1 = seats.winnerHandAnchorY,
                centerRefX = layout.screenW * 0.5f,
                centerRefY = layout.feltCenterY,
                style = winStyle,
                overrideThickness = max(2.5f, winTileH * 0.08f),
            )
        } else {
            val startX = layout.screenW * 0.5f + claimPanel.parkX
            val startY = anchorY + claimPanel.parkY
            val chordLen = hypot(seats.pendingDiscardX - startX, seats.pendingDiscardY - startY)
            winCurveDrawer.drawArc(
                batch = batch,
                x0 = startX,
                y0 = startY,
                x1 = seats.pendingDiscardX,
                y1 = seats.pendingDiscardY,
                centerRefX = layout.screenW * 0.5f,
                centerRefY = anchorY + chordLen * 0.5f,
                style = ConnectorCurveDrawer.CurveStyle.CLAIM_DISCARD,
                overrideThickness = max(2f, panelTileH * 0.07f),
            )
        }
    }

    private fun drawSeatLabels(
        batch: SpriteBatch,
        view: TableViewState,
        layout: TableLayout,
        seats: SeatSlots,
        inputs: TableRenderInputs,
    ) {
        val safe = layout.safeInsets
        for ((seat, side, alongCenter) in seats.metas) {
            val seatView = view.seats[seat]
            val safeInset = when (side) {
                SeatSide.Left -> safe.left
                SeatSide.Right -> safe.right
                SeatSide.Opposite -> layout.oppositeGutterTop
                SeatSide.Bottom -> safe.bottom
            }
            seatLabels.draw(
                batch = batch,
                windTile = seatView.seatWindTile,
                active = seat == view.activeSeat,
                seat = seat,
                side = side,
                screenW = layout.screenW,
                screenH = layout.screenH,
                edgeInset = layout.edgeInsetFor(side),
                alongCenter = alongCenter,
                handH = if (side == SeatSide.Bottom) layout.humanMetrics.handTileH else layout.handH,
                tileGap = layout.tileGap,
                seatScores = inputs.seatScores,
                humanSeat = inputs.humanSeat,
                safeInset = safeInset,
                bottomReserve = layout.bottomLabelReserve,
                aboveRow = if (side == SeatSide.Bottom && layout.humanLabelAbove) {
                    val rightX = seats.humanRightmostTileX.takeUnless { it.isNaN() }
                        ?: layout.humanLabelRightX
                    SeatLabelDrawer.AboveRow(
                        rightX = rightX,
                        rowEdgeY = layout.humanRowTopY,
                        maxWidth = layout.humanLabelWidthBudget,
                    )
                } else {
                    null
                },
                seatRating = inputs.seatRatings.getOrNull(seat),
            )
        }
    }

    private fun drawBoardLayers(
        batch: SpriteBatch,
        recommendedTileTypes: Set<Int>,
        readyDiscardTypes: Set<Int>,
        hoverLiftFraction: Float,
        hoverScale: Float,
        drawSettled: Boolean = true,
        drawFlying: Boolean = false,
        drawTiles: Boolean = true,
        drawOutlines: Boolean = true,
        filter: ((VisualTile) -> Boolean)? = null,
    ) {
        sceneMotion.board.draw(
            batch = batch,
            drawer = drawer,
            hoveredVisualId = pointerState.hoveredVisualId,
            recommendedTileTypes = recommendedTileTypes,
            readyDiscardTypes = readyDiscardTypes,
            hoverLiftFraction = hoverLiftFraction,
            hoverScale = hoverScale,
            pressedVisualId = pointerState.pressedVisualId,
            drawSettled = drawSettled,
            drawFlying = drawFlying,
            drawTiles = drawTiles,
            drawOutlines = drawOutlines,
            filter = filter,
        )
    }
}
