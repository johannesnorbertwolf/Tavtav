package tavtav.portes

import kotlin.test.*

class PortesTurnTest {
    private val midpoint = Position(IntArray(26).apply {
        this[5] = 1; this[8] = 1; this[24] = 13
        this[13] = -2; this[1] = -13
    })

    @Test fun reattachingMidTurnGetsOneConsistentSnapshot() {
        val turn = PortesTurn(midpoint, Side.WHITE, 2, 3)
        val opening = turn.snapshot()
        turn.play(Step(8, 10))
        val reattached = turn.snapshot()
        assertEquals(1, reattached.position[10])
        assertEquals(0, reattached.position[8])
        assertEquals(listOf(Step(8, 10)), reattached.played)
        assertEquals(setOf(listOf(3)), reattached.remainingOptions)
        assertTrue(Step(5, 8) in reattached.legalSteps)
        assertTrue(reattached.canUndo)
        assertFalse(reattached.complete)

        assertTrue(turn.undo())
        assertEquals(opening, turn.snapshot())
        assertFalse(opening.canUndo)
        assertEquals(0, reattached.position[8], "Undo cannot change an earlier snapshot")
        assertEquals(listOf(Step(8, 10)), reattached.played)
    }

    @Test fun drillAndGameAreIndependentEvenFromTheSamePosition() {
        val game = PortesTurn(midpoint, Side.WHITE, 2, 3)
        val drill = PortesTurn(midpoint, Side.WHITE, 2, 3)
        game.play(Step(8, 10))
        val gameState = game.snapshot()
        drill.playGesture(listOf(Step(5, 8), Step(8, 10)))
        assertTrue(drill.snapshot().complete)
        assertTrue(drill.undo())
        assertFalse(drill.snapshot().canUndo)
        assertEquals(gameState, game.snapshot())
    }

    @Test fun eitherMoveOrderSurvivesPlayUndoAndReplay() {
        val reverse = listOf(Step(8, 10), Step(5, 8))
        val turn = PortesTurn(midpoint, Side.WHITE, 2, 3)
        val choices = turn.legalSteps
        turn.play(reverse.first())
        assertEquals(0, turn.position[8])
        assertEquals(setOf(listOf(3)), turn.remainingOptions)
        assertTrue(reverse.last() in turn.legalSteps)
        assertTrue(turn.undo())
        assertEquals(midpoint, turn.position)
        assertEquals(choices, turn.legalSteps)
        assertEquals(setOf(listOf(2, 3)), turn.remainingOptions)
        assertFalse(turn.undo())
        for (step in reverse) turn.play(step)
        assertTrue(turn.complete)
        assertEquals(reverse, turn.played)
        val forward = PortesTurn(midpoint, Side.WHITE, 2, 3)
        for (step in reverse.reversed()) forward.play(step)
        assertEquals(turn.position, forward.position)
        assertEquals(reverse.reversed(), forward.played)
        assertEquals(1, midpoint.searchMoves(Side.WHITE, 2, 3).count { it.result == turn.position })
    }

    @Test fun compoundHitUndoesAsOneActionAndBadSuffixDoesNothing() {
        val start = Position(IntArray(26).apply { this[10] = 1; this[14] = -1 })
        val turn = PortesTurn(start, Side.WHITE, 4, 1)
        assertFailsWith<IllegalArgumentException> { turn.playGesture(listOf(Step(10,14), Step(14,17))) }
        assertEquals(start, turn.position)
        assertFalse(turn.undo())
        turn.playGesture(listOf(Step(10,14), Step(14,15)))
        assertEquals(-1, turn.position[25])
        assertTrue(turn.undo())
        assertEquals(start, turn.position)
        assertFalse(turn.undo())
    }

    @Test fun barEntryTakesPriorityAndHigherDieWinsWhenOnlyOneFits() {
        val start = Position(IntArray(26).apply { this[0] = 1; this[24] = 14; this[5] = -2 })
        val turn = PortesTurn(start, Side.WHITE, 2, 3)
        assertEquals(setOf(Step(0, 3)), turn.legalSteps)
        turn.play(Step(0, 3))
        assertTrue(turn.complete)
        assertTrue(turn.undo())
        assertEquals(1, turn.position[0])
    }

    @Test fun aBlockedRollIsAPass() {
        val start = Position(IntArray(26).apply { this[25] = -1; this[19] = 2; this[24] = 2 })
        val turn = PortesTurn(start, Side.BLACK, 1, 6)
        assertTrue(turn.complete)
        assertTrue(turn.legalSteps.isEmpty())
        val passed = turn.snapshot()
        assertEquals(1 to 6, passed.die1 to passed.die2)
        assertTrue(passed.complete)
        assertFalse(passed.canUndo)
        assertFailsWith<IllegalArgumentException> { turn.play(Step(25, 19)) }
    }

    @Test fun bearingOffPreservesBothDieChoicesAndTheOtherBar() {
        val start = Position(IntArray(26).apply { this[21] = 1; this[22] = 1; this[25] = -1 })
        val turn = PortesTurn(start, Side.WHITE, 4, 6)
        turn.play(Step(21, 25))
        assertEquals(setOf(listOf(4), listOf(6)), turn.remainingOptions)
        assertEquals(-1, turn.position[25])
        turn.play(Step(22, 25))
        assertEquals(Side.WHITE, turn.position.winner)
        assertEquals(1, turn.position.points)
    }

    @Test fun doublesCanStartWithTheNearerChecker() {
        val turn = PortesTurn(midpoint, Side.WHITE, 1, 1)
        turn.play(Step(8,9))
        turn.play(Step(5,6))
        assertEquals(setOf(listOf(1,1)), turn.remainingOptions)
    }
}
