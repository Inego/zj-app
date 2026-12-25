package inego.zungjunggame.practice

import kotlin.random.Random

/** Bit order is pinned by the header. Value Honor minima 2..4 follow the pattern IDs. */
internal object PracticeCompatibility {
    private val ids = PatternCatalog.ALL
    private val bits = ids.withIndex().associate { (index, id) -> id to (1L shl index) }

    private fun catalog() = (com.badlogic.gdx.Gdx.files?.internal("practice.catalog")?.takeIf { it.exists() }?.read()
        ?: checkNotNull(javaClass.getResourceAsStream("/practice.catalog"))).bufferedReader()

    // Layout only reads the index. The larger witness table loads on the generation worker.
    private val maximal = catalog().use { reader ->
        check(reader.readLine() == "v1 " + ids.joinToString(" ")) { "Regenerate the practice catalog" }
        check(reader.readLine().startsWith("# scorer "))
        reader.readLine().split(' ').map(String::toLong).toLongArray()
    }

    private fun mask(goals: PracticeGoals): Long {
        var result = 0L
        for (id in goals.patterns) result = result or bits.getValue(id)
        for (n in 2..goals.minimumValueHonors) result = result or (1L shl (ids.size + n - 2))
        return result
    }

    fun supports(goals: PracticeGoals): Boolean {
        val required = mask(goals)
        return required != 0L && maximal.any { it and required == required }
    }

    /** One union for all single additions. Tier replacements need a fresh subset check. */
    class Availability(goals: PracticeGoals) {
        private val selected = mask(goals)
        private val available = maximal.fold(0L) { union, entry ->
            if (entry and selected == selected) union or entry else union
        }
        val canStart = selected != 0L && available != 0L

        fun allowsToggle(next: PracticeGoals): Boolean {
            val required = mask(next)
            if (required and selected != selected) return supports(next)
            return required and available == required
        }
    }

    class Template(val mask: Long, fields: List<String>) {
        val melds = IntArray(4) { fields[it + 1].toInt() }
        val eyes = fields[5].toInt()
        val kongs = fields[6].toInt()
        val exposed = fields[7].toInt()
        val discard = fields[8].toInt().takeIf { it >= 0 }
        val phase = when {
            discard != null -> "after_discard"
            kongs != 0 -> "after_supplement"
            else -> "after_draw"
        }
    }

    private val regular by lazy {
        catalog().useLines { lines ->
            lines.drop(3).mapNotNull { line ->
                val fields = line.split(' ')
                // Named rows use the dedicated irregular and Nine Gates constructors.
                if (fields.size == 2) null else Template(fields.first().toLong(), fields)
            }.toList()
        }
    }

    /** Prefer few incidental patterns and declarations. Shuffle before sorting to vary ties. */
    fun candidates(goals: PracticeGoals, rng: Random): List<Template> {
        val required = mask(goals)
        return regular.filter { it.mask and required == required }.shuffled(rng).sortedBy {
            (it.mask xor required).countOneBits() + (it.kongs or it.exposed).countOneBits() +
                if (it.discard == null) 0 else 2
        }
    }
}
