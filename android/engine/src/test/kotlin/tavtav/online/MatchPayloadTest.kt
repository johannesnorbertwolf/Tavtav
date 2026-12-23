package tavtav.online

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import tavtav.portes.Position
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MatchPayloadTest {
    private val first = Ply(4, 3, listOf(listOf(1, 5), listOf(1, 4)), weighted = -2)
    private val match = MatchPayload(
        targetWins = 2,
        startingPlayer = "W",
        colorByPlayerID = mapOf("alex" to "W", "sam" to "B"),
        variant = "portes",
        games = listOf(GameLog(listOf(first))),
    )

    @Test
    fun fromServerSnapshotPreservesWeightAndPreview() {
        val json = checkNotNull(javaClass.getResource("/server/match-snapshot.json")).readText()
        val snapshot = MatchSnapshot.decode(json)
        val inner = checkNotNull(snapshot.data)
        val payload = MatchPayload.decode(inner)
        assertEquals(snapshot.variant, payload.variant)
        assertEquals(snapshot.diceHandicap, payload.diceHandicap)
        assertEquals(-2, payload.games.single().plies.last().weighted)
        assertEquals(LiveTurn(0, 2, "W", 4, 2, listOf(listOf(4, 8)), 7), payload.liveTurn)
        assertEquals(JsonParser.parseString(inner), JsonParser.parseString(payload.encode()))
        assertFailsWith<IllegalArgumentException> { payload.replayPortes() }
    }

    @Test
    fun previousLoserStartsAndResignationKeepsTheBoard() {
        val series = match.copy(
            games = listOf(GameLog(emptyList(), winnerRaw = "B", resigned = true), GameLog(listOf(first))),
            loserStarts = true,
        )
        assertEquals(series, MatchPayload.decode(series.encode()))
        assertEquals(1, series.score("B"))
        assertEquals("W", series.starter(1))
        assertEquals("B", series.copy(loserStarts = false).starter(1))
        assertEquals(Position.initial(), series.replayPortes(0))
        assertEquals(match.replayPortes(), series.replayPortes())
        // White resigns during Black's reply. The board keeps White's first ply.
        val waiting = match.copy(games = listOf(GameLog(listOf(first), winnerRaw = "B", resigned = true)))
        assertEquals(match.replayPortes(), waiting.replayPortes())
    }

    @Test
    fun drawPassesStartToOtherSideAndDoubleScoresTwo() {
        val series = match.copy(
            variant = "plakoto_standard",
            games = listOf(
                GameLog(emptyList(), drawn = true),
                GameLog(emptyList(), winnerRaw = "W", points = 2),
            ),
            loserStarts = true,
        )
        val decoded = MatchPayload.decode(series.encode())
        assertEquals("B", decoded.starter(1))
        assertEquals(2, decoded.score("W"))
        assertEquals(0, decoded.score("B"))
    }

    @Test
    fun previewIsIndependentOfConfirmedGame() {
        val live = LiveTurn(0, 1, "B", 1, 1, listOf(listOf(8, 7)), 2)
        val preview = match.copy(liveTurn = live)
        assertEquals(match.replayPortes(), preview.replayPortes())
        val row = JsonParser.parseString(preview.encode()).asJsonObject
        row.getAsJsonObject("liveTurn").addProperty("die1", 0)
        row.addProperty("futureKey", 8)
        val restored = MatchPayload.decode(row.toString())
        assertNull(restored.liveTurn)
        assertEquals(match, restored)
    }

    @Test
    fun invalidConfirmedMovesAndFalseResultsFail() {
        fun replay(log: GameLog) = match.copy(games = listOf(log)).replayPortes()
        assertFailsWith<IllegalArgumentException> { replay(GameLog(listOf(first.copy(halfMoves = emptyList())))) }
        assertFailsWith<IllegalArgumentException> { replay(GameLog(listOf(first.copy(halfMoves = listOf(listOf(2, 6)))))) }
        assertFailsWith<IllegalArgumentException> { replay(GameLog(listOf(first), winnerRaw = "W")) }
        assertFailsWith<IllegalArgumentException> { replay(GameLog(listOf(first), winnerRaw = "B", resigned = true, points = 2)) }
    }

    @Test
    fun malformedMovesAndNewerSchemaFailClosed() {
        val obj = JsonParser.parseString(match.encode()).asJsonObject
        obj.addProperty("schemaVersion", 3)
        assertFailsWith<IllegalArgumentException> { MatchPayload.decode(obj.toString()) }
        obj.addProperty("schemaVersion", 2)
        val ply = obj.getAsJsonArray("games")[0].asJsonObject.getAsJsonArray("plies")[0].asJsonObject
        ply.addProperty("die1", "4")
        assertFailsWith<JsonParseException> { MatchPayload.decode(obj.toString()) }
        ply.addProperty("die1", 4)
        ply.getAsJsonArray("halfMoves")[0].asJsonArray.add(9)
        assertFailsWith<IllegalArgumentException> { MatchPayload.decode(obj.toString()) }
    }

    @Test
    fun rejectsExtraGamesAfterAResultOrUnfinishedGame() {
        val empty = GameLog(emptyList())
        val double = GameLog(emptyList(), winnerRaw = "W", points = 2)
        assertFailsWith<IllegalArgumentException> { match.copy(games = listOf(empty, empty)) }
        assertFailsWith<IllegalArgumentException> { match.copy(games = listOf(double, empty)) }
    }

    @Test
    fun oldOrOptionalKeys() {
        val obj = JsonParser.parseString(match.encode()).asJsonObject
        obj.add("games", JsonParser.parseString("[]"))
        assertTrue(MatchPayload.decode(obj.toString()).games.single().plies.isEmpty())
        val automated = match.copy(games = listOf(GameLog(listOf(first.copy(autoplayed = true)))))
        assertEquals(automated, MatchPayload.decode(automated.encode()))
    }
}
