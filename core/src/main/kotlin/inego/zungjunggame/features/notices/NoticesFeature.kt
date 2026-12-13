package inego.zungjunggame.features.notices

import com.badlogic.gdx.graphics.Camera
import com.badlogic.gdx.graphics.OrthographicCamera
import inego.zungjunggame.input.Intent
import inego.zungjunggame.runtime.FeatureRegistry
import inego.zungjunggame.runtime.RouteActions
import inego.zungjunggame.runtime.RouteIds
import inego.zungjunggame.runtime.RouteSpecs
import inego.zungjunggame.ui.ComponentAction
import inego.zungjunggame.ui.ModalVerdict
import inego.zungjunggame.ui.RouteStateCodec
import inego.zungjunggame.ui.RouteUiState
import inego.zungjunggame.ui.stack.Route

data class NoticesState(val limit: Int = PAGE_SIZE, val scrollY: Float = 0f) {
    companion object {
        const val PAGE_SIZE = 20
    }
}

object NoticesCodec : RouteStateCodec<NoticesState> {
    override val type = "notices"

    override fun encode(value: NoticesState) = "v1:${value.limit}:${value.scrollY}"

    override fun decode(text: String): NoticesState? {
        val parts = text.split(':')
        if (parts.size != 3 || parts[0] != "v1") return null
        val limit = parts[1].toIntOrNull() ?: return null
        val offset = parts[2].toFloatOrNull() ?: return null
        if (limit <= 0 || limit % NoticesState.PAGE_SIZE != 0 || !offset.isFinite() || offset < 0f) return null
        return NoticesState(limit, offset)
    }
}

/**
 * Registers the [RouteIds.NOTICES] list and the [RouteIds.NOTICE_POPUP] card with
 * the runtime registry.
 */
object NoticesFeature {
    fun register(registry: FeatureRegistry) {
        register(
            registry = registry,
            listOverlay = { NoticesOverlay() },
            listInput = { NoticesRenderInput() },
            popupOverlay = { NoticesOverlay(compact = true) },
            popupInput = { NoticesRenderInput() },
        )
    }

    /** Registers both notice cards with host-owned overlays and input seams. */
    fun register(
        registry: FeatureRegistry,
        listOverlay: () -> NoticesOverlay,
        listInput: () -> NoticesRenderInput = { NoticesRenderInput() },
        popupOverlay: () -> NoticesOverlay,
        popupInput: () -> NoticesRenderInput = { NoticesRenderInput() },
        camera: () -> Camera = { OrthographicCamera() },
        routeUi: RouteUiState = RouteUiState(),
    ) {
        val listRoute = Route.Modal(RouteIds.NOTICES)
        registry.register(
            routeKey = listRoute.key,
            factory = { registered ->
                NoticesComponent(
                    route = registered,
                    overlay = listOverlay(),
                    renderInput = listInput,
                    camera = camera,
                    state = routeUi.port(registered.key, NoticesCodec),
                )
            },
            spec = RouteSpecs.specFor(listRoute),
            actions = NoticesActions,
        )

        val popupRoute = Route.Modal(RouteIds.NOTICE_POPUP)
        registry.register(
            routeKey = popupRoute.key,
            factory = { registered ->
                NoticesComponent(
                    route = registered,
                    overlay = popupOverlay(),
                    renderInput = popupInput,
                    camera = camera,
                    state = routeUi.port(registered.key, NoticesCodec),
                )
            },
            spec = RouteSpecs.specFor(popupRoute),
            actions = NoticesActions,
        )
    }
}

/**
 * Both cards open challenge links above the notice and dismiss through their own back policy.
 */
object NoticesActions : RouteActions {
    private const val OPEN_HANDS = "notices.openHands"
    private const val PUBLIC_ID = "publicId"
    const val DISMISS = "notices.dismiss"

    /** Maps the control a completed press on the card resolved to its action. */
    fun actionFor(verdict: ModalVerdict): ComponentAction? =
        if (verdict.close) ComponentAction(DISMISS)
        else verdict.selectedId?.let(NoticeMarkup::handsId)?.let { publicId ->
            ComponentAction(OPEN_HANDS, mapOf(PUBLIC_ID to publicId))
        }

    override fun toIntent(route: Route, action: ComponentAction): Intent? = when (action.id) {
        DISMISS -> Intent.Back
        OPEN_HANDS -> (action.payload[PUBLIC_ID] as? String)?.let { Intent.OpenShadowRankedHands(it) }
        else -> null
    }

    override fun outside(): Intent = Intent.Back

    override fun back(route: Route): Intent =
        if (RouteIds.catalogIdOf(route) == RouteIds.NOTICE_POPUP) {
            Intent.NoticePopupDismiss
        } else {
            Intent.NoticesDismiss
        }
}
