package tavtav.portes

private const val POINT_WIDTH = 16
private const val BAR_OFFSET = 24 * POINT_WIDTH
private const val OFF_OFFSET = BAR_OFFSET + 10
private const val SMART_OFFSET = OFF_OFFSET + 2
private const val INPUT_SIZE = SMART_OFFSET + 18

/** Encodes a Portes position for the player on roll using the Python portes_v1 layout. */
fun encodePortes(position: Position, side: Side): FloatArray {
    // Each side's indices are pips to bear off. Index 25 is its bar.
    val white = IntArray(26) { position[25 - it].coerceAtLeast(0) }
    val black = IntArray(26) { (-position[it]).coerceAtLeast(0) }
    val own = if (side == Side.WHITE) white else black
    val opponent = if (side == Side.WHITE) black else white

    val encoded = FloatArray(INPUT_SIZE)
    for (point in 1..24) {
        val offset = (point - 1) * POINT_WIDTH
        val count = if (own[point] > 0) {
            encoded[offset] = 1f
            own[point]
        } else {
            opponent[25 - point]
        }
        encoded.fill(1f, offset + 1, offset + 1 + count)
    }

    encodeBar(encoded, BAR_OFFSET, own[25])
    encodeBar(encoded, BAR_OFFSET + 5, opponent[25])
    encoded[OFF_OFFSET] = position.off(side) / 15f
    encoded[OFF_OFFSET + 1] = position.off(side.opponent) / 15f

    val a = sideFeatures(own, opponent)
    val b = sideFeatures(opponent, own)
    val s = SMART_OFFSET
    encoded[s] = a.pips / 375f
    encoded[s + 1] = b.pips / 375f
    encoded[s + 2] = (0.5 + (b.pips - a.pips) / 750.0).toFloat()
    encoded[s + 3] = a.blots / 15f
    encoded[s + 4] = b.blots / 15f
    encoded[s + 5] = a.made / 7f
    encoded[s + 6] = b.made / 7f
    encoded[s + 7] = a.longestPrime / 7f
    encoded[s + 8] = b.longestPrime / 7f
    encoded[s + 9] = a.homeMade / 6f
    encoded[s + 10] = b.homeMade / 6f
    encoded[s + 11] = a.back / 15f
    encoded[s + 12] = b.back / 15f
    encoded[s + 13] = own[25] / 15f
    encoded[s + 14] = opponent[25] / 15f
    encoded[s + 15] = if (a.highest + b.highest < 25) 1f else 0f
    encoded[s + 16] = a.exposed / 15f
    encoded[s + 17] = b.exposed / 15f
    return encoded
}

private fun encodeBar(encoded: FloatArray, offset: Int, count: Int) {
    encoded.fill(1f, offset, offset + minOf(count, 4))
    encoded[offset + 4] = (count - 4).coerceAtLeast(0) / 11f
}

private data class SideFeatures(
    val pips: Int,
    val blots: Int,
    val made: Int,
    val longestPrime: Int,
    val homeMade: Int,
    val back: Int,
    val exposed: Int,
    val highest: Int,
)

private fun sideFeatures(own: IntArray, opponent: IntArray): SideFeatures {
    var pips = own[25] * 25
    var blots = 0
    var made = 0
    var longestPrime = 0
    var homeMade = 0
    var back = 0
    var exposed = 0
    var highest = 0
    var run = 0
    for (point in 1..24) {
        val count = own[point]
        pips += count * point
        if (count > 0) highest = point
        if (point >= 19) back += count
        if (count >= 2) {
            made++
            if (point <= 6) homeMade++
            run++
            longestPrime = maxOf(longestPrime, run)
        } else {
            run = 0
            if (count == 1) {
                blots++
                // In opponent coordinates the blot is at 25 - point. The bar can hit it too.
                val firstAttacker = 26 - point
                val lastAttacker = minOf(firstAttacker + 5, 25)
                if ((firstAttacker..lastAttacker).any { opponent[it] > 0 }) exposed++
            }
        }
    }
    if (own[25] > 0) highest = 25
    return SideFeatures(pips, blots, made, longestPrime, homeMade, back, exposed, highest)
}
