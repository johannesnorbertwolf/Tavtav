package tavtav.portes

enum class PortesMoveSeverity {
    SOUND, INACCURACY, MISTAKE, BLUNDER;

    companion object {
        // Portes maps the raw value gap onto four expected game points.
        // iOS uses equivalent loss thresholds of 2, 5 and 10 percentage points.
        internal fun classify(loss: Double): PortesMoveSeverity = when {
            loss + 0.000002 >= 0.20 -> BLUNDER
            loss + 0.000002 >= 0.10 -> MISTAKE
            loss + 0.000002 >= 0.04 -> INACCURACY
            else -> SOUND
        }
    }
}

class PortesReviewedTurn internal constructor(
    val number: Int,
    val mover: Side,
    val before: Position,
    val recorded: CompletedTurn,
    val after: Position,
    candidates: List<PortesModel.Candidate>,
) {
    val best = candidates.maxByOrNull { it.score }
    // Interactive turns may use a different landing order to reach a search result.
    private val scores = candidates.associate { it.play.result to it.score }
    val playedScore = best?.let { score(after) }
    val expectedPointsLost = if (best != null && playedScore != null) {
        (best.score - playedScore).coerceAtLeast(0.0) * 4.0
    } else 0.0
    val hadChoice = scores.size > 1
    val severity = if (hadChoice) PortesMoveSeverity.classify(expectedPointsLost) else PortesMoveSeverity.SOUND
    val isMistake get() = severity >= PortesMoveSeverity.MISTAKE

    internal fun score(position: Position): Double =
        checkNotNull(scores[position]) { "Missing Portes score for a legal outcome" }

    internal fun newTurn() = PortesTurn(before, mover, recorded.roll.die1, recorded.roll.die2)
}

/** Replay every confirmed turn, including passes. Consume on a worker thread. */
fun reviewPortes(
    starter: Side,
    plies: List<CompletedTurn>,
    model: PortesModel,
): Sequence<PortesReviewedTurn> = sequence {
    var position = Position.initial()
    var mover = starter
    for ((index, recorded) in plies.withIndex()) {
        val review = reviewPortesTurn(index + 1, position, mover, recorded, model)
        yield(review)
        position = review.after
        mover = mover.opponent
    }
}

internal fun reviewPortesTurn(
    number: Int,
    before: Position,
    mover: Side,
    recorded: CompletedTurn,
    model: PortesModel,
): PortesReviewedTurn {
    require(before.winner == null) { "Turn after game over" }
    val (die1, die2) = recorded.roll
    val turn = PortesTurn(before, mover, die1, die2)
    for (step in recorded.steps) turn.play(step)
    require(turn.complete) { "Incomplete recorded turn" }
    val candidates = model.evaluateMoves(before, mover, die1, die2)
    check(candidates.isEmpty() == recorded.steps.isEmpty()) { "Search and replay disagree on a forced pass" }
    return PortesReviewedTurn(number, mover, before, recorded, turn.position, candidates)
}
