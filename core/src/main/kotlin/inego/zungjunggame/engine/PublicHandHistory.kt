package inego.zungjunggame.engine

/** Public event order for play policies. Concealed kong events carry no tile identity. */
class PublicHandHistory {
    enum class DiscardOrigin { Drawn, Hand, Unknown }

    sealed interface Event {
        val seat: Int

        data class Discard(
            override val seat: Int,
            val tile: Int,
            val origin: DiscardOrigin,
        ) : Event

        data class Meld(override val seat: Int, val concealed: Boolean) : Event
    }

    private val entries = ArrayList<Event>()
    val events: List<Event> get() = entries
    var complete: Boolean = false
        private set

    internal fun restore(complete: Boolean, events: List<Event> = emptyList()) {
        if (events === entries) return
        this.complete = complete
        entries.clear()
        entries.addAll(events)
    }

    internal fun discard(seat: Int, tile: Int, fromDraw: Boolean) {
        entries += Event.Discard(seat, tile, if (fromDraw) DiscardOrigin.Drawn else DiscardOrigin.Hand)
    }

    internal fun meld(seat: Int, concealed: Boolean = false) {
        entries += Event.Meld(seat, concealed)
    }

    internal fun truncate(size: Int) {
        while (entries.size > size) entries.removeAt(entries.lastIndex)
    }
}
