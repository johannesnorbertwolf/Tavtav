package tavtav.portes

import kotlin.math.max

enum class PortesDrillGrade { BEST, GOOD, CLOSE, TRY_AGAIN }

class PortesDrill(val review: PortesReviewedTurn) {
    private val best = requireNotNull(review.best)
    private var turn = review.newTurn()
    private val built = mutableListOf<List<Step>>()

    val gesturesPlayed: List<List<Step>> get() = built.toList()
    /** The attempt stays available when the displayed position is the solution. */
    val snapshot get() = turn.snapshot()
    val position get() = if (showingSolution) best.play.result else turn.position
    val editing get() = grade == null && !showingSolution
    var grade: PortesDrillGrade? = null
        private set
    var showingSolution = false
        private set

    fun routes(): Map<Int, Map<Int, List<List<Step>>>> =
        if (editing) turn.gestures() else emptyMap()

    fun play(steps: List<Step>) {
        check(editing)
        turn.playGesture(steps)
        built.add(steps.toList())
    }

    fun undo() {
        if (editing && turn.undo()) built.removeAt(built.lastIndex)
    }

    fun submit() {
        check(editing && turn.complete)
        val gap = best.score - review.score(turn.position)
        // These are the iOS drill's tolerances in raw model units.
        grade = when {
            gap < 0.001 -> PortesDrillGrade.BEST
            gap <= max(0.01, best.score * 0.03) -> PortesDrillGrade.GOOD
            gap <= max(0.04, best.score * 0.10) -> PortesDrillGrade.CLOSE
            else -> PortesDrillGrade.TRY_AGAIN
        }
    }

    fun retry() {
        turn = review.newTurn()
        built.clear()
        grade = null
        showingSolution = false
    }

    fun showSolution() {
        showingSolution = true
    }
}
