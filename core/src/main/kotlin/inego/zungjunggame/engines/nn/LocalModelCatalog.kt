package inego.zungjunggame.engines.nn

import com.badlogic.gdx.Gdx
import inego.zungjunggame.engine.LocalModelId

data class BundledModel(val id: LocalModelId, val label: String) {
    val asset: String get() = "nn/${id.value}.onnx"
}

object LocalModelCatalog {
    fun read(): List<BundledModel> {
        val file = Gdx.files.internal(NnInference.CATALOG)
        if (!file.exists()) return emptyList()
        return file.readString("UTF-8").lineSequence().mapNotNull { line ->
            val id = line.substringBefore('\t')
            if (!LocalModelId.isValid(id)) return@mapNotNull null
            val label = line.substringAfter('\t', id).trim().ifEmpty { id }
            BundledModel(LocalModelId(id), label)
        }.distinctBy { it.id }.toList()
    }
}
