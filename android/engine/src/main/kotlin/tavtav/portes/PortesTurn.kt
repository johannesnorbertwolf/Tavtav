package tavtav.portes

/** One unfinished turn. Undo restores a whole gesture, including hits, dice and legal continuations. */
class PortesTurn(start: Position, val side: Side, die1: Int, die2: Int) {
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
