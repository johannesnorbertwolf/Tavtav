package tavtav.portes

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PortesGestureTest {
    @Test fun doublesExposeEveryPrefixOfOneCheckersPath() {
        val start = Position(IntArray(26).apply { this[5] = 1; this[24] = -1 })
        val turn = PortesTurn(start, Side.WHITE, 2, 2)
        val path = listOf(Step(5, 7), Step(7, 9), Step(9, 11), Step(11, 13))
        val destinations = path.indices.associate { index ->
            path[index].to to listOf(path.take(index + 1))
        }
        assertEquals(mapOf(5 to destinations), turn.gestures())

        turn.playGesture(path.take(2))
        assertEquals(
            mapOf(9 to mapOf(11 to listOf(listOf(path[2])), 13 to listOf(path.drop(2)))),
            turn.gestures(),
        )
    }

    @Test fun directBearOffTakesPrecedenceOverAPathThroughAnotherPoint() {
        val start = Position(IntArray(26).apply { this[22] = 1; this[24] = 1; this[1] = -1 })
        val turn = PortesTurn(start, Side.WHITE, 2, 3)
        assertEquals(
            mapOf(24 to listOf(listOf(Step(22, 24))), 25 to listOf(listOf(Step(22, 25)))),
            turn.gestures().getValue(22),
        )
    }

    @Test fun equivalentDiceOrdersKeepTheFirstPath() {
        val start = Position(IntArray(26).apply { this[10] = 1; this[24] = -1 })
        val turn = PortesTurn(start, Side.WHITE, 4, 1)
        assertEquals(listOf(listOf(Step(10, 14), Step(14, 15))), turn.gestures()[10]?.get(15))
    }

    @Test fun distinctIntermediateHitsKeepBothPathsAndUndoRestoresTheOptions() {
        val start = Position(IntArray(26).apply { this[10] = 1; this[14] = -1; this[11] = -1 })
        val turn = PortesTurn(start, Side.WHITE, 4, 1)
        val viaFour = listOf(Step(10, 14), Step(14, 15))
        val viaOne = listOf(Step(10, 11), Step(11, 15))
        val opening = turn.gestures()
        assertEquals(listOf(viaFour, viaOne), opening[10]?.get(15))

        for ((path, untouchedBlot) in listOf(viaFour to 11, viaOne to 14)) {
            turn.playGesture(path)
            assertEquals(-1, turn.position[25])
            assertEquals(-1, turn.position[untouchedBlot])
            assertTrue(turn.gestures().isEmpty())
            assertTrue(turn.undo())
            assertEquals(start, turn.position)
            assertTrue(turn.played.isEmpty())
            assertEquals(opening, turn.gestures())
        }
    }

    @Test fun barPriorityKeepsIndependentEntriesOutOfTheSameGesture() {
        for (side in Side.entries) {
            val start = Position(IntArray(26).apply {
                this[side.bar] = 2 * side.direction
                this[12] = -side.direction
            })
            val turn = PortesTurn(start, side, 2, 3)
            val destinations = listOf(2, 3).associate { die ->
                val entry = side.bar + side.direction * die
                entry to listOf(listOf(Step(side.bar, entry)))
            }
            assertEquals(mapOf(side.bar to destinations), turn.gestures())
        }
    }

    @Test fun gameForwardsOptionsOnlyWhileATurnIsActive() {
        val store = object : PortesStore {
            override fun save(record: PortesRecord) = Unit
            override fun load(id: UUID): PortesRecord? = null
        }
        val game = PortesGame.start(store, Side.WHITE, null)
        assertTrue(game.gestures().isEmpty())

        game.roll { Roll(4, 3) }
        val opening = game.gestures()
        val path = opening.getValue(12).getValue(19).single()
        game.playGesture(path)
        assertTrue(game.gestures().isEmpty())
        assertTrue(game.undo())
        assertEquals(opening, game.gestures())
        game.playGesture(path)
        game.confirm()
        assertTrue(game.gestures().isEmpty())
    }
}
