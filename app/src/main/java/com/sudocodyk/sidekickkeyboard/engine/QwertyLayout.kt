package com.sudocodyk.sidekickkeyboard.engine

import kotlin.math.hypot

/**
 * Physical QWERTY key positions tuned for Unihertz Titan 2 Elite's 3-row letter grid.
 * Used to give lower substitution penalties for physically adjacent keys (e.g., b/n, e/r, a/s).
 */
object QwertyLayout {
    private val coords: Map<Char, Pair<Double, Double>> = mapOf(
        'q' to (0.0 to 0.0), 'w' to (1.0 to 0.0), 'e' to (2.0 to 0.0), 'r' to (3.0 to 0.0),
        't' to (4.0 to 0.0), 'y' to (5.0 to 0.0), 'u' to (6.0 to 0.0), 'i' to (7.0 to 0.0),
        'o' to (8.0 to 0.0), 'p' to (9.0 to 0.0),
        'a' to (0.35 to 1.0), 's' to (1.35 to 1.0), 'd' to (2.35 to 1.0), 'f' to (3.35 to 1.0),
        'g' to (4.35 to 1.0), 'h' to (5.35 to 1.0), 'j' to (6.35 to 1.0), 'k' to (7.35 to 1.0),
        'l' to (8.35 to 1.0),
        'z' to (0.85 to 2.0), 'x' to (1.85 to 2.0), 'c' to (2.85 to 2.0), 'v' to (3.85 to 2.0),
        'b' to (4.85 to 2.0), 'n' to (5.85 to 2.0), 'm' to (6.85 to 2.0),
    )

    fun distance(a: Char, b: Char): Double {
        val ca = coords[a] ?: return 10.0
        val cb = coords[b] ?: return 10.0
        return hypot(ca.first - cb.first, ca.second - cb.second)
    }

    private val nearKeys: Map<Char, String> = coords.keys.associateWith { a ->
        coords.keys.filter { b -> areAdjacentKeys(a, b) }.joinToString("")
    }

    fun nearKeys(c: Char): String = nearKeys[c] ?: ""

    /** Keys directly above or below each other on the compact physical keyboard. */
    fun areVerticalNeighbors(a: Char, b: Char): Boolean {
        if (a == b) return false
        val ca = coords[a] ?: return false
        val cb = coords[b] ?: return false
        return kotlin.math.abs(ca.second - cb.second) == 1.0 &&
            kotlin.math.abs(ca.first - cb.first) <= 0.55
    }

    fun substitutionCost(a: Char, b: Char): Double {
        if (a == b) return 0.0
        val ca = coords[a] ?: return 1.0
        val cb = coords[b] ?: return 1.0
        val dist = hypot(ca.first - cb.first, ca.second - cb.second)
        return when {
            areVerticalNeighbors(a, b) -> 0.40
            dist <= 1.15 -> 0.45
            dist <= 1.55 -> 0.65
            else -> 1.0
        }
    }

    fun weightedDistance(typed: String, candidate: String): Double {
        val m = typed.length
        val n = candidate.length
        if (m == 0) return n.toDouble()
        if (n == 0) return m.toDouble()

        val dp = Array(m + 1) { DoubleArray(n + 1) }
        for (i in 0..m) dp[i][0] = i * 0.90
        for (j in 0..n) dp[0][j] = j * 0.90

        for (i in 1..m) {
            val tc = typed[i - 1]
            for (j in 1..n) {
                val cc = candidate[j - 1]
                val delCost = if (i > 1 && typed[i - 2] == tc) 0.45 else 0.90
                val insCost = if (j > 1 && candidate[j - 2] == cc) 0.50 else 0.90
                val subCost = substitutionCost(tc, cc)

                var best = minOf(
                    dp[i - 1][j] + delCost,
                    dp[i][j - 1] + insCost,
                    dp[i - 1][j - 1] + subCost,
                )

                if (i > 1 && j > 1 && tc == candidate[j - 2] && typed[i - 2] == cc && tc != cc) {
                    best = minOf(best, dp[i - 2][j - 2] + 0.55)
                }
                dp[i][j] = best
            }
        }
        return dp[m][n]
    }

    /** True when two distinct letter keys are neighbours on the QWERTY grid (incl. diagonals). */
    fun areAdjacentKeys(a: Char, b: Char): Boolean {
        if (a == b) return false
        val ca = coords[a] ?: return false
        val cb = coords[b] ?: return false
        return hypot(ca.first - cb.first, ca.second - cb.second) <= 1.55
    }
}
