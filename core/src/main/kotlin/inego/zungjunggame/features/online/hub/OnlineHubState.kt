package inego.zungjunggame.features.online.hub

import inego.zungjunggame.engine.GameConfig
import inego.zungjunggame.state.RecordReader
import inego.zungjunggame.state.RecordWriter
import inego.zungjunggame.ui.RouteStateCodec
import inego.zungjunggame.ui.stack.OnlineTab

/** Both tabs share the same scrolling card and Shadow Ranked draft. */
data class OnlineHubState(
    val tab: OnlineTab,
    val scrollY: Float = 0f,
    val draft: GameConfig? = null,
    val shadowFastBots: Boolean = false,
)

/** The hub's default state: the Live tab, top of the card, no draft. */
val DEFAULT_ONLINE_HUB_STATE: OnlineHubState = OnlineHubState(OnlineTab.Live)

/**
 * Text codec for [OnlineHubState], stored as the Online hub route's UI state.
 *
 * v1: a version field, the tab name, the two scroll offsets, then a presence flag
 * and — when present — the Shadow Ranked draft's rounds (`empty` = unlimited) and
 * chicken flag.
 * v2: appends `shadowFastBots` (v1 decodes as `false`).
 * v3: one card offset. Older saves resume at the selected tab’s offset.
 * Unknown versions, unknown tabs, non-positive rounds, and malformed text all
 * decode to null, so an unreadable value opens the hub on its default tab.
 */
object OnlineHubCodec : RouteStateCodec<OnlineHubState> {
    override val type = "onlineHub"

    const val VERSION: Int = 3

    private const val MIN_READABLE_VERSION: Int = 1

    override fun encode(value: OnlineHubState): String {
        val writer = RecordWriter()
            .int(VERSION)
            .field(value.tab.name)
            .float(value.scrollY)
            .boolean(value.draft != null)
        value.draft?.let { draft ->
            writer.field(draft.rounds?.toString().orEmpty())
            writer.boolean(draft.allowChickenHands)
        }
        writer.boolean(value.shadowFastBots)
        return writer.build().toString(Charsets.UTF_8)
    }

    override fun decode(text: String): OnlineHubState? = try {
        val reader = RecordReader(text.toByteArray(Charsets.UTF_8))
        val version = reader.int()
        if (version !in MIN_READABLE_VERSION..VERSION) return null
        val tabName = reader.field()
        val tab = OnlineTab.entries.firstOrNull { it.name == tabName } ?: return null
        val firstOffset = reader.float()
        val scrollY = if (version < 3) {
            val shadowOffset = reader.float()
            if (tab == OnlineTab.ShadowRanked) shadowOffset else firstOffset
        } else firstOffset
        val hasDraft = reader.boolean()
        val draft = if (hasDraft) {
            val rawRounds = reader.field()
            val rounds = if (rawRounds.isEmpty()) null else rawRounds.toIntOrNull() ?: return null
            GameConfig(rounds = rounds, allowChickenHands = reader.boolean())
        } else {
            null
        }
        val shadowFastBots = if (version >= 2) reader.boolean() else false
        if (!reader.atEnd()) return null
        OnlineHubState(
            tab = tab,
            scrollY = scrollY.coerceAtLeast(0f),
            draft = draft,
            shadowFastBots = shadowFastBots,
        )
    } catch (_: IllegalArgumentException) {
        null
    }
}
