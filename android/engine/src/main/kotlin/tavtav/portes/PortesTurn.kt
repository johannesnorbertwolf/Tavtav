package tavtav.portes

/** A read-only view of one instant. The roll stays visible even on a forced pass.
 * Remaining options contain only playable dice. An overshoot may have two interpretations. */
@ConsistentCopyVisibility
data class TurnSnapshot internal constructor(
    val side: Side,
    val die1: Int,
    val die2: Int,
    val position: Position,
    val played: List<Step>,
    val remainingOptions: Set<List<Int>>,
    val legalSteps: Set<Step>,
    val canUndo: Boolean,
) {
    val complete: Boolean get() = legalSteps.isEmpty()
}

/** One unfinished turn. Serialize its actions on one owner and publish snapshots to observers. */
class PortesTurn(start: Position, val side: Side, private val die1: Int, private val die2: Int) {
    private data class Frame(val board: Position, val played: List<Step>, val routes: List<Route>)

    private val history = mutableListOf(Frame(start, emptyList(), start.generate(side, die1, die2, forSearch = false)))
    private val current get() = history.last()
    val position: Position get() = current.board
    val played: List<Step> get() = current.played.toList()
    val complete: Boolean get() = current.routes.isEmpty() || current.played.size == current.routes.first().dice.size
    val legalSteps: Set<Step> get() = current.routes.mapNotNullTo(linkedSetOf()) {
        it.play.steps.getOrNull(current.played.size)
    }

    // Overshooting can consume either die. Keep both interpretations until the next landing settles it.
    val remainingOptions: Set<List<Int>> get() = current.routes.mapTo(linkedSetOf()) {
        it.dice.drop(current.played.size).sorted()
    }

    fun snapshot() = TurnSnapshot(
        side, die1, die2, position, played, remainingOptions, legalSteps, canUndo = history.size > 1,
    )

    /** Shortest single-checker paths by source and destination, one per resulting position. */
    fun gestures(): Map<Int, Map<Int, List<List<Step>>>> {
        val frame = current
        val start = frame.played.size
        val options = linkedMapOf<Int, MutableMap<Int, MutableMap<Position, List<Step>>>>()
        for (route in frame.routes) {
            val steps = route.play.steps
            val first = steps.getOrNull(start) ?: continue
            val destinations = options.getOrPut(first.from) { linkedMapOf() }
            var board = frame.board
            var point = first.from
            for (index in start until steps.size) {
                val step = steps[index]
                if (step.from != point) break
                board = board.afterLegalStep(side, step)
                point = step.to

                val results = destinations.getOrPut(point) { linkedMapOf() }
                val length = index - start + 1
                val shortest = results.values.firstOrNull()?.size ?: length
                if (length < shortest) results.clear()
                if (length <= shortest) {
                    results.putIfAbsent(board, steps.subList(start, index + 1).toList())
                }
            }
        }
        return options.mapValues { (_, destinations) ->
            destinations.mapValues { (_, results) -> results.values.toList() }
        }
    }

    fun play(step: Step) = playGesture(listOf(step))

    /** A compound drag must specify its intermediate landings. Reject a bad suffix atomically. */
    fun playGesture(steps: List<Step>) {
        require(steps.isNotEmpty())
        var frame = current
        for (step in steps) {
            val index = frame.played.size
            val matches = frame.routes.filter { it.play.steps.getOrNull(index) == step }
            require(matches.isNotEmpty()) { "Illegal Portes step $step" }
            frame = Frame(frame.board.afterLegalStep(side, step), frame.played + step, matches)
        }
        history.add(frame)
    }

    fun undo(): Boolean {
        if (history.size == 1) return false
        history.removeAt(history.lastIndex)
        return true
    }
}
