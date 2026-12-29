package tavtav.portes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortesDrillTest {
    private val start = Position(IntArray(26).apply { this[10] = 1; this[14] = -1; this[11] = -1 })
    private val viaFour = listOf(Step(10, 14), Step(14, 15))
    private val viaOne = listOf(Step(10, 11), Step(11, 15))

    private fun exercise(otherScore: Double): PortesReviewedTurn {
        fun result(path: List<Step>) = path.fold(start) { board, step -> board.afterLegalStep(Side.WHITE, step) }
        val recorded = CompletedTurn(Roll(4, 1), viaOne)
        return PortesReviewedTurn(1, Side.WHITE, start, recorded, result(viaOne), listOf(
            PortesModel.Candidate(Play(viaFour, result(viaFour)), 0.80),
            PortesModel.Candidate(Play(viaOne, result(viaOne)), otherScore),
        ))
    }

    @Test fun drillKeepsDistinctMidpointHitsAndUndoesOneCompoundGesture() {
        val card = exercise(0.71)
        val drill = PortesDrill(card)
        assertTrue(card.isMistake)
        assertEquals(PortesMoveSeverity.BLUNDER, card.severity)
        assertEquals(listOf(viaFour, viaOne), drill.routes().getValue(10).getValue(15))
        assertFailsWith<IllegalStateException> { drill.submit() }

        drill.play(viaOne)
        assertEquals(card.after, drill.position)
        assertEquals(listOf(viaOne), drill.gesturesPlayed)
        drill.undo()
        assertEquals(start, drill.position)
        assertTrue(drill.gesturesPlayed.isEmpty())
        assertFalse(drill.snapshot.canUndo)

        drill.play(viaOne)
        drill.submit()
        assertEquals(PortesDrillGrade.TRY_AGAIN, drill.grade)
        assertTrue(drill.routes().isEmpty())
        drill.undo()
        assertEquals(card.after, drill.position)
        drill.showSolution()
        assertEquals(checkNotNull(card.best).play.result, drill.position)
        assertEquals(card.after, drill.snapshot.position)
        assertFalse(drill.editing)

        drill.retry()
        assertTrue(drill.editing)
        assertFalse(drill.showingSolution)
        assertNull(drill.grade)
        assertEquals(start, drill.position)
        assertTrue(drill.gesturesPlayed.isEmpty())
        viaFour.forEach { drill.play(listOf(it)) }
        drill.submit()
        assertEquals(PortesDrillGrade.BEST, drill.grade)
        assertEquals(viaOne, card.recorded.steps)
        assertEquals(-1, card.after[14])
    }

    @Test fun distinctOutcomesUseTheScoreGapForFeedback() {
        for ((score, expected) in listOf(
            0.80 to PortesDrillGrade.BEST,
            0.78 to PortesDrillGrade.GOOD,
            0.73 to PortesDrillGrade.CLOSE,
            0.71 to PortesDrillGrade.TRY_AGAIN,
        )) {
            val drill = PortesDrill(exercise(score))
            drill.play(viaOne)
            drill.submit()
            assertEquals(expected, drill.grade, "score = $score")
        }
    }
}
