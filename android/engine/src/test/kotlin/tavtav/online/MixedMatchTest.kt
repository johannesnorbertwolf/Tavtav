package tavtav.online

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import org.junit.jupiter.api.Assumptions.assumeTrue
import tavtav.portes.Position
import tavtav.portes.Side
import tavtav.portes.searchMoves

/** The joining player in android/tools/mixed_match.sh. */
class MixedMatchTest {
    @Test
    fun portesWithSwift() {
        val address = System.getenv("TAVLI_MIXED_MATCH_URL")
        val directory = System.getenv("TAVLI_MIXED_MATCH_SIGNALS")
        assumeTrue(address != null && directory != null, "Run android/tools/mixed_match.sh")
        val http = LocalHttp(URI.create(checkNotNull(address)))
        val signals = Signals(Path.of(checkNotNull(directory)))
        val signIn = JsonParser.parseString(http.request("POST", "/v1/auth/dev", """{"subject":"mixed-kotlin"}"""))
            .asJsonObject
        http.token = signIn["accessToken"].asString
        val playerId = signIn.getAsJsonObject("account")["id"].asString
        http.request("PATCH", "/v1/account", """{"displayName":"Mixed Kotlin"}""")

        val code = signals.await("invite")
        val invitePath = "/v1/invites/$code"
        val preview = JsonParser.parseString(http.request("GET", invitePath)).asJsonObject
        assertEquals("open", preview["status"].asString)
        val joined = MatchSnapshot.decode(http.request("POST", "$invitePath/accept"))
        assertEquals("portes", joined.variant)
        assertEquals(1, joined.targetWins)
        assertEquals(0, joined.revision)
        assertNull(joined.data)
        assertEquals("B", joined.participants.single { it.playerId == playerId }.color)
        assertTrue(joined.participants.all { it.status == "active" })
        val matchPath = "/v1/matches/${joined.matchId}"
        fun load() = MatchSnapshot.decode(http.request("GET", matchPath))
        fun reopen() = OnlinePortes(playerId).apply { apply(load()) }
        signals.send("joined", joined.matchId)

        val expectedOpening = signals.await("opening")
        val opening = reopen()
        assertEquals(1, opening.snapshot.revision)
        assertFalse(opening.needsOpeningSave)
        assertEquals(0, opening.plyIndex)
        assertEquals(Side.BLACK, opening.local)
        assertEquals(opening.snapshot.startingPlayer == "B", opening.myTurn)
        assertEquals("B", opening.payload.colorByPlayerID[playerId])
        assertEquals(Position.initial(), opening.position)
        assertEquals(expectedOpening, boardState(opening.position))
        signals.send("opening-checked", "ok")

        val swiftStarts = joined.startingPlayer == "W"
        val count = if (swiftStarts) 7 else 6
        for (index in 0 until count) {
            val isKotlinTurn = (index % 2 == 0) != swiftStarts
            if (isKotlinTurn) {
                val turn = reopen()
                assertEquals(index, turn.plyIndex)
                assertTrue(turn.myTurn && turn.canRoll)
                val rollBody = """{"gameIndex":0,"plyIndex":$index}"""
                http.request("POST", "$matchPath/roll", rollBody)
                turn.apply(load())
                val roll = assertNotNull(turn.pendingRoll)
                assertEquals(index, roll.plyIndex)
                assertEquals("B", roll.player)
                val steps = turn.position.searchMoves(turn.local, roll.die1, roll.die2).firstOrNull()?.steps.orEmpty()
                if (index < 2) {
                    steps.firstOrNull()?.let { turn.playGesture(listOf(it)) }
                    val revision = turn.snapshot.revision
                    val saved = http.write(matchPath, revision, OnlineWrite("save-turn", turn.preview(seq = 1)))
                    assertEquals(revision + 1, saved.revision)
                    turn.apply(saved)
                    signals.send("preview-$index", boardState(turn.position))
                    signals.await("preview-seen-$index")
                    // Reopening retains the Worker roll and committed board.
                    val reopened = reopen()
                    assertEquals(roll, reopened.pendingRoll)
                    assertEquals(index, reopened.plyIndex)
                    assertEquals(turn.payload.replayPortes(), reopened.position)
                }
                steps.drop(if (index < 2) 1 else 0).forEach { turn.playGesture(listOf(it)) }
                val expected = turn.position
                val write = turn.confirm()
                assertEquals("end-turn", write.op)
                val revision = turn.snapshot.revision
                if (index < 2) {
                    // Simulate a lost reply. Close the first response without applying or
                    // decoding it, then retry the identical bytes and original revision.
                    val body = http.writeBody(revision, write)
                    http.request("POST", "$matchPath/${write.op}", body, discardBody = true)
                    val recovered = reopen()
                    assertEquals(revision + 1, recovered.snapshot.revision)
                    assertEquals(index + 1, recovered.plyIndex)
                    assertEquals(expected, recovered.position)
                    val retried = MatchSnapshot.decode(http.request("POST", "$matchPath/${write.op}", body))
                    assertEquals(recovered.snapshot.revision, retried.revision)
                    assertEquals(recovered.snapshot.data, retried.data)
                    assertEquals(recovered.snapshot.currentPlayerId, retried.currentPlayerId)
                } else {
                    val sent = http.write(matchPath, revision, write)
                    assertEquals(revision + 1, sent.revision)
                }
                val committed = reopen()
                assertFalse(committed.myTurn)
                assertEquals(index + 1, committed.plyIndex)
                assertEquals(expected, committed.position)
                assertNull(committed.payload.liveTurn)
                signals.send("ply-$index", boardState(expected))
            } else {
                if (index < 2) {
                    val expected = signals.await("preview-$index")
                    val saved = reopen()
                    val live = assertNotNull(saved.payload.liveTurn)
                    val previewTurn = assertNotNull(saved.turn)
                    assertFalse(saved.myTurn)
                    assertFalse(previewTurn.canUndo)
                    assertEquals(index, saved.plyIndex)
                    assertEquals(index, live.plyIndex)
                    assertEquals("W", live.player)
                    assertEquals(live.halfMoves, previewTurn.played.map { listOf(it.from, it.to) })
                    assertEquals(listOf(live.die1, live.die2), listOf(previewTurn.die1, previewTurn.die2))
                    assertEquals(expected, boardState(saved.position))
                    signals.send("preview-seen-$index", "ok")
                }
                val expected = signals.await("ply-$index")
                val committed = reopen()
                assertTrue(committed.myTurn)
                assertEquals(index + 1, committed.plyIndex)
                assertNull(committed.payload.liveTurn)
                assertEquals(expected, boardState(committed.position), "After Swift ply $index")
            }
        }

        val last = reopen()
        val resign = last.confirm(resign = true)
        assertEquals("end-match", resign.op)
        assertEquals("lost", resign.outcome)
        val ended = http.write(matchPath, last.snapshot.revision, resign)
        assertEquals(last.snapshot.revision + 1, ended.revision)
        val reloaded = reopen()
        assertTrue(reloaded.snapshot.isEnded)
        assertEquals("lost", reloaded.snapshot.participants.single { it.playerId == playerId }.outcome)
        assertEquals(count, reloaded.plyIndex)
        assertEquals(true, reloaded.payload.games.single().resigned)
        assertEquals(1, reloaded.payload.score("W"))
        assertEquals(last.position, reloaded.position)
        signals.send("ended", boardState(reloaded.position))
    }

    private fun boardState(board: Position): String =
        ((0..25).map { board[it] } + listOf(board.off(Side.WHITE), board.off(Side.BLACK))).joinToString(",")

    private class Signals(private val directory: Path) {
        fun send(name: String, value: String) {
            val staging = Files.createTempFile(directory, "signal-", ".tmp")
            Files.writeString(staging, value)
            Files.move(staging, directory.resolve(name), ATOMIC_MOVE)
        }

        fun await(name: String): String {
            val mark = TimeSource.Monotonic.markNow()
            val path = directory.resolve(name)
            while (mark.elapsedNow() < 60.seconds) {
                if (Files.exists(path)) return Files.readString(path)
                Thread.sleep(50)
            }
            error("Timed out waiting for Swift signal $name")
        }
    }

    private class LocalHttp(private val origin: URI) {
        var token: String? = null

        init {
            require(origin.scheme == "http" && origin.host == "127.0.0.1" &&
                origin.port > 0 && origin.userInfo == null && origin.path.isEmpty())
        }

        private val client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build()

        fun request(method: String, path: String, body: String? = null, discardBody: Boolean = false): String {
            val request = HttpRequest.newBuilder(URI.create("$origin$path"))
                .timeout(Duration.ofSeconds(10))
                .header("X-Tavtav-Client", "android/mixed (0)")
            token?.let { request.header("Authorization", "Bearer $it") }
            if (body != null) request.header("Content-Type", "application/json")
            val payload = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
            val response = client.send(request.method(method, payload).build(), HttpResponse.BodyHandlers.ofString())
            check(response.statusCode() in 200..299) { "$method $path returned HTTP ${response.statusCode()}" }
            return if (discardBody) "" else response.body()
        }

        fun writeBody(revision: Int, write: OnlineWrite): String = JsonObject().apply {
            addProperty("baseRevision", revision)
            addProperty("data", Base64.getEncoder().encodeToString(write.payload.encode().toByteArray(Charsets.UTF_8)))
            write.outcome?.let { addProperty("outcome", it) }
        }.toString()

        fun write(path: String, revision: Int, write: OnlineWrite): MatchSnapshot =
            MatchSnapshot.decode(request("POST", "$path/${write.op}", writeBody(revision, write)))
    }
}
