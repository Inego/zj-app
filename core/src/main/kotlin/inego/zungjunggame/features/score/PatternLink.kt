package inego.zungjunggame.features.score

import com.badlogic.gdx.graphics.Color
import inego.zungjunggame.platform.UiCursor
import inego.zungjunggame.render.ui.AppPalette

/** Reference links embedded in score rows share hover feedback and cursor policy. */
internal fun patternLinkInk(hovered: Boolean, resting: Color = AppPalette.infoInkSoft): Color {
    UiCursor.overLink(hovered)
    return if (hovered) Color.WHITE else resting
}
