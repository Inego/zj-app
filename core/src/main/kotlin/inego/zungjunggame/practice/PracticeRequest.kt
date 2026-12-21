package inego.zungjunggame.practice

/** Platform-neutral model of a reverse-practice request (`{"version":1,"target":{...}}`).
 *  Mirrors exactly the fields Python `encode_request` / `RequestView` read; absent
 *  observations are null (Python: missing key or `"exact": null`). */
data class PracticeRequest(
    val version: Int = 1,
    val target: PracticeTarget = PracticeTarget(),
)

data class PracticeTarget(
    val seats: Map<Int, SeatObservation> = emptyMap(),
    val phase: String? = null,
    val actingSeat: Int? = null,
    val dealer: Int? = null,
    val discarder: Int? = null,
    val allowChickenHands: Boolean? = null,
    val liveRemaining: LiveRemaining? = null,
    val history: List<HistoryEvent> = emptyList(),
)

data class SeatObservation(
    val concealed: List<Int>? = null,
    val melds: List<RequestMeld>? = null,
)

data class RequestMeld(
    val kind: String,
    val tiles: List<Int>,
    val claimed: Int? = null,
    val from: Int? = null,
    val order: Int? = null,
)

data class LiveRemaining(
    val exact: Int? = null,
    val min: Int? = null,
    val max: Int? = null,
)

/** One observed history discard (Python: `{"seat": s, "choice": {"payload": t}}`). */
data class HistoryEvent(
    val seat: Int,
    val payload: Int,
)

// Canonical categorical orders from reverse_model.py (shared by encoder + template).
val REVERSE_PHASES = listOf(
    "opening", "after_draw", "after_discard", "after_claim", "after_supplement",
    "act_on_hand", "robbing_kong", "terminal",
)
val REVERSE_MELDS = listOf("chow", "pung", "kong", "concealed_kong")
val REVERSE_INPUT_SIZES = listOf(5, 34, 4, 4, 34, 8, 70, 70, 4, 4, 2, 2) + List(8) { 5 }
