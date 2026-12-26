package inego.zungjunggame.features.confirm

import inego.zungjunggame.i18n.L10n
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.ui.stack.Route

/** The confirm route carries the question and any data needed to answer it. */
sealed interface ConfirmQuestion {
    fun text(): String
    fun route(): Route.Modal

    data class DeletePracticeList(val index: Int, val listName: String) : ConfirmQuestion {
        override fun text() = L10n.format("practice.confirm", listName)
        override fun route() = Route.Modal(RouteIds.CONFIRM, mapOf(
            ConfirmPrompt.ARG to DELETE_PRACTICE_LIST, "index" to index.toString(), "name" to listName,
        ))
    }

    companion object {
        private const val DELETE_PRACTICE_LIST = "DeletePracticeList"

        fun of(route: Route): ConfirmQuestion? {
            if (route.args[ConfirmPrompt.ARG] != DELETE_PRACTICE_LIST) return ConfirmPrompt.of(route)
            val index = route.args["index"]?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val name = route.args["name"]?.takeIf { it.isNotBlank() } ?: return null
            return DeletePracticeList(index, name)
        }
    }
}

/**
 * The shared confirm card's questions that take no arguments.
 *
 * The card keeps no state of its own: **the question is the layer**. It travels
 * in the confirm route's args ([ARG]), which the stack persists with the entry, so
 * the one record of what is up carries the card and what its Yes means together —
 * a card restored from a snapshot asks the same question and answers it the same
 * way. Each question's wording ([titleKey]) is derived here rather than stored
 * beside it, so a question and its text cannot disagree.
 *
 * The constant's name is the value written into the arg, which makes it part of
 * the stored stack: renaming one leaves a stored card unreadable, and an
 * unreadable entry is the landing the boot accepts — it keeps the root floor
 * rather than migrating anything local.
 */
enum class ConfirmPrompt(
    /** L10n key of the question this card shows. */
    val titleKey: String,
) : ConfirmQuestion {
    /** Abandon the running hand. */
    AbandonHand(
        titleKey = "confirm.abandon_hand",
    ),
    /** Start the running lesson over from its first step. */
    RestartLesson(
        titleKey = "confirm.restart_lesson",
    ),
    /** Leave the signed-in account. */
    LogOut(
        titleKey = "confirm.log_out",
    ),
    /** Leave the online table for good. */
    Forfeit(
        titleKey = "confirm.forfeit",
    ),
    ;

    override fun text() = L10n.get(titleKey)
    override fun route() = Route.Modal(RouteIds.CONFIRM, mapOf(ARG to name))

    companion object {
        /** Route arg holding the question; written by [route], read by [of]. */
        const val ARG: String = "prompt"

        /** The question [route] asks, or null when it carries none. */
        fun of(route: Route): ConfirmPrompt? =
            route.args[ARG]?.let { value -> entries.firstOrNull { it.name == value } }
    }
}
