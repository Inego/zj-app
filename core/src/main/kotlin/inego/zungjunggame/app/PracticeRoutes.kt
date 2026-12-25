package inego.zungjunggame.app

import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.ui.stack.Route
import inego.zungjunggame.ui.stack.Router

/**
 * [PracticeRoutesPort] over the router: the setup modal opens over
 * whatever is current, and starting an exercise lands the practice board
 * context. The router is resolved lazily because the composition root
 * builds the practice host before it.
 */
internal fun practiceRoutesPort(router: () -> Router?): PracticeRoutesPort {
    val setupRoute = Route.Modal(RouteIds.PRACTICE_SETUP)
    val boardRoute = Route.Layer(RouteIds.PRACTICE_BOARD)
    val gameMenuRoute = Route.Modal(RouteIds.GAME_MENU)
    return object : PracticeRoutesPort {
        override fun showPicker(open: Boolean) {
            val picker = Route.Modal(RouteIds.PRACTICE_PICKER)
            if (open) router()?.push(picker) else router()?.remove(picker.key)
        }

        override fun openSetup() {
            val current = router() ?: return
            // REPLACE shape: the setup card stands in the menu's place, so the
            // menu must not stay up underneath (or above) it.
            current.remove(gameMenuRoute.key)
            if (!current.isOpen(setupRoute.key)) current.push(setupRoute)
        }

        override fun closeSetup() {
            router()?.remove(setupRoute.key)
        }

        override fun showDealProgress(open: Boolean) {
            val current = router() ?: return
            val progress = Route.Modal(RouteIds.PRACTICE_DEAL_PROGRESS)
            if (open) {
                current.remove(gameMenuRoute.key)
                if (!current.isOpen(progress.key)) current.push(progress)
            } else {
                current.removeExact(progress.key)
            }
        }

        override fun showBoard() {
            val current = router() ?: return
            current.remove(gameMenuRoute.key)
            current.remove(setupRoute.key)
            if (!current.isOpen(boardRoute.key)) {
                current.pushAboveFloor(boardRoute)
            }
        }

        override fun hideBoard() {
            router()?.remove(boardRoute.key)
        }
    }
}
