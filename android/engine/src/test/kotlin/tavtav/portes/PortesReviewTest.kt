package tavtav.portes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class PortesReviewTest {
    private val model = PortesModel.load()

    @Test fun replayKeepsTheRecordedRouteAndAlternatesFromBlack() {
        val initial = Position.initial()
        val firstRoll = Roll(4, 3)
        val firstSteps = listOf(Step(13, 10), Step(10, 6))
        val firstResult = firstSteps.fold(initial) { board, step -> board.afterLegalStep(Side.BLACK, step) }
        val canonical = model.evaluateMoves(initial, Side.BLACK, 4, 3).single { it.play.result == firstResult }
        assertNotEquals(canonical.play.steps, firstSteps)

        val secondRoll = Roll(2, 1)
        val secondBest = checkNotNull(model.bestMove(firstResult, Side.WHITE, 2, 1))
        val record = listOf(CompletedTurn(firstRoll, firstSteps), CompletedTurn(secondRoll, secondBest.steps))

        val (first, second) = reviewPortes(Side.BLACK, record, model).toList()
        assertEquals(1, first.number)
        assertEquals(Side.BLACK, first.mover)
        assertEquals(initial, first.before)
        assertEquals(record[0], first.recorded)
        assertEquals(firstResult, first.after)
        assertEquals(canonical.score, first.playedScore)
        assertEquals((checkNotNull(first.best).score - canonical.score) * 4.0, first.expectedPointsLost)
        assertEquals(2, second.number)
        assertEquals(Side.WHITE, second.mover)
        assertEquals(firstResult, second.before)
        assertEquals(secondBest.result, second.after)
        assertEquals(0.0, second.expectedPointsLost)
        assertEquals(PortesMoveSeverity.SOUND, second.severity)
    }

    @Test fun blockedBarIsAConfirmedPassAndOnlyLegalOutcomeIsNotAMistake() {
        val blocked = Position(IntArray(26).apply { this[0] = 1; this[2] = -2; this[4] = -2 })
        val passed = reviewPortesTurn(8, blocked, Side.WHITE, CompletedTurn(Roll(2, 4), emptyList()), model)
        assertEquals(blocked, passed.after)
        assertNull(passed.best)
        assertNull(passed.playedScore)
        assertFalse(passed.hadChoice)
        assertEquals(PortesMoveSeverity.SOUND, passed.severity)

        val singleResult = Position(IntArray(26).apply { this[10] = 1; this[24] = -1 })
        val forced = reviewPortesTurn(9, singleResult, Side.WHITE,
            CompletedTurn(Roll(4, 1), listOf(Step(10, 11), Step(11, 15))), model)
        assertEquals(forced.after, checkNotNull(forced.best).play.result)
        assertFalse(forced.hadChoice)
        assertFalse(forced.isMistake)
        assertEquals(0.0, forced.expectedPointsLost)
    }

    @Test fun replayRejectsUnconfirmedAndIllegalTurns() {
        val roll = Roll(4, 3)
        for (steps in listOf(emptyList(), listOf(Step(13, 10)), listOf(Step(24, 23)))) {
            assertFailsWith<IllegalArgumentException> {
                reviewPortes(Side.BLACK, listOf(CompletedTurn(roll, steps)), model).toList()
            }
        }
    }

    @Test fun severityUsesExpectedPointLoss() {
        assertEquals(PortesMoveSeverity.SOUND, PortesMoveSeverity.classify(0.039))
        assertEquals(PortesMoveSeverity.INACCURACY, PortesMoveSeverity.classify(0.04))
        assertEquals(PortesMoveSeverity.INACCURACY, PortesMoveSeverity.classify(0.099))
        assertEquals(PortesMoveSeverity.MISTAKE, PortesMoveSeverity.classify(0.10))
        assertEquals(PortesMoveSeverity.MISTAKE, PortesMoveSeverity.classify(0.199))
        assertEquals(PortesMoveSeverity.BLUNDER, PortesMoveSeverity.classify(0.20))
    }
}
