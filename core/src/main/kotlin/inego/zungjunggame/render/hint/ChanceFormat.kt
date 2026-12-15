package inego.zungjunggame.render.hint

import java.util.Locale

/** Format a chance on the 0–100 percent scale. */
internal fun formatChancePercent(percent: Double): String {
    val digits = when {
        percent < 3 -> 2
        percent < 10 -> 1
        else -> 0
    }
    return String.format(Locale.ROOT, "%.${digits}f%%", percent)
}
