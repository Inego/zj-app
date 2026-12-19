package inego.zungjunggame.engines

import inego.zungjunggame.engine.GameState
import inego.zungjunggame.hints.UnknownTileDeterminizer
import kotlin.random.Random

/** Give every kong candidate the same reproducible sample from the actor's view. */
internal fun GameState.sampleHiddenTiles(actor: Int) {
    val seed = unknownTileCountsByPlayer[actor].contentHashCode()
    UnknownTileDeterminizer().determinize(this, actor, Random(seed))
}
