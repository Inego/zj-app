package inego.zungjunggame.engine

/** Portable model file name and persisted identifier. */
data class LocalModelId(val value: String) {
    init {
        require(isValid(value))
    }

    companion object {
        private val pattern = Regex("[a-z0-9][a-z0-9_-]{0,63}")
        private const val PREFIX = "nn-"

        /** The current bundled policy id, whose file is replaced when the default model is upgraded. */
        val BUNDLED: LocalModelId = LocalModelId("bundled")

        fun isValid(value: String): Boolean = pattern.matches(value)

        fun decode(id: String?): LocalModelId? {
            if (id == null || !id.startsWith(PREFIX)) return null
            val value = when (val saved = id.removePrefix(PREFIX)) {
                "v2-pro-gen52", "v2-pro-gen148", "v2-large-gen101", "v2-large-gen211", "v2-large-gen236", "v2-large-gen420", "v2-large-gen540", "v3-large-coach", "v3-xl-coach-fp16w" -> BUNDLED.value
                else -> saved
            }
            return if (isValid(value)) LocalModelId(value) else null
        }
    }

    val selectionId: String get() = PREFIX + value
}
