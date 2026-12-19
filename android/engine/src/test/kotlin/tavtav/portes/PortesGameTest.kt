package tavtav.portes

import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.*

class PortesGameTest {
    private val directory = createTempDirectory("portes-games").toFile()
    private val files = PortesFiles(directory)

    @AfterTest fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun reload(game: PortesGame) =
        assertNotNull(PortesGame.resume(PortesFiles(directory), game.record.id))

    @Test fun onlyConfirmedGesturesSurviveRestart() {
        val game = PortesGame.start(files, Side.WHITE, null)
        assertNull(game.currentTurn)
        game.roll { Roll(4, 3) }
        game.playGesture(listOf(Step(1, 5)))
        assertTrue(game.currentTurn!!.canUndo)
        val resumed = reload(game)
        assertEquals(Position.initial(), resumed.position)
        assertEquals(Roll(4, 3), resumed.record.pending)
        assertFalse(resumed.currentTurn!!.canUndo)
        assertEquals(setOf(listOf(3, 4)), resumed.currentTurn!!.remainingOptions)
        assertFailsWith<IllegalStateException> { resumed.roll() }
        assertFailsWith<IllegalStateException> { resumed.confirm() }

        val order = listOf(Step(1, 4), Step(1, 5))
        resumed.playGesture(order)
        assertTrue(resumed.currentTurn!!.complete)
        assertEquals(Position.initial(), reload(resumed).position, "Awaiting Done")
        resumed.confirm()
        val committed = reload(resumed)
        assertEquals(resumed.position, committed.position)
        assertEquals(order, committed.record.plies.single().steps)
        assertEquals(Side.BLACK, committed.record.mover)
        assertNull(committed.record.pending)
        assertNull(committed.currentTurn)
        assertEquals(1, files.history().size)
    }

    @Test fun failedRollOrConfirmationCanBeRetriedWithoutRedrawingOrDuplicatingMoves() {
        var failWrites = false
        val flaky = object : PortesStore by files {
            override fun save(record: PortesRecord) {
                if (failWrites) throw IOException("Storage unavailable")
                files.save(record)
            }
        }
        val game = PortesGame.start(flaky, Side.WHITE, null)
        failWrites = true
        assertFailsWith<IOException> { game.roll { Roll(4, 3) } }
        assertNull(game.currentTurn)
        assertNull(reload(game).record.pending)
        failWrites = false
        assertEquals(Roll(4, 3), game.roll { fail("Unexpected reroll") })
        game.playGesture(listOf(Step(1, 5), Step(1, 4)))
        failWrites = true
        assertFailsWith<IOException> { game.confirm() }
        assertTrue(game.currentTurn!!.complete)
        assertEquals(Roll(4, 3), reload(game).record.pending)
        assertTrue(game.record.plies.isEmpty())
        failWrites = false
        game.confirm()
        assertEquals(1, reload(game).record.plies.size)
        assertFailsWith<IllegalStateException> { game.confirm() }
    }

    @Test fun savedComputerTurnAndFinalScoreAreReplayable() {
        val model = PortesModel.load()
        val random = Random(379)
        var game = PortesGame.start(files, Side.BLACK, Side.BLACK)
        repeat(512) { index ->
            val dice = game.roll { Roll.draw(random) }
            if (index == 0) game = reload(game)
            val steps = if (game.isComputerTurn) {
                game.computerPlay(model)
            } else {
                model.bestMove(game.position, game.record.mover, dice.die1, dice.die2)?.steps.orEmpty()
            }
            if (steps.isNotEmpty()) game.playGesture(steps)
            game.confirm()
            if (game.record.winner != null) {
                val restored = reload(game)
                assertEquals(game.record, restored.record)
                assertEquals(game.position, restored.position)
                assertEquals(game.position.points, restored.record.points)
                assertTrue(restored.record.points in 1..2)
                assertFalse(restored.isComputerTurn)
                assertFailsWith<IllegalStateException> { restored.roll() }
                assertEquals(listOf(game.record), files.history())
                return
            }
        }
        fail("No result after 512 turns")
    }

    @Test fun unreadableOrNewerGamesArePreservedWithoutHidingOtherGames() {
        val first = PortesRecord(UUID.randomUUID(), 1L, Side.BLACK, null)
        val second = first.copy(id = UUID.randomUUID(), startedAtMillis = 2L)
        val other = first.copy(id = UUID.randomUUID(), startedAtMillis = 3L)
        listOf(second, first, other).forEach(files::save)
        assertEquals(listOf(other, second, first), files.history())
        val target = File(directory, "${other.id}.json")
        val original = target.readText()
        for (invalid in listOf(
            original.replace("\"version\":1", "\"version\":2"),
            original.replace(other.id.toString(), UUID.randomUUID().toString()),
            original.replace("\"plies\":[]", "\"plies\":[null]"),
            original.replace("\"points\":0", "\"points\":0.1"),
            original.take(9), "",
        )) {
            target.writeText(invalid)
            assertFailsWith<IOException> { files.load(other.id) }
            assertFailsWith<IOException> { files.save(other) }
            assertEquals(invalid, target.readText())
            assertEquals(listOf(second, first), files.history())
        }
        assertNull(files.load(UUID.randomUUID()))
        assertEquals(3, directory.listFiles()!!.size)
    }

    @Test fun impossibleTurnsAndIncorrectResultsCannotBeResumed() {
        val base = PortesRecord(UUID.randomUUID(), 1L, Side.WHITE, Side.BLACK)
        for (bad in listOf(
            base.copy(plies = listOf(CompletedTurn(Roll(4, 3), emptyList()))),
            base.copy(plies = listOf(CompletedTurn(Roll(4, 3), listOf(Step(1, 5))))),
            base.copy(plies = listOf(CompletedTurn(Roll(4, 3), listOf(Step(9, 8))))),
            base.copy(winner = Side.BLACK, points = 2),
        )) {
            assertFailsWith<IllegalArgumentException> { PortesGame.replay(bad) }
        }
    }
}
