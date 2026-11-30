package inego.zungjunggame.render.table

import com.badlogic.gdx.Application
import com.badlogic.gdx.Gdx
import inego.zungjunggame.platform.SafeArea
import inego.zungjunggame.render.fonts.Fonts
import inego.zungjunggame.render.seats.PlayerAreaLayout
import inego.zungjunggame.render.seats.SeatLabelDrawer
import inego.zungjunggame.render.seats.SeatSide
import inego.zungjunggame.render.ui.OverlayViewport
import inego.zungjunggame.ui.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Immutable per-frame viewport inputs for computing a [TableLayout].
 *
 * Carried into motion, hit measurement, and paint as a value instead of living
 * as mutable fields on [PlayTableView].
 */
data class TableViewport(
    val width: Float,
    val height: Float,
    /**
     * Safe insets for this board's viewport. A full-screen board passes the
     * window insets (adjusted for any top-right menu band); an embedded tutorial
     * pane passes zeros so the cutout is not applied twice.
     */
    val safeInsets: SafeArea.Insets = SafeArea.Insets(),
    /**
     * Pixels the lesson keeps clear at the bottom of this viewport for the
     * tutorial Back / Next row. The hand is anchored to the bottom edge, so
     * without this the buttons paint over it. Zero outside that coach.
     */
    val bottomReservePx: Float = 0f,
    /**
     * The square a top-right control (the board menu) floats in, in this table's
     * coordinates, or null where nothing floats there.
     *
     * The Right seat's column yields to it **horizontally**. Its row runs the
     * full height of the short edge, past the corner the square occupies; if the
     * row ended above the square instead, the whole hand would fit-scale to the
     * shorter span (a waiting hand does not fit what is left of a landscape
     * edge). Moving the column in costs a few dp of felt, which a landscape pane
     * has. A square that sits in the gutter, or wholly left of the column, moves
     * nothing.
     */
    val topRightChrome: Rect? = null,
    /**
     * True when this board paints its top HUD line (the rule badge and the hand
     * counter) — free play and online, never a tutorial board. Only then does a
     * portrait layout reserve the HUD's band below the menu and move the
     * Opposite seat under it; the tutorial shell has a menu over the board but
     * no HUD, so reserving a line there would shrink the lesson for nothing.
     */
    val topHud: Boolean = false,
    /**
     * Playable board rect that parkable board chrome (claim row, HINT button) may
     * sit flush within, with no outer margin. Set by the host so an embedded
     * tutorial pane clamps cleanly above [bottomReservePx] and full-screen boards
     * use the safe area directly. Null falls back to [safeInsets] flush.
     */
    val parkBounds: Rect? = null,
) {
    val isValid: Boolean get() = width > 0f && height > 0f

    fun effectiveParkBounds(): Rect =
        parkBounds ?: OverlayViewport.available(
            screenW = width,
            screenH = height,
            safe = safeInsets,
            marginPx = 0f,
        )
}

/**
 * Tile proportion and spacing constants that parameterize [TableLayout].
 */
data class TableLayoutConfig(
    /** Aspect of source tiles (width / height). FluffyStuff Regular is 3:4. */
    val tileAspect: Float = 3f / 4f,
    /** Hand tile height as a fraction of the shorter screen side. */
    val handTileHeightFraction: Float = 0.085f,
    /** Discard tiles are slightly smaller than hand tiles. */
    val discardScale: Float = 0.78f,
    val tileGapFraction: Float = 0.08f,
    val meldGapFraction: Float = 0.35f,
    val rowGapFraction: Float = 0.14f,
    /** Preferred number of discards per river row (adjusted down if space is tight). */
    val preferredDiscardsPerRow: Int = 6,
)

/**
 * Platform and font metrics needed to compute [TableLayout].
 *
 * Passed explicitly so [TableLayout.compute] stays pure and GL-free; production
 * callers default to [live].
 */
class TableLayoutEnv(
    val isAndroid: Boolean,
    val dpToPx: (Float) -> Float,
    val labelLineHeight: Float,
    val tableLabelScale: (handH: Float, gutter: Float, tileGap: Float) -> Float,
) {
    companion object {
        fun live(): TableLayoutEnv {
            Fonts.ensureCreated()
            return TableLayoutEnv(
                isAndroid = Gdx.app?.type == Application.ApplicationType.Android,
                dpToPx = Fonts::px,
                labelLineHeight = Fonts.label.lineHeight,
                tableLabelScale = SeatLabelDrawer::tableLabelScale,
            )
        }
    }
}

/**
 * The portrait HUD's reserved band: one line under the menu square and above
 * the Opposite seat's label gutter, running from safe edge to safe edge.
 *
 * [topY] is the cap-top world y the presenter draws at. [bottomY] is the
 * band's lower edge (the full line box, descenders included); the table
 * starts the Opposite seat below it. [leftX] / [rightX] are the window's
 * safe edges, so in portrait the badge spans the screen under the button
 * instead of stopping at the side tile bands.
 */
data class HudBand(
    val leftX: Float,
    val rightX: Float,
    val topY: Float,
    val bottomY: Float,
)

/**
 * Nominal felt geometry for chrome that paints around the table.
 *
 * [labelScale] is the shared felt-label scale: callers outside the paint path
 * (the free-play HUD badge) use it instead of their own size rule, so every
 * label on the felt shrinks together. It is the scale the seat labels paint at
 * for this layout — hand-tile cap and gutter fit included — not just the tile
 * cap, which stays at 1 until the window is nearly at its narrowest.
 *
 * [leftBandInnerX] and [rightBandInnerX] are the screen x of the Left and
 * Right seats' **nominal** tile bands' inner faces, derived from the edge
 * inset and the hand height rather than from the fitted placements. A row is
 * always fit-scaled while a hand is live, so its visible bounds move when a
 * meld is claimed; these anchors do not. Chrome that stops at them is clear
 * of the side columns, and the Opposite row never reaches past them.
 *
 * [hud] is set only in portrait, where the top HUD line needs its own band
 * under the menu. Landscape has no band: the line sits in the strip above
 * the Opposite row and anchors to the two band faces instead.
 */
data class FeltChrome(
    val labelScale: Float,
    val leftBandInnerX: Float,
    val rightBandInnerX: Float,
    val hud: HudBand? = null,
)

/**
 * Pure, GL-free table geometry snapshot for one [TableViewport].
 */
data class TableLayout(
    val screenW: Float,
    val screenH: Float,
    val safeInsets: SafeArea.Insets,
    val parkBounds: Rect,
    val handW: Float,
    val handH: Float,
    val tileGap: Float,
    val rowGap: Float,
    /**
     * The shared felt-label scale for these dimensions. Seat labels, the center
     * turn line, the HUD counters and the live-wall count all paint at this one
     * factor, so none of them can stay desktop-sized while the seat labels have
     * already shrunk.
     */
    val chromeScale: Float,
    val edgeInsetLeft: Float,
    val edgeInsetRight: Float,
    val edgeInsetOpposite: Float,
    /**
     * Distance from the top edge to the Opposite seat's own label gutter.
     * Normally the safe top; in a portrait board with a top HUD it starts
     * below the HUD band, so the wind label sits under the rule badge rather
     * than on the same line.
     */
    val oppositeGutterTop: Float,
    /** The portrait top-HUD band, or null in landscape / without a HUD. */
    val hud: HudBand?,
    /**
     * Centre of the felt between the top and bottom hand rows. The wall
     * marker and the side seats live here, not on the raw pane centre: the
     * bottom edge also carries the safe inset, the coach reserve, and the
     * portrait credit strip, so the play area is not vertically symmetric.
     */
    val feltCenterY: Float,
    val metrics: PlayerAreaLayout.Metrics,
    /**
     * The human seat's own metrics. On a landscape Android window the bottom
     * gutter is a whole label band that only the human needs, so it is spent
     * on taller human tiles (see [compute]); every anchor above the row stays
     * where it was. Equal to [metrics] wherever the row did not grow.
     */
    val humanMetrics: PlayerAreaLayout.Metrics,
    /**
     * The Left/Right seats' metrics. Same as [metrics], except a side river may
     * take a fourth row when the pane is wide enough to keep it clear of the
     * wall stack: those rows run across the width, while the top/bottom rivers
     * run toward the wall. Four 6-wide rows cover the longest possible river
     * (22 discards), so a side dealer's oldest discards stay on the felt.
     */
    val sideMetrics: PlayerAreaLayout.Metrics,
    /** The bottom row's centreline. */
    val humanEdgeInsetBottom: Float,
    /**
     * Inner (felt-facing) edge of the human row. The grown row keeps this
     * edge (or stops short of it, when the width band is the limit) and takes
     * the reclaimed gutter below, so the human's river, the claim row, the
     * HINT chip, the wall marker and every opponent row keep their place.
     */
    val humanRowTopY: Float,
    /**
     * True when the human row spent the reclaimed bottom gutter on taller
     * tiles. The touch loupe and its wait row use it to keep their own size
     * instead of scaling with the enlarged row.
     */
    val humanRowEnlarged: Boolean = false,
    /** True when the human label floats above its row instead of in the bottom gutter. */
    val humanLabelAbove: Boolean = false,
    /**
     * Nominal world x for the above-row label's right edge: the band's far
     * edge. The paint path prefers the row's **measured** rightmost tile;
     * this stands in only when the row laid nothing out. NaN while the label
     * keeps its gutter.
     */
    val humanLabelRightX: Float = Float.NaN,
    /**
     * How far left of the nominal right edge ([humanLabelRightX]) the
     * above-row label may paint: the band's span to the screen centre. Kept
     * off the measured edge, which is narrower while a hand is being dealt,
     * so the width fit does not ellipsize a label for a row that is still
     * filling.
     */
    val humanLabelWidthBudget: Float = 0f,
    val alongEdgePad: Float,
    /**
     * Along-edge pad for the human (Bottom) row: in landscape at least half
     * of the human tile width so the bottom row never crowds the Left and
     * Right hands; otherwise [alongEdgePad].
     */
    val humanAlongEdgePad: Float,
    /**
     * Bottom band the human seat label must clear while it keeps the bottom
     * gutter: the tutorial coach reserve. Zero outside that coach.
     */
    val bottomLabelReserve: Float,
) {
    fun edgeInsetFor(side: SeatSide): Float = when (side) {
        SeatSide.Bottom -> humanEdgeInsetBottom
        SeatSide.Left -> edgeInsetLeft
        SeatSide.Right -> edgeInsetRight
        SeatSide.Opposite -> edgeInsetOpposite
    }

    fun feltChrome(): FeltChrome = FeltChrome(
        labelScale = chromeScale,
        leftBandInnerX = edgeInsetLeft + handH * 0.5f,
        rightBandInnerX = screenW - (edgeInsetRight + handH * 0.5f),
        hud = hud,
    )

    companion object {
        fun compute(
            viewport: TableViewport,
            config: TableLayoutConfig = TableLayoutConfig(),
            env: TableLayoutEnv = TableLayoutEnv.live(),
        ): TableLayout {
            val screenW = viewport.width
            val screenH = viewport.height
            val shortSide = min(screenW, screenH)
            val handH = shortSide * config.handTileHeightFraction
            val handW = handH * config.tileAspect
            val discardH = handH * config.discardScale
            val discardW = discardH * config.tileAspect
            val tileGap = handW * config.tileGapFraction
            val meldGap = handW * config.meldGapFraction
            val rowGap = handH * config.rowGapFraction
            val drawnGap = handW * 0.55f

            val isAndroid = env.isAndroid
            val safe = viewport.safeInsets
            val baseSide = handH * 0.55f + shortSide * 0.045f
            val minGutter = if (isAndroid) {
                max(handH * 1.05f, shortSide * 0.09f)
            } else {
                handH * 0.05f + shortSide * 0.045f
            }
            val edgeInsetLeft = max(baseSide, safe.left + handH * 0.5f + minGutter)
            var edgeInsetRight = max(baseSide, safe.right + handH * 0.5f + minGutter)

            // ── The corner menu takes width from the Right seat, never height ──
            // A landscape pane puts the Left and Right seats on its short edges, and
            // the Right row then runs the full height of the edge — through the
            // corner the menu floats over. Where the square straddles the tile
            // column, move the column in until it clears: the row keeps its span and
            // its size, and only felt is spent. A square that fits the gutter, or
            // sits wholly left of the column, moves nothing. Portrait answers the
            // same square through the table's top inset instead
            // ([inego.zungjunggame.features.board.BoardMenuChrome.tableInsets]), and
            // its Right seat is on a long edge, where this would eat the felt
            // between the hands for no row height.
            val menu = viewport.topRightChrome
            if (screenW > screenH && menu != null) {
                val columnInner = screenW - edgeInsetRight - handH * 0.5f
                val columnOuter = screenW - edgeInsetRight + handH * 0.5f
                if (menu.left < columnOuter && menu.right > columnInner) {
                    // Leave the plate's rim a little daylight from the tiles.
                    val clear = columnOuter - (menu.left - env.dpToPx(3f))
                    if (clear > 0f) edgeInsetRight += clear
                }
            }

            // Every fixed-size label on the felt shares the seat labels' scale. The
            // seat fit has two parts, and the gutter is the one that moves as a window
            // narrows: it is the band between the hand's outer face and the screen
            // edge, proportional to the short side. Fitting only the hand tile left
            // the other labels at desktop size until the very last sizes, while the
            // seat labels had already been shrinking for half the resize.
            val labelGutter =
                (min(edgeInsetLeft - safe.left, edgeInsetRight - safe.right) - handH * 0.5f)
                    .coerceAtLeast(0f)
            val chromeScale = env.tableLabelScale(handH, labelGutter, tileGap)

            // ── Portrait: the top HUD gets its own line under the menu ──
            // A portrait pane puts the side seats on its long edges, so the strip
            // above the Opposite row is free from edge to edge — but the menu owns
            // the top-right corner. The badge therefore hangs below the menu (the
            // table's `top`, which tableInsets has already put under that square)
            // and spans the window's safe edges. The Opposite seat's label and row
            // then start below the whole line, so the wind label can never share a
            // line with the rule badge and the counter. Landscape keeps its strip:
            // there the side hands occupy the short edges and the HUD already
            // anchors to their band faces.
            val hud = if (viewport.topHud && screenH > screenW) {
                val gap = env.dpToPx(8f)
                val edgePad = env.dpToPx(16f)
                // The menu band is `safe.top` where tableInsets reserved it, but on a
                // pane only just taller than wide it need not be; take the deeper of
                // the two so the line always hangs below the button and the cutout.
                val topFromTop = max(
                    safe.top,
                    menu?.let { screenH - it.bottom } ?: 0f,
                ) + gap
                HudBand(
                    leftX = max(edgePad, safe.left + edgePad),
                    rightX = screenW - max(edgePad, safe.right + edgePad),
                    topY = screenH - topFromTop,
                    bottomY = screenH - topFromTop - env.labelLineHeight * chromeScale,
                )
            } else {
                null
            }
            // Where the Opposite seat's own gutter starts: below the HUD line when
            // one paints, otherwise the safe top. Its label is centred in the gutter
            // between this and the row's felt-facing edge.
            val oppositeGutterTop = hud?.let { screenH - it.bottomY + env.dpToPx(8f) } ?: safe.top
            val edgeInsetOpposite = max(
                baseSide,
                oppositeGutterTop + handH * 0.5f + minGutter,
            )
            // The tutorial coach's Back / Next row is the only bottom band the hand
            // and the side labels must clear.
            val bottomReserve = viewport.bottomReservePx.coerceAtLeast(0f)
            val alongEdgePad = shortSide * 0.02f
            // The human hand keeps the same gutter as the other edges, and its seat
            // label fits that gutter while the row does not grow. Only the coach adds
            // a strip below.
            val edgeInsetBottom =
                max(baseSide, safe.bottom + bottomReserve + handH * 0.5f + minGutter)

            val maxReachTowardCenter = shortSide * 0.28f
            val firstDiscardRowY = handH * 0.5f + rowGap + discardH * 0.5f
            val maxDiscardRows = if (firstDiscardRowY > maxReachTowardCenter) {
                0
            } else {
                val extra = maxReachTowardCenter - firstDiscardRowY
                1 + (extra / (discardH + rowGap)).toInt().coerceAtLeast(0)
            }.coerceAtLeast(1)

            val maxRowWidth = screenW * 0.72f
            val discardsPerRow = run {
                var n = config.preferredDiscardsPerRow
                while (n > 3) {
                    val w = n * discardW + (n - 1) * tileGap
                    if (w <= maxRowWidth) break
                    --n
                }
                n
            }

            val metrics = PlayerAreaLayout.Metrics(
                handTileW = handW,
                handTileH = handH,
                discardTileW = discardW,
                discardTileH = discardH,
                tileGap = tileGap,
                meldGap = meldGap,
                rowGap = rowGap,
                discardsPerRow = discardsPerRow,
                maxDiscardRows = maxDiscardRows,
                drawnGap = drawnGap,
            )

            // Side rivers run toward the screen's centre across the width, not
            // toward the wall's immediate neighbourhood the way the top/bottom
            // rows do. On a landscape pane that leaves room for a fourth row; it
            // must still clear the wall stack, whose near edge is half a marker
            // plus breathing room from the centre. Four 6-wide rows hold the
            // longest possible river (22 discards), so the oldest discards of a
            // side dealer stay on the felt instead of scrolling off.
            val sideBaseY = metrics.handTileH * 0.5f + metrics.rowGap + metrics.discardTileH * 0.5f
            val sideRowPitch = metrics.discardTileH + metrics.rowGap
            val sideRowFourFarEdge = max(edgeInsetLeft, edgeInsetRight) +
                sideBaseY + 3f * sideRowPitch + metrics.discardTileW * 0.5f
            val wallClearance = handW * LiveWallMarker.TILE_SCALE * 0.5f + env.dpToPx(12f)
            val sideMaxDiscardRows =
                if (sideRowFourFarEdge <= screenW * 0.5f - wallClearance) {
                    max(maxDiscardRows, 4)
                } else {
                    maxDiscardRows
                }
            val sideMetrics = metrics.copy(maxDiscardRows = sideMaxDiscardRows)

            // ── The human row spends the bottom gutter on tiles, not on the label ──
            // On a landscape Android window the bottom gutter is a full label band
            // (`minGutter` ≈ 1.05 × handH) that the other three seats never need: their
            // labels sit in side gutters, and a landscape side gutter is as wide as the
            // screen is tall. The human's label floats above the row instead
            // ([humanLabelAbove]), which leaves the strip below the row as a small edge
            // cushion (or the system bar itself) the tiles can fill. The row never
            // crosses its old **inner** edge,
            // so the river, the claim row, the HINT chip, the wall marker and every
            // opponent row keep the geometry they had.
            val humanRowTopY = edgeInsetBottom + handH * 0.5f
            // A permanent system strip at the bottom (the navigation bar, a caption
            // bar) is itself the margin: the tiles may sit right on top of it, and a
            // felt cushion there would only float the row off the bar. Where the strip
            // is on a side instead (a landscape three-button nav bar lives on the
            // right), the screen edge is the real outer edge, so keep the cushion.
            val humanCushion = if (safe.bottom > 0f) 0f else shortSide * 0.03f
            val humanOuterY = safe.bottom + bottomReserve + humanCushion
            val humanFillsGutter = isAndroid && screenW > screenH
            // The human row lives in the band between the two side hands, exactly as
            // seat placement measures it; its height is capped there so the base
            // thirteen-tile hand never has to fit-scale. Claimed melds still do.
            val humanBand = PlayerAreaLayout.availableAlongEdgeSpan(
                screenAlong = screenW,
                screenOrtho = screenH,
                nearEdge = edgeInsetLeft + handH * 0.5f,
                farEdge = screenW - edgeInsetRight - handH * 0.5f,
                pad = 0f,
            )
            val humanBandW = humanBand.half * 2f
            // 13 sorted tiles + the parked draw slot: 14 tile widths, 12 gaps and the
            // draw gap. In landscape each end also keeps at least half a player tile
            // width clear of the Left and Right hands (+1 tile width total), or
            // `alongEdgePad` on each side if larger.
            val humanByWidth = minOf(
                (humanBandW - 2f * alongEdgePad - 12f * tileGap - drawnGap) / (14f * config.tileAspect),
                (humanBandW - 12f * tileGap - drawnGap) / (15f * config.tileAspect),
            )
            val humanFilled = if (humanFillsGutter) {
                minOf(humanRowTopY - humanOuterY, humanByWidth)
            } else {
                handH
            }
            val humanHandH = max(humanFilled, handH)
            val humanGrew = humanHandH > handH
            val humanTopY = if (humanGrew) humanOuterY + humanHandH else humanRowTopY
            val humanMetrics = if (humanGrew) {
                metrics.copy(handTileW = humanHandH * config.tileAspect, handTileH = humanHandH)
            } else {
                metrics
            }
            val humanAlongEdgePad = if (screenW > screenH) {
                max(alongEdgePad, humanMetrics.handTileW * 0.5f)
            } else {
                alongEdgePad
            }
            val humanLabelAbove = humanGrew
            // The above-row label aligns to the row's **measured** rightmost tile;
            // this is the nominal band edge it falls back to only when the row laid
            // nothing out.
            val humanLabelRightX =
                if (humanLabelAbove) screenW - edgeInsetRight - handH * 0.5f - humanAlongEdgePad
                else Float.NaN

            return TableLayout(
                screenW = screenW,
                screenH = screenH,
                safeInsets = safe,
                parkBounds = viewport.effectiveParkBounds(),
                handW = handW,
                handH = handH,
                tileGap = tileGap,
                rowGap = rowGap,
                chromeScale = chromeScale,
                edgeInsetLeft = edgeInsetLeft,
                edgeInsetRight = edgeInsetRight,
                edgeInsetOpposite = edgeInsetOpposite,
                oppositeGutterTop = oppositeGutterTop,
                hud = hud,
                // The hands' inner edges are what the felt is measured between: the
                // opposite row's face and the human row's face.
                feltCenterY =
                    (humanTopY + (screenH - edgeInsetOpposite - handH * 0.5f)) * 0.5f,
                metrics = metrics,
                humanMetrics = humanMetrics,
                sideMetrics = sideMetrics,
                humanEdgeInsetBottom =
                    if (humanGrew) humanOuterY + humanHandH * 0.5f else edgeInsetBottom,
                humanRowTopY = humanTopY,
                humanRowEnlarged = humanGrew,
                humanLabelAbove = humanLabelAbove,
                humanLabelRightX = humanLabelRightX,
                humanLabelWidthBudget =
                    if (humanLabelAbove) (humanLabelRightX - screenW * 0.5f).coerceAtLeast(0f)
                    else 0f,
                alongEdgePad = alongEdgePad,
                humanAlongEdgePad = humanAlongEdgePad,
                bottomLabelReserve = bottomReserve,
            )
        }
    }
}
