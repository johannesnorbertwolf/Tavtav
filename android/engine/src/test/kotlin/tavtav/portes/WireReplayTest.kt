package tavtav.portes

import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class WireReplayTest {
    private val gson = Gson()

    // Test-only DTOs for the OnlineMatchPayload fixture. Gson omits nullable keys.
    private data class Payload(
        val schemaVersion: Int?,
        val targetWins: Int?,
        val startingPlayer: String,
        val colorByPlayerID: Map<String, String>,
        val games: List<GameLog>?,
        val variant: String?,
        val plies: List<Ply>? = null,
        val liveTurn: LiveTurn? = null,
        val diceHandicap: DiceHandicap? = null,
        val loserStarts: Boolean? = null,
    )

    private data class GameLog(
        val plies: List<Ply>,
        val winnerRaw: String? = null,
        val drawn: Boolean? = null,
        val points: Int? = null,
        val resigned: Boolean? = null,
    )

    private data class Ply(
        val die1: Int,
        val die2: Int,
        val halfMoves: List<List<Int>>,
        val weighted: Int? = null,
        val autoplayed: Boolean? = null,
    )

    private data class LiveTurn(
        val gameIndex: Int,
        val plyIndex: Int,
        val player: String,
        val die1: Int,
        val die2: Int,
        val halfMoves: List<List<Int>>,
        val seq: Int,
    )

    private data class DiceHandicap(val whiteLevel: Int, val rev: Int, val by: String?)
    private data class Snapshot(val slots: List<Int>, val whiteOff: Int, val blackOff: Int)

    private fun decode(json: String): Payload {
        val wire = gson.fromJson(json, Payload::class.java)
        val version = wire.schemaVersion ?: 1
        require(version <= 2) { "Unsupported schema version $version" }
        return wire.copy(
            schemaVersion = version,
            targetWins = if (wire.games == null) 1 else (wire.targetWins ?: 1).coerceAtLeast(1),
            variant = wire.variant ?: "plakoto",
            games = wire.games?.ifEmpty { listOf(GameLog(emptyList())) }
                ?: listOf(GameLog(wire.plies.orEmpty())),
            plies = null,
            loserStarts = wire.loserStarts?.takeIf { it },
        )
    }

    @Test
    fun localPortesRoundTrip() {
        val (payload, positions) = makeGame()
        val decoded = decode(gson.toJson(payload))
        assertEquals(payload, decoded)
        checkReplay(decoded, positions)
    }

    @Test
    fun v1Defaults() {
        val payload = decode(
            """
            {"startingPlayer":"W","colorByPlayerID":{"host":"W","guest":"B"},
             "plies":[{"die1":3,"die2":5,"halfMoves":[[1,4],[1,6]]}]}
            """.trimIndent(),
        )
        assertEquals(1, payload.schemaVersion)
        assertEquals(1, payload.targetWins)
        assertEquals("plakoto", payload.variant)
        assertEquals("W", payload.startingPlayer)
        assertEquals("B", payload.colorByPlayerID["guest"])
        assertFalse(payload.loserStarts ?: false)
        assertNull(payload.liveTurn)
        assertNull(payload.diceHandicap)
        val opening = Ply(3, 5, listOf(listOf(1, 4), listOf(1, 6)))
        assertEquals(listOf(GameLog(listOf(opening))), payload.games)

        val encoded = gson.toJson(payload)
        assertFalse(JsonParser.parseString(encoded).asJsonObject.has("plies"))
        assertEquals(payload, decode(encoded))
    }

    @Test
    fun midpointOrdersHaveDifferentIntermediateBoardsAndTheSameResult() {
        val (_, forward) = midpointGame("forward")
        val (_, reverse) = midpointGame("reverse")
        assertEquals(13, forward.size)
        assertEquals(forward.dropLast(2), reverse.dropLast(2))
        assertEquals(2, forward[11].slots[8])
        assertEquals(0, reverse[11].slots[8])
        assertEquals(forward.last(), reverse.last())
    }

    // Reach the occupied midpoint through real plies so either client can replay
    // the record from its usual initial board, without a test-only save format.
    private fun midpointGame(order: String): Pair<Payload, List<Snapshot>> {
        val forward = listOf(Step(5, 8), Step(8, 10))
        val last = when (order) {
            "forward" -> forward
            "reverse" -> forward.reversed()
            else -> error("Unknown move order $order")
        }
        val plies = mutableListOf<Ply>()
        var position = Position.initial()
        var mover = Side.WHITE
        val snapshots = mutableListOf(snapshot(position))
        fun play(a: Int, b: Int, steps: List<Step>, verifyUndo: Boolean = false) {
            val turn = PortesTurn(position, mover, a, b)
            for (step in steps) {
                val before = turn.snapshot()
                turn.play(step)
                if (verifyUndo) {
                    val after = turn.snapshot()
                    assertTrue(turn.undo())
                    assertEquals(before, turn.snapshot())
                    turn.play(step)
                    assertEquals(after, turn.snapshot())
                }
                snapshots.add(snapshot(turn.position))
            }
            assertTrue(turn.complete)
            plies.add(Ply(a, b, turn.played.map { listOf(it.from, it.to) }))
            position = turn.position
            mover = mover.opponent
        }
        play(4, 3, listOf(Step(1, 5), Step(1, 4)))
        play(1, 1, listOf(Step(8, 7), Step(8, 7), Step(8, 7), Step(7, 6)))
        play(4, 2, listOf(Step(4, 8), Step(12, 14)))
        play(3, 4, listOf(Step(6, 3), Step(6, 2)))
        play(2, 3, last, verifyUndo = true)
        return Payload(
            schemaVersion = 2,
            targetWins = 1,
            startingPlayer = "W",
            colorByPlayerID = mapOf("kotlin-white" to "W", "kotlin-black" to "B"),
            games = listOf(GameLog(plies)),
            variant = "portes",
        ) to snapshots
    }

    private fun exchangeMidpoint(directory: File, order: String) {
        val (expected, snapshots) = midpointGame(order)
        directory.resolve("kotlin-$order.json").writeText(gson.toJson(expected))
        directory.resolve("kotlin-$order-positions.json").writeText(gson.toJson(snapshots))

        val original = directory.resolve("swift-$order.json").readText()
        val swift = decode(original)
        val swiftPlayers = mapOf("swift-white" to "W", "swift-black" to "B")
        assertEquals(expected.copy(colorByPlayerID = swiftPlayers), swift)
        val positions = gson.fromJson(
            directory.resolve("swift-$order-positions.json").readText(), Array<Snapshot>::class.java,
        )
        assertEquals(snapshots, positions.toList(), order)
        val returned = gson.toJson(swift)
        assertSameJson(original, returned)
        directory.resolve("swift-$order-from-kotlin.json").writeText(returned)
    }

    @Test
    fun exchangeFixtures() {
        val path = System.getenv("PORTES_EXCHANGE_DIR")?.takeIf { it.isNotEmpty() } ?: return
        val stage = System.getenv("PORTES_EXCHANGE_STAGE")?.takeIf { it.isNotEmpty() } ?: return
        val directory = File(path)
        when (stage) {
            "exchange" -> {
                for (order in listOf("forward", "reverse")) exchangeMidpoint(directory, order)
                val (payload, positions) = makeGame()
                directory.resolve("kotlin.json").writeText(gson.toJson(payload))
                directory.resolve("kotlin-positions.json").writeText(gson.toJson(positions))

                val original = directory.resolve("swift.json").readText()
                val swift = decode(original)
                val swiftPositions = gson.fromJson(
                    directory.resolve("swift-positions.json").readText(),
                    Array<Snapshot>::class.java,
                ).toList()
                checkReplay(swift, swiftPositions)
                val returned = gson.toJson(swift)
                assertSameJson(original, returned)
                directory.resolve("swift-from-kotlin.json").writeText(returned)
            }
            "verify" -> {
                for (order in listOf("forward", "reverse")) {
                    assertSameJson(
                        directory.resolve("kotlin-$order.json").readText(),
                        directory.resolve("kotlin-$order-from-swift.json").readText(),
                    )
                }
                val original = directory.resolve("kotlin.json").readText()
                val returned = directory.resolve("kotlin-from-swift.json").readText()
                assertSameJson(original, returned)
                assertEquals(decode(original), decode(returned))
            }
            else -> fail("Unknown Kotlin exchange stage: $stage")
        }
    }

    private fun assertSameJson(original: String, returned: String) {
        assertEquals(JsonParser.parseString(original), JsonParser.parseString(returned))
    }

    private fun snapshot(position: Position) = Snapshot(
        slots = (0..25).map { position[it] },
        whiteOff = position.off(Side.WHITE),
        blackOff = position.off(Side.BLACK),
    )

    private fun makeGame(): Pair<Payload, List<Snapshot>> {
        val random = Random(372)
        val starter = Side.BLACK
        var position = Position.initial()
        var mover = starter
        val plies = mutableListOf<Ply>()
        val positions = mutableListOf(snapshot(position))
        repeat(1024) {
            val die1 = random.nextInt(1, 7)
            val die2 = random.nextInt(1, 7)
            val turn = PortesTurn(position, mover, die1, die2)
            val pairs = mutableListOf<List<Int>>()
            // Prefer advancing the back checkers, with a stable tie break.
            val direction = if (mover == Side.WHITE) 1 else -1
            val order = compareBy<Step> { direction * it.from }.thenByDescending { direction * it.to }
            while (!turn.complete) {
                val step = turn.legalSteps.minWith(order)
                turn.play(step)
                pairs.add(listOf(step.from, step.to))
            }
            plies.add(Ply(die1, die2, pairs))
            position = turn.position
            positions.add(snapshot(position))
            if (position.off(mover) == 15) {
                val winner = if (mover == Side.WHITE) "W" else "B"
                val points = if (position.off(mover.opponent) == 0) 2 else null
                return Payload(
                    schemaVersion = 2,
                    targetWins = 1,
                    startingPlayer = "B",
                    colorByPlayerID = mapOf("kotlin-white" to "W", "kotlin-black" to "B"),
                    games = listOf(GameLog(plies, winnerRaw = winner, points = points)),
                    variant = "portes",
                ) to positions
            }
            mover = mover.opponent
        }
        fail("Kotlin fixture did not finish within 1024 turns")
    }

    private fun checkReplay(payload: Payload, positions: List<Snapshot>) {
        assertEquals(2, payload.schemaVersion)
        assertEquals("portes", payload.variant)
        assertEquals(1, payload.targetWins)
        assertEquals(setOf("W", "B"), payload.colorByPlayerID.values.toSet())
        val log = assertNotNull(payload.games).single()
        assertTrue(log.plies.isNotEmpty())
        assertEquals(log.plies.size + 1, positions.size)

        var position = Position.initial()
        var mover = when (payload.startingPlayer) {
            "W" -> Side.WHITE
            "B" -> Side.BLACK
            else -> fail("Invalid starting player: ${payload.startingPlayer}")
        }
        assertEquals(positions.first(), snapshot(position))
        log.plies.forEachIndexed { index, ply ->
            assertTrue(ply.die1 in 1..6 && ply.die2 in 1..6, "Invalid dice at ply $index")
            val turn = PortesTurn(position, mover, ply.die1, ply.die2)
            for (pair in ply.halfMoves) {
                assertEquals(2, pair.size, "Malformed hop at ply $index")
                val step = Step(pair[0], pair[1])
                assertTrue(step in turn.legalSteps, "Illegal hop $pair at ply $index")
                turn.play(step)
            }
            assertTrue(turn.complete, "Incomplete turn at ply $index")
            position = turn.position
            assertEquals(positions[index + 1], snapshot(position), "After ply $index")
            assertEquals(index == log.plies.lastIndex, position.off(mover) == 15, "Terminal state at ply $index")
            mover = mover.opponent
        }
        assertEquals(if (mover.opponent == Side.WHITE) "W" else "B", log.winnerRaw)
        assertEquals(if (position.off(mover) == 0) 2 else 1, log.points ?: 1)
    }
}
