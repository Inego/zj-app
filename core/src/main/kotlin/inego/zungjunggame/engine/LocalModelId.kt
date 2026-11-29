package inego.zungjunggame.engine

/** Portable model file name and persisted identifier. */
data class LocalModelId(val value: String) {
    init {
        require(isValid(value))
    }

    companion object {
        private val pattern = Regex("[a-z0-9][a-z0-9_-]{0,63}")
        private const val PREFIX = "nn-"

        fun isValid(value: String): Boolean = pattern.matches(value)

        fun decode(id: String?): LocalModelId? {
            if (id == null || !id.startsWith(PREFIX)) return null
            val value = id.removePrefix(PREFIX)
            return if (isValid(value)) LocalModelId(value) else null
        }
    }

    val selectionId: String get() = PREFIX + value
}
