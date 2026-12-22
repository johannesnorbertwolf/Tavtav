package tavtav.android

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import tavtav.android.auth.MatchSocket
import tavtav.android.auth.OnlineApi
import tavtav.online.GameLog
import tavtav.online.MatchPayload
import tavtav.portes.Step
import java.io.IOException
import java.util.Base64

class LiveMatchTest {
    @Test fun lostReplyAdoptsAcceptedTurnExactlyOnce() = runBlocking {
        val api = Room()
        val match = LiveMatch(api, "alex", "m1", this)
        try {
            match.playTurn()
            match.confirm()
            match.confirm()
            until { match.state?.myTurn == false && match.state?.board?.busy == false }
            assertEquals(1, api.writes)
            assertEquals(2, api.reads)
            assertNull(match.problem)
            val ui = checkNotNull(match.state)
            assertEquals(1, ui.payload.games.single().plies.size)
            assertFalse(ui.board.canRoll)
            assertNull(ui.board.turn)
        } finally { match.close() }
    }

    @Test fun failedRecoveryHoldsDoneUntilFreshSnapshotAndKeepsLocalUndo() = runBlocking {
        val api = Room().apply { commit = false; failRecovery = true }
        val match = LiveMatch(api, "alex", "m1", this)
        try {
            match.playTurn()
            match.confirm()
            until { match.problem != null }
            assertTrue(match.state!!.board.busy)
            match.confirm()
            assertEquals(1, api.writes)
            api.failRecovery = false
            match.refresh()
            until { match.state?.board?.busy == false && match.problem == null }
            match.undo()
            assertEquals(listOf(Step(1, 5)), match.state!!.board.turn!!.played)
            assertEquals(1, api.writes)
        } finally { match.close() }
    }

    @Test fun otherSeatSeesSelectionAndExplicitClearWithoutChangingTheBoard() = runBlocking {
        val api = Room()
        val match = LiveMatch(api, "sam", "m1", this)
        try {
            match.start()
            until { match.state != null && api.listener != null }
            val start = match.state!!.board.position
            api.hand("1")
            until { match.remoteHand != null }
            assertEquals(1, match.remoteHand?.slot)
            assertTrue(match.state!!.board.remoteTargets.getValue(1).containsAll(listOf(4, 5)))
            api.hand("null")
            until { match.remoteHand == null }
            assertEquals(start, match.state!!.board.position)
            assertTrue(match.state!!.board.sources.isEmpty())
            assertEquals(0, api.writes)
        } finally { match.close() }
    }

    private suspend fun until(condition: () -> Boolean) = withTimeout(3_000) {
        while (!condition()) delay(5)
    }

    private suspend fun LiveMatch.playTurn() {
        refresh()
        until { state?.board?.turn != null }
        move(1, 5)
        move(1, 4)
        assertTrue(state!!.board.turn!!.complete)
    }

    private class Room : OnlineApi {
        val empty = MatchPayload(targetWins = 1, startingPlayer = "W", variant = "portes",
            colorByPlayerID = mapOf("alex" to "W", "sam" to "B"), games = listOf(GameLog(emptyList())))
        var encoded = Base64.getEncoder().encodeToString(empty.encode().toByteArray())
        var commit = true
        var failRecovery = false
        var writes = 0
        var reads = 0
        var listener: ((JsonObject) -> Unit)? = null

        override suspend fun get(path: String): JsonObject {
            assertEquals("matches/m1", path)
            if (++reads > 1 && failRecovery) throw IOException()
            val moved = commit && writes > 0
            return JsonParser.parseString("""
            {"matchID":"m1","revision":${if (moved) 2 else 1},"variant":"portes","targetWins":1,
             "startingPlayer":"W","data":"$encoded","currentPlayerID":"${if (moved) "sam" else "alex"}",
             "participants":[{"playerID":"alex","displayName":"Alex","color":"W","status":"active","outcome":"none"},
                             {"playerID":"sam","displayName":"Sam","color":"B","status":"active","outcome":"none"}],
             "isEnded":false,"diceHandicap":{"whiteLevel":0,"rev":0},
             "lastRoll":{"gameIndex":0,"plyIndex":0,"player":"W","die1":4,"die2":3,"rolledAt":2000},
             "requests":[],"createdAt":1000,"updatedAt":2000}
            """).asJsonObject
        }

        override suspend fun post(path: String, body: JsonObject): JsonObject {
            assertEquals("matches/m1/end-turn", path)
            assertEquals(1, body["baseRevision"].asInt)
            writes++
            if (commit) encoded = body["data"].asString
            throw IOException("Reply lost")
        }

        override suspend fun watch(matchId: String, onMessage: (JsonObject) -> Unit,
                                   onClosed: () -> Unit): MatchSocket {
            listener = onMessage
            return object : MatchSocket {
                override fun send(hand: JsonObject) = Unit
                override fun close() { listener = null }
            }
        }

        fun hand(slot: String) = checkNotNull(listener)(JsonParser.parseString("""
            {"type":"hand","matchID":"m1","playerID":"alex",
             "hand":{"gameIndex":0,"plyIndex":0,"seq":1,"slot":$slot}}
        """).asJsonObject)
    }
}
