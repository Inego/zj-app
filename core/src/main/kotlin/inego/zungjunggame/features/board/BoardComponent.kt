package inego.zungjunggame.features.board

import inego.zungjunggame.engine.NUM_TILE_TYPES
import inego.zungjunggame.persist.UiPreferences
import inego.zungjunggame.platform.SafeArea
import inego.zungjunggame.render.assets.WhitePixel
import inego.zungjunggame.render.table.FeltChrome
import inego.zungjunggame.render.table.HandHit
import inego.zungjunggame.render.table.PlayTableView
import inego.zungjunggame.render.table.TableLayout
import inego.zungjunggame.render.table.TableStatusInputs
import inego.zungjunggame.render.table.TableViewport
import inego.zungjunggame.render.ui.CloseButton
import inego.zungjunggame.render.ui.ParkRelease
import inego.zungjunggame.runtime.appModel
import inego.zungjunggame.tutorial.slide.layout.SlideChromeLayout
import inego.zungjunggame.session.hosts.ConnectionStatus
import inego.zungjunggame.session.snapshots.SessionSnapshot
import inego.zungjunggame.session.table.TableViewState
import inego.zungjunggame.state.StateSlot
import inego.zungjunggame.ui.Canvas
import inego.zungjunggame.ui.Component
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.ComponentId
import inego.zungjunggame.ui.Constraints
import inego.zungjunggame.ui.Frame
import inego.zungjunggame.ui.GestureBridge
import inego.zungjunggame.ui.GestureSurface
import inego.zungjunggame.ui.HitRegions
import inego.zungjunggame.ui.Layout
import inego.zungjunggame.ui.Rect
import inego.zungjunggame.ui.stack.Route
import inego.zungjunggame.ui.stack.SessionKind

/** One interactive board target: its world [rect], the [action] it raises, and overlap [rank]. */
data class BoardRegion(val rect: Rect, val action: ComponentAction, val rank: Int)

/**
 * What one board layout produced: the interactive [regions] for the input
 * pipeline and the named [anchors] a layer above reads from the board's
 * `Layout.regions`.
 */
data class BoardMeasurement(
    val regions: List<BoardRegion>,
    val anchors: Map<String, Rect> = emptyMap(),
)

/**
 * Measures the board's interactive targets for a frame without painting.
 *
 * The table arrives as a provider so a fake measure can be injected in headless
 * tests without constructing a GL-backed [PlayTableView]; only the default
 * implementation invokes it.
 */
fun interface BoardMeasure {
    fun measure(
        table: () -> PlayTableView,
        view: BoardView,
        c: Constraints,
        /** The rectangle the table paints into, and its reserved bottom band. */
        area: SlideChromeLayout.BoardArea,
        /** Safe insets the table applies; zeros inside a provider's content space. */
        safeInsets: SafeArea.Insets,
    ): BoardMeasurement
}

/**
 * The pane a tutorial board lesson hands the live table, for a content space of
 * [width] × [height].
 *
 * A board lesson keeps one pane for the whole lesson — the coach's copy band and
 * Back / Next row cut it out of the shell's content space — and the table must
 * get it in the frame it draws, including the first frame of a lesson and every
 * frame of a live resize. The derivation is therefore a synchronous query on the
 * viewport, not a value read back from a previous frame.
 */
fun interface BoardPane {
    fun areaFor(width: Float, height: Float): SlideChromeLayout.BoardArea

    companion object {
        /** The whole content space and no bottom reserve. */
        val Plain: BoardPane = BoardPane { width, height ->
            SlideChromeLayout.BoardArea(width, height, 0f)
        }
    }
}

/**
 * Everything [BoardComponent.draw] needs from the host beyond the session
 * snapshot: whether the center turn-status line may paint, the online decision
 * timer slack/base, and the last rejected-action feedback string.
 */
data class BoardRenderInput(
    val showTurnStatus: Boolean = true,
    val decisionSlackMs: Long? = null,
    val decisionBaseMs: Long? = null,
    val statusFeedback: String? = null,
)

/**
 * Extra chrome the legacy board paint drew around the table: the menu version
 * stamp and the hand-status badge. A seam so the board component stays
 * host-agnostic while remaining the paint owner.
 */
fun interface BoardChrome {
    fun draw(
        canvas: Canvas,
        constraints: Constraints,
        session: SessionSnapshot,
        felt: FeltChrome?,
    )
}

/**
 * The Mahjong table as a screen component: wraps [PlayTableView] for pixels and
 * publishes its hit regions freshly for the input pipeline.
 *
 * Layout delegates to a [BoardMeasure]; painting delegates to
 * [PlayTableView.render] so the board's own layer is unchanged. Screen
 * decorations the legacy board paint drew on this layer arrive through [chrome].
 */
class BoardComponent(
    route: Route,
    private val table: () -> PlayTableView,
    /**
     * The display preferences that own the board chrome's player-arranged places.
     * Read-only here: the component hands the parks in when the board appears, and
     * a released drag is reported back through the effect.
     */
    private val preferences: StateSlot<UiPreferences>,
    private val measure: BoardMeasure = DefaultBoardMeasure,
    /** The tutorial board lesson's pane; [BoardPane.Plain] outside one. */
    private val pane: BoardPane = BoardPane.Plain,
    private val chrome: BoardChrome = BoardChrome { _, _, _, _ -> },
    /**
     * The park surface the gesture bridge forwards to. Defaults to the live
     * [PlayTableView] that owns the press/drag/release machine; a headless test
     * injects a fake so the conditional release is exercised without constructing
     * GL, for the same reason [measure] is a seam.
     */
    surface: () -> GestureSurface<ParkRelease> = { table() },
) : GestureBridge<ParkRelease>(
    surface = surface,
    actionFor = BoardActions::actionFor,
    consumeFor = ParkRelease::consumed,
), Component {
    override val id: ComponentId = ComponentId(route.key.value)

    /**
     * The top-right menu control on a local or online board; geometry comes from
     * [BoardMenuChrome]. A tutorial board lesson draws no button here — the
     * tutorial shell owns the context's menu control.
     */
    private val coinButton = CloseButton(CloseButton.Style.Coin)
    private val menuButton = CloseButton(CloseButton.Style.Menu)

    override fun motion(frame: Frame) {
        val view = boardView(frame.appModel())
        val area = tutorialBoardArea(frame)
        val snapshot = view.session
        val menuPresent = BoardMenuChrome.presentIn(snapshot.kind)
        val safe = boardSafeInsets(frame)
        val viewport = boardViewport(area, frame.constraints.worldHeight, safe, menuPresent)
        val tableView = if (snapshot.boardHosted) boardTableView(snapshot, view.inputs.revealedSeats) else null
        table().motion(tableView, viewport, view.inputs)
        // Only real motion asks for a present. This used to read
        // `tableView != null || table().needsFrames()`, which held the gate open for
        // the whole game: a seat is always active, and the active seat's label used
        // to pulse, so a hosted board never stopped requesting frames. That defeated
        // `setContinuousRendering(false)` for every hand — and the symptom was the
        // label visibly freezing mid-pulse whenever input stopped. The label is
        // static now, so `needsFrames()` is honest and a settled board costs nothing.
        //
        // The right-hand term still covers tile flights while this surface is covered
        // (a board under the tutorial coach, a menu): the clock belongs to the view,
        // not to whether this component is the one drawing it.
        if (table().needsFrames()) frame.keepPainting()
    }

    override fun layout(frame: Frame): Layout {
        val constraints = frame.constraints
        val view = boardView(frame.appModel())
        val area = tutorialBoardArea(frame)
        val measurement = measure.measure(
            table,
            view,
            constraints,
            area,
            boardSafeInsets(frame),
        )
        val hitRegions = HitRegions<ComponentAction>()
        for ((rect, action, rank) in measurement.regions.sortedBy { it.rank }) {
            hitRegions.add(rect, action, rank)
        }
        // Study cells, HINT and individual claim buttons can be dragged. The
        // claim row's *whole-row* grab area — the gaps between buttons that
        // `ClaimActionPanel.hitsParkChrome` already treats as the row — is not
        // published, so a press in a gap starts no park yet. Exposing it needs the
        // row rect carried out of the widget; left as its own change.
        val gestureRegions = measurement.regions
            .filter {
                it.rank == DefaultBoardMeasure.RANK_STUDY ||
                    it.rank == DefaultBoardMeasure.RANK_HINT ||
                    it.rank == DefaultBoardMeasure.RANK_CLAIM
            }
            .map { it.rect }
        // The playable rect this frame laid the table into. A layer above that is
        // composed into the same space (the hand-end card) reads it from here
        // instead of deriving a pane of its own.
        val paneRect = boardParkBounds(area, boardSafeInsets(frame))
        val regions = measurement.anchors + (BoardAnchors.PANE to paneRect)
        return Layout(
            hitRegions = hitRegions,
            panel = Rect(0f, 0f, constraints.worldWidth, constraints.worldHeight),
            gestureRegions = gestureRegions,
            regions = regions,
        )
    }

    /**
     * The area the live table may paint and measure into, and the band its bottom
     * edge keeps clear for the coach Back / Next row.
     *
     * **The table owns one pane for the whole tutorial board lesson.** Its
     * [pane] derives it from the campaign-wide copy band, which does not depend
     * on the beat on screen, so the board gets the right pane in the frame it
     * draws: the first frame of a lesson, a play beat where the coach is down,
     * and every frame of a live resize. One value feeds paint, motion and hit
     * measurement, so the pixels and the regions cannot disagree.
     *
     * A board with no board-overlay lesson (free play, online, a diagram-only
     * lesson) gets the whole content space and no reserve.
     */
    private fun tutorialBoardArea(frame: Frame): SlideChromeLayout.BoardArea {
        val c = frame.constraints
        if (c.worldWidth > 1f && c.worldHeight > 1f &&
            frame.appModel().tutorial.boardLesson
        ) {
            return pane.areaFor(c.worldWidth, c.worldHeight)
        }
        return BoardPane.Plain.areaFor(c.worldWidth, c.worldHeight)
    }

    // The HINT button / claim row park come from [GestureBridge]: the widget owns
    // the press/drag/release machine and `BoardActions.actionFor` maps the release
    // it resolved, so the movable block is no longer forwarded by hand here.

    override fun draw(frame: Frame, canvas: Canvas) {
        val c = frame.constraints
        val view = boardView(frame.appModel())
        val snapshot = view.session
        val menuPresent = BoardMenuChrome.presentIn(snapshot.kind)
        var drawnLayout: TableLayout? = null
        var menuRect: Rect? = null
        if (snapshot.boardHosted) {
            val tableView = boardTableView(snapshot, view.inputs.revealedSeats)
            if (tableView != null) {
                val area = tutorialBoardArea(frame)
                val safe = boardSafeInsets(frame)
                val viewport = boardViewport(area, c.worldHeight, safe, menuPresent)
                val board = table()
                val input = view.renderInput
                // The player's remembered HINT / claim-row places live in
                // `ui.prefs`; the board hands them in before painting so the
                // pixels and the next frame's hit regions agree. A live park
                // gesture keeps its own place until the release reports it.
                val prefs = preferences.requireValue()
                board.restoreParkedChrome(
                    prefs.hintParkX,
                    prefs.hintParkY,
                    prefs.claimParkX,
                    prefs.claimParkY,
                    prefs.studyParkX,
                    prefs.studyParkY,
                )
                drawnLayout = board.render(
                    batch = canvas.batch,
                    view = tableView,
                    viewport = viewport,
                    inputs = view.inputs,
                    status = TableStatusInputs(
                        showTurnStatus = input.showTurnStatus,
                        decisionTimeLeftMs = snapshot.table?.decisionTimeLeftMs,
                        decisionSlackMs = input.decisionSlackMs,
                        decisionBaseMs = input.decisionBaseMs,
                        decisionPreparing = snapshot.table?.decisionPreparing ?: false,
                        connectionStatus = snapshot.table?.connectionStatus ?: ConnectionStatus.Local,
                        statusFeedback = input.statusFeedback,
                        shutdownPhase = snapshot.table?.shutdownPhase,
                        shutdownRemainingMs = snapshot.table?.shutdownRemainingMs,
                        shutdownMessage = snapshot.table?.shutdownMessage,
                    ),
                    pointerWorldX = c.pointerX,
                    pointerWorldY = c.pointerY,
                )
                // Board chrome, not a route: the same rect the measure pass
                // publishes, painted after the table so parked HINT / claim chrome
                // cannot cover it. The HUD in [chrome] keeps its text left of it.
                if (menuPresent && drawnLayout != null) menuRect = viewport.topRightChrome?.let(BoardMenuChrome::menu)
            }
        }
        chrome.draw(canvas, c, snapshot, drawnLayout?.feltChrome())
        menuRect?.let { rect ->
            val coin = BoardMenuChrome.coin(rect)
            coinButton.layoutAt(coin.left, coin.bottom, coin.width)
            coinButton.render(canvas.batch, WhitePixel.get(), c.pointerX, c.pointerY)
            menuButton.layoutAt(rect.left, rect.bottom, rect.width)
            menuButton.render(
                batch = canvas.batch,
                whitePixel = WhitePixel.get(),
                pointerWorldX = c.pointerX,
                pointerWorldY = c.pointerY,
            )
        }
        drawnLayout?.let { layout ->
            table().renderHoverOverlays(
                batch = canvas.batch,
                layout = layout,
                inputs = view.inputs,
                pointerWorldX = c.pointerX,
                pointerWorldY = c.pointerY,
            )
        }
    }
}

/**
 * Safe insets for a board: the window [SafeArea] in world space, or zeros when
 * the board is laid out inside a provider's space (the tutorial shell's content
 * zone). That zone already sits inside the cutout, so applying the window
 * insets again would double the top rim and leave a blank band above the
 * opposite seat. Zeroing them makes a hosted board occupy the same edges as a
 * full-screen Local / Online board.
 */
private fun boardSafeInsets(frame: Frame): SafeArea.Insets =
    if (frame.space != null) SafeArea.Insets() else SafeArea.current()

/**
 * Playable game board rect in table coordinates, flush to its edges with no
 * outer margin: inside [safe] on a full-screen board, or inside the embedded
 * tutorial pane above [SlideChromeLayout.BoardArea.bottomReserve] (where [safe]
 * is already zeros because the tutorial shell excludes window cutouts).
 */
internal fun boardParkBounds(
    area: SlideChromeLayout.BoardArea,
    safe: SafeArea.Insets,
): Rect {
    val left = safe.left.coerceAtLeast(0f)
    val bottom = maxOf(area.bottomReserve, safe.bottom).coerceAtLeast(0f)
    val right = (area.width - safe.right).coerceAtMost(area.width)
    val top = (area.height - safe.top).coerceAtMost(area.height)
    return Rect(
        left = left,
        bottom = bottom,
        width = (right - left).coerceAtLeast(1f),
        height = (top - bottom).coerceAtLeast(1f),
    )
}

/** The table view a board frame paints and measures from, or null when none is hosted. */
internal fun boardTableView(snapshot: SessionSnapshot, revealedSeats: Set<Int>): TableViewState? =
    if (snapshot.kind == SessionKind.Online) {
        snapshot.table?.tableView
    } else {
        snapshot.table?.tableView
            ?: snapshot.hand?.state?.let {
                TableViewState.fromGameState(it, snapshot.hand.humanSeat, revealedSeats)
            }
    }

/**
 * True when the table's pane reaches the top of this layer's space, where the
 * context's top-right menu floats — the board's own in free play / online, the
 * shell's in a tutorial lesson. A coach hands the table a pane below its copy
 * band, so the corner is out of the table's reach and needs no reserve.
 */
private fun menuOverlapsTable(area: SlideChromeLayout.BoardArea, spaceHeight: Float): Boolean =
    area.height >= spaceHeight - 0.5f

/**
 * The square a menu floats over the table in, or null where none does.
 *
 * The board's own menu (free play, online) takes the window's top-right corner,
 * clear of what actually occupies that corner ([BoardMenuChrome.windowRect]). A
 * tutorial shell paints the context's menu on its safe-inset panel instead, and
 * the table reserves through the same square either way, so the seat column
 * moves aside for whichever owner painted it. In a tutorial [safe] is zeros — the
 * board's space already sits inside the shell's cut — and the shell's square is
 * then placed from the panel's own edges.
 */
private fun boardMenuSquare(
    area: SlideChromeLayout.BoardArea,
    spaceHeight: Float,
    safe: SafeArea.Insets,
    menuPresent: Boolean,
): Rect? = when {
    menuPresent -> BoardMenuChrome.windowRect(area.width, area.height)
    menuOverlapsTable(area, spaceHeight) ->
        BoardMenuChrome.panelRect(area.width, area.height, safe)
    else -> null
}

/**
 * Builds the immutable [TableViewport] for one board frame so motion, hit
 * measurement, and paint all read the same geometry inputs without mutating
 * fields on [PlayTableView].
 */
internal fun boardViewport(
    area: SlideChromeLayout.BoardArea,
    spaceHeight: Float,
    safe: SafeArea.Insets,
    menuPresent: Boolean,
): TableViewport {
    val menu = boardMenuSquare(area, spaceHeight, safe, menuPresent)
    return TableViewport(
        width = area.width,
        height = area.height,
        safeInsets = BoardMenuChrome.tableInsets(area.width, area.height, safe, menu),
        bottomReservePx = area.bottomReserve,
        topRightChrome = menu?.let(BoardMenuChrome::reservation),
        topHud = menuPresent,
        parkBounds = boardParkBounds(area, safe),
    )
}

/** A hand tile's world box as a layout anchor. */
private fun HandHit.toAnchorRect(): Rect =
    Rect(worldX - w * 0.5f, worldY - h * 0.5f, w, h)

/**
 * Default [BoardMeasure]: recomputes every board region from the current view and
 * constraints through [PlayTableView.refreshHits]. The score-breakdown
 * collapse/pattern controls live in a separate overlay and are never produced here.
 */
object DefaultBoardMeasure : BoardMeasure {
    /** Above every movable control: the menu must win an overlap on a tap. */
    const val RANK_STUDY = -1
    const val RANK_MENU = 0
    const val RANK_HINT = 1
    const val RANK_CLAIM = 2
    const val RANK_HAND = 3

    /** Target ids whose anchor the board resolves by name, not by tile type. */
    private val SPECIAL_TARGETS = listOf("river.last", "wall.live")

    override fun measure(
        table: () -> PlayTableView,
        view: BoardView,
        c: Constraints,
        area: SlideChromeLayout.BoardArea,
        safeInsets: SafeArea.Insets,
    ): BoardMeasurement {
        val session = view.session
        if (!session.boardHosted) return BoardMeasurement(emptyList())
        val menuPresent = BoardMenuChrome.presentIn(session.kind)
        val board = table()
        val viewport = boardViewport(area, c.worldHeight, safeInsets, menuPresent)
        val menu = viewport.topRightChrome?.let(BoardMenuChrome::menu)
        val tableView = boardTableView(session, view.inputs.revealedSeats)
        val boxes = board.refreshHits(
            tableView,
            viewport,
            c.pointerX,
            c.pointerY,
            view.inputs,
        )

        val regions = ArrayList<BoardRegion>()
        // Present exactly when the table paints: the board draws its menu only
        // alongside a hosted table view and only on the board contexts that own
        // one, so the region and the pixels agree.
        if (menuPresent && tableView != null && menu != null) {
            regions += BoardRegion(BoardMenuChrome.coin(menu), ComponentAction("patternScores.open"), RANK_MENU)
            regions += BoardRegion(
                rect = menu,
                action = ComponentAction(BoardActions.MENU),
                rank = RANK_MENU,
            )
        }
        val (interactiveStudy, passiveStudy) = boxes.study.partition { it.pageId != null }
        for (cell in interactiveStudy + passiveStudy) {
            val action = if (cell.pageId != null) {
                ComponentAction(BoardActions.PATTERN_INFO, mapOf(BoardActions.KEY_PAGE_ID to cell.pageId))
            } else {
                ComponentAction("board.noop")
            }
            regions += BoardRegion(cell.rect, action, RANK_STUDY)
        }
        boxes.hint?.let { hit ->
            regions += BoardRegion(
                rect = Rect(hit.cx - hit.w / 2f, hit.cy - hit.h / 2f, hit.w, hit.h),
                action = ComponentAction(BoardActions.HINT),
                rank = RANK_HINT,
            )
        }
        for ((choice, cx, cy, w, h) in boxes.claim) {
            regions += BoardRegion(
                rect = Rect(cx - w / 2f, cy - h / 2f, w, h),
                action = ComponentAction(
                    BoardActions.CLAIM,
                    mapOf(BoardActions.KEY_CHOICE to choice),
                ),
                rank = RANK_CLAIM,
            )
        }
        for ((worldX, worldY, w, h, tileType, isDrawnSlot, visualId) in boxes.hand) {
            regions += BoardRegion(
                rect = Rect(worldX - w / 2f, worldY - h / 2f, w, h),
                action = ComponentAction(
                    BoardActions.DISCARD,
                    mapOf(
                        BoardActions.KEY_TILE_TYPE to tileType,
                        BoardActions.KEY_VISUAL_ID to visualId,
                        BoardActions.KEY_IS_DRAWN to isDrawnSlot,
                    ),
                ),
                rank = RANK_HAND,
            )
        }

        val anchors = LinkedHashMap<String, Rect>()
        if (board.hoveredHandIndex >= 0) {
            boxes.hand.getOrNull(board.hoveredHandIndex)?.let {
                anchors[BoardAnchors.HAND_HOVER] = it.toAnchorRect()
            }
        }
        board.highlightedHandAnchor()?.let {
            anchors[BoardAnchors.HAND_PROMPT] = it.toAnchorRect()
        }
        for (targetId in SPECIAL_TARGETS) {
            board.anchorForTarget(targetId, view.inputs.humanSeat)?.let {
                anchors[BoardAnchors.target(targetId)] = it.toAnchorRect()
            }
        }
        for (type in 0 until NUM_TILE_TYPES) {
            val targetId = "tile.$type"
            board.anchorForTarget(targetId, view.inputs.humanSeat)?.let {
                anchors[BoardAnchors.target(targetId)] = it.toAnchorRect()
            }
        }
        if (tableView != null && (tableView.isHumanClaimTurn || tableView.isHumanActOnHandPanel)) {
            board.claimRowLayout(tableView, viewport)?.let { row ->
                for ((choice, cx, cy, w, h) in row.buttons) {
                    val rect = Rect(cx - w / 2f, cy - h / 2f, w, h)
                    anchors[BoardAnchors.claim(choice.kind, choice.payload)] = rect
                    anchors.putIfAbsent(BoardAnchors.claimAny(choice.kind), rect)
                }
            }
        }
        return BoardMeasurement(regions, anchors)
    }
}
