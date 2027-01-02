package tavtav.portes

enum class Side(val direction: Int, val bar: Int, val tray: Int) {
    WHITE(1, 0, 25), BLACK(-1, 25, 0);

    val opponent: Side get() = if (this == WHITE) BLACK else WHITE

    // Visit sources farthest from the tray first, as in the Python search.
    internal val sources get() = if (this == WHITE) 1..24 else 24 downTo 1
}

data class Step(val from: Int, val to: Int)

/** Signed slots match domain/portes_board.py. The two end slots hold only bars.
 * Each side's absent checkers have been borne off. */
class Position(slots: IntArray) {
    private val counts = slots.copyOf()

    init {
        require(counts.size == 26 && counts[0] >= 0 && counts[25] <= 0)
        require(counts.all { it in -15..15 })
        require(off(Side.WHITE) >= 0 && off(Side.BLACK) >= 0)
    }

    operator fun get(index: Int): Int = counts[index]

    fun off(side: Side): Int = 15 - counts.sumOf { (it * side.direction).coerceAtLeast(0) }

    val winner: Side? get() = Side.entries.firstOrNull { off(it) == 15 }

    val points: Int get() = winner?.let { if (off(it.opponent) == 0) 2 else 1 } ?: 0

    override fun equals(other: Any?) = other is Position && counts.contentEquals(other.counts)
    override fun hashCode() = counts.contentHashCode()

    internal fun afterLegalStep(side: Side, step: Step): Position {
        val next = counts.copyOf()
        next[step.from] -= side.direction
        if (step.to != side.tray) {
            if (next[step.to] == -side.direction) {
                next[side.opponent.bar] -= side.direction
                next[step.to] = 0
            }
            next[step.to] += side.direction
        }
        return Position(next)
    }

    internal fun steps(side: Side, die: Int): List<Step> {
        val sign = side.direction
        if (counts[side.bar] != 0) {
            val entry = side.bar + sign * die
            return if (counts[entry] * sign >= -1) listOf(Step(side.bar, entry)) else emptyList()
        }
        val sources = side.sources.filter { counts[it] * sign > 0 }
        val farthest = sources.firstOrNull() ?: return emptyList()
        val allHome = (side.tray - farthest) * sign <= 6
        return sources.mapNotNull { from ->
            val to = from + sign * die
            when {
                to in 1..24 -> if (counts[to] * sign >= -1) Step(from, to) else null
                allHome && (to == side.tray || from == farthest) -> Step(from, side.tray)
                else -> null
            }
        }
    }

    companion object {
        fun initial() = Position(IntArray(26).apply {
            this[1] = 2
            this[12] = 5
            this[17] = 3
            this[19] = 5
            this[24] = -2
            this[13] = -5
            this[8] = -3
            this[6] = -5
        })
    }
}

/** A search result contains the actual landing sequence, including intermediate hits. */
data class Play(val steps: List<Step>, val result: Position)

/** Search keeps the first route to each distinct board, in Python generator order. */
fun Position.searchMoves(side: Side, die1: Int, die2: Int): List<Play> =
    generate(side, die1, die2, forSearch = true).map { it.play }

internal data class Route(val play: Play, val dice: List<Int>)

/** Retain maximal plays, preferring the higher die when only one can be used.
 * Filter before merging positions: two different dice can bear off the same checker. */
internal fun Position.generate(side: Side, die1: Int, die2: Int, forSearch: Boolean): List<Route> {
    require(die1 in 1..6 && die2 in 1..6)
    if (winner != null) return emptyList()
    val doubles = die1 == die2
    val paths = mutableListOf<Route>()
    val seen = mutableSetOf<Position>()
    val prefix = mutableListOf<Step>()
    var longest = 0
    var requiredSingle = 0

    fun visit(board: Position, order: List<Int>) {
        val n = prefix.size
        val next = if (n == order.size) emptyList() else board.steps(side, order[n])
        if (next.isNotEmpty()) {
            for (step in next) {
                // In search, independent doubles commute. Players may choose either order.
                if (forSearch && doubles && n > 0 &&
                    (step.from - prefix.last().from) * side.direction < 0) continue
                prefix.add(step)
                visit(board.afterLegalStep(side, step), order)
                prefix.removeAt(n)
            }
            return
        }
        if (n == 0 || n < longest || (n == 1 && order.first() < requiredSingle)) return
        if (n > longest || (n == 1 && order.first() > requiredSingle)) {
            paths.clear()
            seen.clear()
            longest = n
            requiredSingle = if (n == 1) order.first() else 0
        }
        if (!forSearch || seen.add(board)) {
            paths.add(Route(Play(prefix.toList(), board), order.take(n)))
        }
    }

    if (doubles) {
        visit(this, List(4) { die1 })
    } else {
        visit(this, listOf(die1, die2))
        visit(this, listOf(die2, die1))
    }
    return paths
}
