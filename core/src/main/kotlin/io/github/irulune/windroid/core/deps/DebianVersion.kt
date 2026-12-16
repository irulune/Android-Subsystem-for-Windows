package io.github.irulune.windroid.core.deps

/**
 * A Debian package version, ordered the way dpkg orders them: `[epoch:]upstream[-revision]`.
 * Two spellings that compare equal (such as `1.0` and `1.00`) are still different values here.
 */
class DebianVersion private constructor(
    val raw: String,
    private val epoch: Long,
    private val upstream: String,
    private val revision: String,
) : Comparable<DebianVersion> {

    override fun compareTo(other: DebianVersion): Int {
        if (epoch != other.epoch) return epoch.compareTo(other.epoch)
        val byUpstream = compareFragments(upstream, other.upstream)
        return if (byUpstream != 0) byUpstream else compareFragments(revision, other.revision)
    }

    /** Checks a relation such as `>= 1.2` or `<< 22`. A missing relation is always satisfied. */
    fun satisfies(operator: String?, bound: DebianVersion?): Boolean {
        if (operator == null || bound == null) return true
        val order = compareTo(bound)
        return when (operator) {
            "<<" -> order < 0
            "<=", "<" -> order <= 0 // dpkg reads the old "<" as "<="
            "=" -> order == 0
            ">=", ">" -> order >= 0
            ">>" -> order > 0
            else -> false
        }
    }

    override fun equals(other: Any?): Boolean = other is DebianVersion && raw == other.raw

    override fun hashCode(): Int = raw.hashCode()

    override fun toString(): String = raw

    companion object {
        fun parse(text: String): DebianVersion {
            val raw = text.trim()
            require(raw.isNotEmpty()) { "Empty version" }
            val colon = raw.indexOf(':')
            val epoch = if (colon > 0) {
                raw.substring(0, colon).toLongOrNull() ?: throw IllegalArgumentException("Bad epoch in version \"$raw\"")
            } else {
                0L
            }
            val rest = if (colon > 0) raw.substring(colon + 1) else raw
            val dash = rest.lastIndexOf('-')
            val upstream = if (dash >= 0) rest.substring(0, dash) else rest
            val revision = if (dash >= 0) rest.substring(dash + 1) else ""
            require(upstream.isNotEmpty()) { "Version \"$raw\" has no upstream part" }
            return DebianVersion(raw, epoch, upstream, revision)
        }

        fun parseOrNull(text: String): DebianVersion? = runCatching { parse(text) }.getOrNull()

        private fun isDigit(c: Char) = c in '0'..'9'

        private fun isLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'

        private fun order(c: Char?): Int = when {
            c == null || isDigit(c) -> 0
            isLetter(c) -> c.code
            c == '~' -> -1
            else -> c.code + 256
        }

        private fun compareFragments(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length || j < b.length) {
                var firstDifference = 0
                while ((i < a.length && !isDigit(a[i])) || (j < b.length && !isDigit(b[j]))) {
                    val ac = order(a.getOrNull(i))
                    val bc = order(b.getOrNull(j))
                    if (ac != bc) return ac - bc
                    i++
                    j++
                }
                while (i < a.length && a[i] == '0') i++
                while (j < b.length && b[j] == '0') j++
                while (i < a.length && isDigit(a[i]) && j < b.length && isDigit(b[j])) {
                    if (firstDifference == 0) firstDifference = a[i] - b[j]
                    i++
                    j++
                }
                if (i < a.length && isDigit(a[i])) return 1
                if (j < b.length && isDigit(b[j])) return -1
                if (firstDifference != 0) return firstDifference
            }
            return 0
        }
    }
}
