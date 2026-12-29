package tavtav.online

import com.google.gson.GsonBuilder
import tavtav.portes.PortesTurn
import tavtav.portes.Position
import tavtav.portes.Side
import tavtav.portes.Step
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

class OnlinePortesTest {
    private val empty = MatchPayload(
        targetWins = 2,
        startingPlayer = "W",
        colorByPlayerID = mapOf("alex" to "W", "sam" to "B"),
        games = listOf(GameLog(emptyList())),
        variant = "portes",
    )
    private val whiteRoll = MatchRoll(0, 0, "W", 4, 3, null, null, 2_000)
    private val whiteSteps = listOf(Step(1, 5), Step(1, 4))

    @Test
    fun openingWriteKeepsTheCreatorOrHandsOffToBlack() {
        for ((starter, player, op) in listOf(
            Triple("W", "alex", "save-turn"),
            Triple("B", "sam", "end-turn"),
        )) {
            val white = OnlinePortes("alex")
            val black = OnlinePortes("sam")
            val initial = onlinePortesSnapshot(null, startingPlayer = starter, loserStarts = true)
            white.apply(initial)
            black.apply(initial)
            assertTrue(white.needsOpeningSave)
            assertFalse(black.needsOpeningSave)
            assertFalse(white.canRoll)
            assertFalse(black.canRoll)

            val opening = white.confirm()
            assertEquals(op, opening.op)
            assertEquals(starter, opening.payload.startingPlayer)
            assertTrue(opening.payload.loserStarts)
            assertEquals(empty.colorByPlayerID, opening.payload.colorByPlayerID)
            assertTrue(opening.payload.games.single().plies.isEmpty())
            assertSame(initial, white.snapshot)

            val opened = onlinePortesSnapshot(opening.payload, revision = 2, current = player)
            white.apply(opened)
            black.apply(opened)
            assertFalse(white.needsOpeningSave)
            assertEquals(starter == "W", white.myTurn)
            assertEquals(starter == "B", black.myTurn)
            assertTrue(white.canRoll)
            assertTrue(black.canRoll)

            // A GET after either player asks for ply zero has the same revision and updatedAt.
            val first = whiteRoll.copy(player = starter)
            val rolled = onlinePortesSnapshot(opening.payload, revision = 2, current = player, roll = first)
            white.apply(rolled)
            black.apply(rolled)
            assertEquals(first, white.pendingRoll)
            assertEquals(first, black.pendingRoll)
            assertEquals(white.turn?.copy(canUndo = false), black.turn)
            assertFalse(white.canRoll)
            assertFalse(black.canRoll)
            val waiting = if (starter == "W") black else white
            assertTrue(waiting.canResign)
            assertFailsWith<IllegalStateException> { waiting.confirm() }
            assertTrue(waiting.gestures().isEmpty())
            assertFailsWith<IllegalStateException> { waiting.playGesture(whiteSteps) }
        }
    }

    @Test
    fun creatorCanPlayWithUnfilledSeatAndInvitedPlayerMustAccept() {
        val white = OnlinePortes("alex")
        white.apply(onlinePortesSnapshot(null, blackId = null, blackStatus = "matching"))
        val opening = white.confirm()
        assertEquals(mapOf("alex" to "W"), opening.payload.colorByPlayerID)
        white.apply(onlinePortesSnapshot(opening.payload, blackId = null, blackStatus = "matching"))
        assertTrue(white.canRoll)
        white.apply(onlinePortesSnapshot(opening.payload, roll = whiteRoll, blackId = null, blackStatus = "matching"))
        white.playGesture(whiteSteps)
        val firstPly = white.confirm().payload
        val black = OnlinePortes("sam")
        black.apply(onlinePortesSnapshot(firstPly, revision = 2, current = "sam", blackStatus = "invited"))
        assertFalse(black.myTurn)
        assertFalse(black.canRoll)
        assertFalse(black.canResign)
        black.apply(onlinePortesSnapshot(firstPly, revision = 2, current = "sam", updatedAt = 3_000))
        assertTrue(black.myTurn)
        assertTrue(black.canRoll)
        assertEquals(empty.colorByPlayerID, black.confirm(resign = true).payload.colorByPlayerID)
    }

    @Test
    fun previewEchoPreservesLocalGestureUndoAndRemoteUndoClearsTheBoard() {
        val white = OnlinePortes("alex")
        val black = OnlinePortes("sam")
        white.apply(onlinePortesSnapshot(empty, roll = whiteRoll))
        val compound = white.gestures().getValue(12).getValue(19).single()
        assertEquals(2, compound.size)
        assertFailsWith<IllegalArgumentException> { white.playGesture(listOf(Step(1, 5), Step(3, 7))) }
        assertTrue(assertNotNull(white.turn).played.isEmpty())
        white.playGesture(compound)
        val preview = white.preview(5)
        val echo = onlinePortesSnapshot(preview, revision = 2, roll = whiteRoll)
        white.apply(echo)
        black.apply(echo)
        assertEquals(compound, black.turn?.played)
        assertEquals(white.position, black.position)
        assertFalse(assertNotNull(black.turn).canUndo)
        assertFalse(black.undo())
        assertTrue(white.undo())
        assertFalse(white.undo())

        val cleared = white.preview(6)
        assertEquals(emptyList(), cleared.liveTurn?.halfMoves)
        black.apply(onlinePortesSnapshot(cleared, revision = 3, roll = whiteRoll))
        black.apply(onlinePortesSnapshot(preview, revision = 4, roll = whiteRoll))
        assertTrue(assertNotNull(black.turn).played.isEmpty())
        assertEquals(Position.initial(), black.position)
        assertEquals(compound.map { listOf(it.from, it.to) }, preview.liveTurn?.halfMoves)
    }

    @Test
    fun reconnectRecoversServerDiceButNeverTheLocalPreview() {
        val inProgress = empty.copy(liveTurn = LiveTurn(0, 0, "W", 4, 3, listOf(listOf(1, 5)), 18))
        val saved = onlinePortesSnapshot(inProgress, revision = 8, roll = whiteRoll)
        val fresh = OnlinePortes("alex").apply { apply(saved) }
        assertEquals(Position.initial(), fresh.position)
        assertEquals(whiteRoll, fresh.pendingRoll)
        assertTrue(assertNotNull(fresh.turn).played.isEmpty())
        assertFalse(fresh.undo())
        assertEquals(18, fresh.payload.liveTurn?.seq)
        assertFailsWith<IllegalStateException> { fresh.confirm() }

        val earlierRevision = onlinePortesSnapshot(empty, revision = 7, updatedAt = 9_000)
        fresh.apply(earlierRevision)
        fresh.apply(onlinePortesSnapshot(inProgress, revision = 8))
        assertSame(saved, fresh.snapshot)
        fresh.playGesture(whiteSteps)
        assertTrue(assertNotNull(fresh.turn).complete)
        val olderEcho = onlinePortesSnapshot(inProgress, revision = 9, roll = whiteRoll)
        fresh.apply(olderEcho)
        assertEquals(whiteSteps, fresh.turn?.played)
        assertTrue(fresh.undo())

        val withoutRoll = OnlinePortes("alex").apply { apply(onlinePortesSnapshot(inProgress)) }
        assertTrue(withoutRoll.canRoll)
        assertNull(withoutRoll.turn)
    }

    @Test
    fun confirmIsRetryableAndTheServerAcknowledgementAloneAdvancesTheBoard() {
        val white = OnlinePortes("alex")
        val black = OnlinePortes("sam")
        val roll = whiteRoll.copy(weighted = -2)
        val dice = DiceHandicap(1, 4, "W")
        val rolled = onlinePortesSnapshot(empty, roll = roll, dice = dice)
        white.apply(rolled)
        white.playGesture(whiteSteps)
        val intent = white.confirm()
        assertEquals("end-turn", intent.op)
        assertNull(intent.outcome)
        assertNull(intent.payload.liveTurn)
        assertEquals(dice, intent.payload.diceHandicap)
        assertEquals(Ply(4, 3, listOf(listOf(1, 5), listOf(1, 4)), weighted = -2), intent.payload.games.single().plies.single())
        assertSame(rolled, white.snapshot)
        assertEquals(empty, white.payload)
        assertEquals(intent, white.confirm())
        val played = white.position
        assertTrue(white.undo())
        assertTrue(intent.payload.games.single().plies.isNotEmpty())

        val acknowledged = onlinePortesSnapshot(intent.payload, revision = 2, current = "sam", roll = roll)
        white.apply(acknowledged)
        black.apply(acknowledged)
        assertEquals(played, white.position)
        assertEquals(played, black.position)
        assertEquals(1, white.plyIndex)
        assertFalse(white.myTurn)
        assertFalse(white.canRoll)
        assertTrue(black.myTurn)
        assertTrue(black.canRoll)
        assertNull(white.pendingRoll)
        assertNull(white.turn)
        assertFalse(white.undo())

        // An accepted takeback has a newer revision even though the game log is shorter.
        white.apply(onlinePortesSnapshot(empty, revision = 3, roll = roll))
        assertEquals(Position.initial(), white.position)
        assertEquals(roll, white.pendingRoll)
        assertFalse(assertNotNull(white.turn).canUndo)
    }

    @Test
    fun revisedConfirmedHistoryClearsStagedGesturesEvenWhenItReplaysToTheSameBoard() {
        val firstPly = Ply(4, 3, listOf(listOf(1, 5), listOf(1, 4)))
        val reply = Ply(3, 2, listOf(listOf(24, 21), listOf(24, 22)))
        val original = empty.copy(games = listOf(GameLog(listOf(firstPly, reply))))
        val roll = whiteRoll.copy(plyIndex = 2)
        val white = OnlinePortes("alex")
        val initial = onlinePortesSnapshot(original, roll = roll)
        white.apply(initial)
        white.playGesture(listOf(assertNotNull(white.turn).legalSteps.first()))
        assertTrue(assertNotNull(white.turn).canUndo)

        val invalid = empty.copy(games = listOf(GameLog(listOf(firstPly, reply.copy(halfMoves = emptyList())))))
        assertFailsWith<IllegalArgumentException> { white.apply(onlinePortesSnapshot(invalid, revision = 2, roll = roll)) }
        assertSame(initial, white.snapshot)
        assertTrue(assertNotNull(white.turn).canUndo)

        val reordered = firstPly.copy(halfMoves = firstPly.halfMoves.reversed())
        val correction = empty.copy(games = listOf(GameLog(listOf(reordered, reply))))
        assertEquals(original.replayPortes(), correction.replayPortes())
        white.apply(onlinePortesSnapshot(correction, revision = 2, roll = roll))
        assertEquals(roll, white.pendingRoll)
        assertTrue(assertNotNull(white.turn).played.isEmpty())
        assertFalse(white.undo())
    }

    @Test
    fun illegalRemotePreviewDoesNotMoveCheckersAndAnEndedMatchClearsTheRoll() {
        val black = OnlinePortes("sam")
        val good = LiveTurn(0, 0, "W", 3, 4, listOf(listOf(1, 5)), 1)
        val invalid = listOf(
            good.copy(plyIndex = 1),
            good.copy(player = "B"),
            good.copy(die1 = 2),
            good.copy(halfMoves = listOf(listOf(1, 5), listOf(3, 7))),
        )
        for ((index, live) in invalid.withIndex()) {
            black.apply(onlinePortesSnapshot(empty.copy(liveTurn = live), revision = index + 1, roll = whiteRoll))
            assertEquals(Position.initial(), black.position)
            assertTrue(assertNotNull(black.turn).played.isEmpty())
        }
        val preview = empty.copy(liveTurn = good)
        val running = onlinePortesSnapshot(preview, revision = 10, roll = whiteRoll)
        black.apply(running)
        assertEquals(listOf(Step(1, 5)), black.turn?.played)
        val ended = onlinePortesSnapshot(preview, revision = 10, roll = whiteRoll, ended = true)
        black.apply(ended)
        black.apply(running)
        assertSame(ended, black.snapshot)
        assertNull(black.turn)
        assertNull(black.pendingRoll)
        assertEquals(Position.initial(), black.position)
    }

    @Test
    fun forcedPassCommitsTheServerRollAndAnEmptyMove() {
        val prior = listOf(
            Ply(4, 3, listOf(listOf(1, 5), listOf(1, 4))),
            Ply(1, 1, listOf(listOf(6, 5), listOf(5, 4), listOf(8, 7), listOf(8, 7))),
        )
        val match = empty.copy(games = listOf(GameLog(prior)))
        val roll = whiteRoll.copy(plyIndex = 2, die1 = 6, die2 = 6)
        val white = OnlinePortes("alex").apply { apply(onlinePortesSnapshot(match, roll = roll)) }
        assertTrue(assertNotNull(white.turn).complete)
        assertTrue(white.gestures().isEmpty())
        val pass = white.confirm()
        assertEquals("end-turn", pass.op)
        assertEquals(prior + Ply(6, 6, emptyList()), pass.payload.games.single().plies)
        assertEquals(white.position, pass.payload.replayPortes())
    }

    @Test
    fun resignationDiscardsStagedMovesAndAppliesEachStarterRule() {
        for (loserStarts in listOf(false, true)) {
            val white = OnlinePortes("alex")
            white.apply(onlinePortesSnapshot(empty.copy(loserStarts = loserStarts), roll = whiteRoll))
            white.playGesture(listOf(whiteSteps.first()))
            assertTrue(white.canResign)
            val resigned = white.confirm(resign = true)
            assertEquals(if (loserStarts) "save-turn" else "end-turn", resigned.op)
            assertEquals(GameLog(emptyList(), winnerRaw = "B", resigned = true), resigned.payload.games.first())
            assertEquals(1, resigned.payload.score("B"))
            assertEquals(Position.initial(), resigned.payload.replayPortes(0))
            val nextId = if (loserStarts) "alex" else "sam"
            val next = OnlinePortes(nextId)
            next.apply(onlinePortesSnapshot(resigned.payload, revision = 2, current = nextId, roll = whiteRoll))
            assertEquals(1, next.gameIndex)
            assertTrue(next.myTurn)
            assertTrue(next.canRoll)
            assertNull(next.pendingRoll)
            val second = next.confirm(resign = true)
            if (loserStarts) {
                assertEquals("end-match", second.op)
                assertEquals("lost", second.outcome)
                assertEquals(2, second.payload.games.size)
                assertEquals(2, second.payload.score("B"))
            } else {
                assertEquals("end-turn", second.op)
                assertEquals(3, second.payload.games.size)
                assertEquals(1, second.payload.score("W"))
            }
        }
    }

    @Test
    fun playedWinsScoreOneOrTwoPointsAndChooseTheCorrectNextOperation() {
        for (points in 1..2) {
            val (plies, winner) = finishedGame(points)
            val match = empty.copy(games = listOf(GameLog(plies.dropLast(1))), loserStarts = true)
            val player = if (winner == Side.WHITE) "alex" else "sam"
            val ply = plies.last()
            val roll = MatchRoll(0, plies.lastIndex, if (winner == Side.WHITE) "W" else "B",
                ply.die1, ply.die2, null, null, 2_000)
            val engine = OnlinePortes(player)
            engine.apply(onlinePortesSnapshot(match, current = player, roll = roll))
            engine.playGesture(ply.halfMoves.map { (from, to) -> Step(from, to) })
            assertEquals(winner, engine.position.winner)
            val write = engine.confirm()
            val final = write.payload.games.first()
            assertEquals(plies, final.plies)
            assertEquals(points, write.payload.score(roll.player))
            assertEquals(if (points == 2) 2 else null, final.points)
            assertEquals(engine.position, write.payload.replayPortes(0))
            if (points == 2) {
                assertEquals("end-match", write.op)
                assertEquals("won", write.outcome)
                assertEquals(1, write.payload.games.size)
            } else {
                assertEquals("end-turn", write.op)
                assertEquals(2, write.payload.games.size)
                assertEquals(if (winner == Side.WHITE) "B" else "W", write.payload.starter(1))
            }
        }
    }

    private fun finishedGame(points: Int): Pair<List<Ply>, Side> {
        fun play(seed: Int): Pair<List<Ply>, Position> {
            val random = Random(seed)
            var position = Position.initial()
            var mover = Side.WHITE
            val plies = mutableListOf<Ply>()
            repeat(512) {
                val a = random.nextInt(1, 7)
                val b = random.nextInt(1, 7)
                val turn = PortesTurn(position, mover, a, b)
                while (!turn.complete) turn.play(turn.legalSteps.first())
                plies.add(Ply(a, b, turn.played.map { listOf(it.from, it.to) }))
                position = turn.position
                if (position.winner != null) return plies to position
                mover = mover.opponent
            }
            fail("Seed $seed produced no Portes result")
        }
        for (seed in 0..15) {
            val (plies, end) = play(seed)
            if (end.points == points) return plies to assertNotNull(end.winner)
        }
        fail("No $points-point Portes result")
    }
}

private val snapshotJson = GsonBuilder().serializeNulls().create()

internal fun onlinePortesSnapshot(
    payload: MatchPayload?,
    revision: Int = 1,
    current: String? = "alex",
    roll: MatchRoll? = null,
    ended: Boolean = false,
    dice: DiceHandicap = payload?.diceHandicap ?: DiceHandicap(0, 0, null),
    startingPlayer: String = payload?.startingPlayer ?: "W",
    loserStarts: Boolean = payload?.loserStarts ?: false,
    blackId: String? = "sam",
    blackStatus: String = "active",
    updatedAt: Long = 1_000,
    canResignOutOfTurn: Boolean = true,
): MatchSnapshot {
    fun seat(id: String?, side: String, status: String) = mapOf(
        "playerID" to id, "displayName" to id, "color" to side, "status" to status, "outcome" to "none",
    )
    val wire = mapOf(
        "matchID" to "match-portes", "revision" to revision, "variant" to "portes",
        "targetWins" to (payload?.targetWins ?: 2), "startingPlayer" to startingPlayer,
        "data" to payload?.encode()?.let { Base64.getEncoder().encodeToString(it.toByteArray()) },
        "participants" to listOf(seat("alex", "W", "active"), seat(blackId, "B", blackStatus)),
        "currentPlayerID" to current.takeUnless { ended }, "isEnded" to ended, "diceHandicap" to dice,
        "lastRoll" to roll, "requests" to emptyList<Any>(), "createdAt" to 1_000L, "updatedAt" to updatedAt,
        "starterRule" to "loser".takeIf { loserStarts },
        "canResignOutOfTurn" to canResignOutOfTurn,
    )
    return MatchSnapshot.decode(snapshotJson.toJson(wire))
}
