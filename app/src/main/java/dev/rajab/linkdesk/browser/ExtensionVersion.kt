package dev.rajab.linkdesk.browser

/** Extension version numbers, such as uBlock Origin's "1.77.4" or a development "1.78.1b3". */
internal object ExtensionVersion {
    /** Whether [candidate] is a later version than [current]; a missing or unreadable [current] is older than anything. */
    fun isNewer(candidate: String, current: String?): Boolean {
        if (current.isNullOrBlank()) return true
        return compare(candidate, current) > 0
    }

    /**
     * Compares part by part, numerically; a part with letters after its number ("1b3") comes
     * before the plain number ("1"), as a beta comes before its release.
     */
    fun compare(a: String, b: String): Int {
        val left = a.trim().split('.')
        val right = b.trim().split('.')
        for (i in 0 until maxOf(left.size, right.size)) {
            val result = comparePart(left.getOrElse(i) { "0" }, right.getOrElse(i) { "0" })
            if (result != 0) return result
        }
        return 0
    }

    private fun comparePart(a: String, b: String): Int {
        val (numberA, restA) = split(a)
        val (numberB, restB) = split(b)
        if (numberA != numberB) return numberA.compareTo(numberB)
        return when {
            restA == restB -> 0
            restA.isEmpty() -> 1
            restB.isEmpty() -> -1
            else -> {
                val (letters, suffixA) = restA.partition { !it.isDigit() }
                val (otherLetters, suffixB) = restB.partition { !it.isDigit() }
                letters.compareTo(otherLetters).takeIf { it != 0 }
                    ?: (suffixA.toLongOrNull() ?: 0).compareTo(suffixB.toLongOrNull() ?: 0)
            }
        }
    }

    private fun split(part: String): Pair<Long, String> {
        val digits = part.takeWhile(Char::isDigit)
        return (digits.toLongOrNull() ?: 0) to part.substring(digits.length)
    }
}
