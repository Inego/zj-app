package inego.zungjunggame.engines.nn

import com.badlogic.gdx.Gdx
import inego.zungjunggame.engine.LocalModelId

/**
 * One bundled policy the New Game setup can offer.
 *
 * [label] is the name the setup shows, [rating] the strength it shows beside
 * that name on the project scale anchored at Standard = 1200. A catalog entry
 * without a rating shows no strength: an unmeasured model must not claim one.
 */
data class BundledModel(
    val id: LocalModelId,
    val label: String,
    val rating: Int? = null,
) {
    val asset: String get() = "nn/${id.value}.onnx"
}

/**
 * The bundled-model index, one tab-separated line per model: id, label, and an
 * optional rating. The Gradle policy stage writes it; the app only reads it.
 */
object LocalModelCatalog {
    fun read(): List<BundledModel> {
        val file = Gdx.files.internal(NnInference.CATALOG)
        if (!file.exists()) return emptyList()
        return file.readString("UTF-8").lineSequence().mapNotNull { line ->
            val columns = line.split('\t')
            val id = columns.firstOrNull().orEmpty()
            if (!LocalModelId.isValid(id)) return@mapNotNull null
            val label = columns.getOrNull(1)?.trim().orEmpty().ifEmpty { id }
            val rating = columns.getOrNull(2)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
            BundledModel(LocalModelId(id), label, rating)
        }.distinctBy { it.id }.toList()
    }
}
