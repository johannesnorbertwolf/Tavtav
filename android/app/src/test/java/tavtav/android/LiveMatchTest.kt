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
import tavtav.online.Ply
import tavtav.portes.Step
import java.io.IOException
import java.util.Base64

class LiveMatchTest {
    @Test fun lostReplyAdoptsAcceptedTurnExactlyOnce() = runBlocking {
        val api = Room()
        val match = LiveMatch(api, "alex", "m1", this)
        try {
            match.playTurn()
            assertTrue(match.state!!.board.busy)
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

    @Test fun failedRecoveryLocksTurnUntilFreshSnapshotAndKeepsLocalUndo() = runBlocking {
        val api = Room().apply { commit = false; failRecovery = true }
        val match = LiveMatch(api, "alex", "m1", this)
        try {
            match.playTurn()
            until { match.problem != null }
            assertTrue(match.state!!.board.busy)
            assertEquals(1, api.writes)
            api.failRecovery = false
            match.retry()
            until { match.state?.board?.busy == false && match.problem == null }
            match.undo()
            assertEquals(listOf(Step(1, 5)), match.state!!.board.turn!!.played)
            assertEquals(1, api.writes)
        } finally { match.close() }
    }

    @Test fun onlyLocalMoverCanAutoRollAndAnIncomingTakebackCancelsIt() = runBlocking {
        val api = Room().apply { hasRoll = false }
        val match = LiveMatch(api, "alex", "m1", this)
        try {
            match.start()
            until { api.listener != null }
            api.hello()
            until { match.automaticTurn(true) != null }
            val action = match.automaticTurn(true)!!
            assertNull(match.automaticTurn(false))
            match.performAutomatic(action, false)
            api.incoming = true
            match.refresh()
            until { match.state?.snapshot?.takeback != null }
            assertFalse(match.state!!.board.canRoll)
            match.performAutomatic(action, true)
            assertEquals(0, api.rolls)
            api.incoming = false
            match.refresh()
            until { match.automaticTurn(true) != null }
            match.stop()
            match.performAutomatic(action, true)
            assertEquals(0, api.rolls)
            match.start()
            until { api.listener != null }
            api.hello()
            until { match.automaticTurn(true) != null }
            match.performAutomatic(match.automaticTurn(true)!!, true)
            match.roll()
            until { match.state?.board?.turn != null && !match.state!!.board.busy }
            assertEquals(1, api.rolls)
            assertNull(match.automaticTurn(true))
        } finally { match.close() }
    }

    @Test fun forcedPassIsSubmittedOnceEvenWithManualDice() = runBlocking {
        val api = Room().apply {
            val plies = listOf(Ply(4, 3, listOf(listOf(1, 5), listOf(1, 4))),
                Ply(1, 1, listOf(listOf(6, 5), listOf(5, 4), listOf(8, 7), listOf(8, 7))))
            encode(empty.copy(games = listOf(GameLog(plies))))
            blocked = true
        }
        val match = LiveMatch(api, "alex", "m1", this)
        try {
            match.start()
            until { match.automaticTurn(false) != null }
            val pass = match.automaticTurn(false)!!
            assertTrue(pass.pass)
            match.performAutomatic(pass, false)
            match.performAutomatic(pass, false)
            until { match.state?.myTurn == false }
            assertEquals(1, api.writes)
            assertEquals(Ply(6, 6, emptyList()), match.state!!.payload.games.single().plies.last())
        } finally { match.close() }
    }

    @Test fun waitingPlayerCanResignButNeverAutoRollForTheirOpponent() = runBlocking {
        val api = Room().apply { hasRoll = false }
        val match = LiveMatch(api, "sam", "m1", this)
        try {
            match.start()
            until { api.listener != null && match.state != null }
            api.hello()
            until { !match.disconnected && api.reads >= 2 }
            assertTrue(match.state!!.board.canRoll)
            assertNull(match.automaticTurn(true))
            assertTrue(match.state!!.canResign)
            match.resign(1)
            assertEquals(0, api.resignations)
            match.resign(0)
            match.resign(0)
            until { match.state?.snapshot?.isEnded == true }
            assertEquals(1, api.resignations)
            assertFalse(match.state!!.canResign)
            assertEquals("W", match.state!!.payload.games.single().winnerRaw)
            assertEquals(0, api.writes)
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
        fun encode(payload: MatchPayload) {
            encoded = Base64.getEncoder().encodeToString(payload.encode().toByteArray())
        }
        var rolls = 0
        var resignations = 0
        var hasRoll = true
        var blocked = false
        var incoming = false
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
             "canResignOutOfTurn":true,
             "lastRoll":{"gameIndex":0,"plyIndex":0,"player":"W","die1":4,"die2":3,"rolledAt":2000},
             "requests":[],"createdAt":1000,"updatedAt":2000}
            """).asJsonObject.apply {
                if (!hasRoll) add("lastRoll", com.google.gson.JsonNull.INSTANCE)
                if (blocked) getAsJsonObject("lastRoll").apply {
                    addProperty("plyIndex", 2)
                    addProperty("die1", 6)
                    addProperty("die2", 6)
                }
                if (incoming) add("takeback", JsonObject().apply {
                    addProperty("state", "incoming")
                    addProperty("done", 0)
                })
            }
        }

        override suspend fun post(path: String, body: JsonObject): JsonObject {
            if (path == "matches/m1/roll") {
                rolls++
                hasRoll = true
                return JsonObject()
            }
            if (path == "matches/m1/resign") {
                assertEquals("""{"gameIndex":0}""", body.toString())
                resignations++
                encode(empty.copy(games = listOf(GameLog(emptyList(), winnerRaw = "W", resigned = true))))
                return get("matches/m1").apply {
                    addProperty("isEnded", true)
                    addProperty("revision", 2)
                    add("currentPlayerID", com.google.gson.JsonNull.INSTANCE)
                }
            }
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

        fun hello() = checkNotNull(listener)(JsonParser.parseString("""{"type":"hello","matchID":"m1"}""").asJsonObject)

        fun hand(slot: String) = checkNotNull(listener)(JsonParser.parseString("""
            {"type":"hand","matchID":"m1","playerID":"alex",
             "hand":{"gameIndex":0,"plyIndex":0,"seq":1,"slot":$slot}}
        """).asJsonObject)
    }
}
