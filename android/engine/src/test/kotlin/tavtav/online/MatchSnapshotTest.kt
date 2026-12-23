package tavtav.online

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MatchSnapshotTest {
    @Test
    fun activeMatch() {
        val wire = fixture("match-snapshot.json")
        val snapshot = MatchSnapshot.decode(wire.toString())
        assertEquals("m_7f3a9c21d4e5", snapshot.matchId)
        assertEquals(5, snapshot.revision)
        assertEquals("plakoto", snapshot.variant)
        assertEquals(2, snapshot.targetWins)
        assertEquals("W", snapshot.startingPlayer)
        assertEquals("acc_alice0001", snapshot.currentPlayerId)
        assertFalse(snapshot.isEnded)
        assertEquals(1795000000000L, snapshot.createdAt)
        assertEquals(1795000062000L, snapshot.updatedAt)
        assertEquals("Βασίλης", snapshot.participants[1].displayName)
        assertEquals("acc_bob000002", snapshot.participants[1].playerId)
        assertEquals(DiceHandicap(-2, 1, "B"), snapshot.diceHandicap)
        assertEquals(MatchRoll(0, 2, "W", 4, 2, -2, -11.25, 1795000060000L), snapshot.lastRoll)
        assertEquals(Takeback("incoming", 1), snapshot.takeback)
        assertEquals(Base64.getDecoder().decode(wire.get("data").asString).toString(Charsets.UTF_8), snapshot.data)
        assertEquals(
            OutOfTurnRequest(
                "rq_01", "acc_bob000002", """{"kind":"dice","whiteLevel":1,"baseRev":1,"by":"W"}""",
                1795000061000L,
            ),
            snapshot.requests.single(),
        )
    }

    @Test
    fun newMatchWithUnfilledSeatAndAddedField() {
        val snapshot = MatchSnapshot.decode(fixture("match-snapshot-new.json").toString())
        assertEquals("fevga", snapshot.variant)
        assertEquals("B", snapshot.startingPlayer)
        assertEquals("matching", snapshot.participants[1].status)
        assertNull(snapshot.participants[1].playerId)
        assertNull(snapshot.participants[1].displayName)
        assertNull(snapshot.data)
        assertNull(snapshot.lastRoll)
        assertNull(snapshot.takeback)
        assertNull(snapshot.rated)
        assertNull(snapshot.starterRule)
        assertNull(snapshot.turnDeadline)
        assertNull(snapshot.endReason)
        assertEquals(DiceHandicap(0, 0, null), snapshot.diceHandicap)
        assertTrue(snapshot.requests.isEmpty())
    }

    @Test
    fun ratedMatch() {
        val snapshot = MatchSnapshot.decode(fixture("match-snapshot-rated.json").toString())
        assertTrue(snapshot.isEnded)
        assertNull(snapshot.currentPlayerId)
        assertEquals(true, snapshot.rated)
        assertEquals("loser", snapshot.starterRule)
        assertEquals("lost", snapshot.participants[1].outcome)
        assertEquals(Rating(1610, false, 37), snapshot.participants[1].rating)
        assertEquals(RatingChange(1610, 1596, -14), snapshot.participants[1].ratingChange)
        assertEquals(-2, assertNotNull(snapshot.lastRoll).weighted)
    }

    @Test
    fun preservesStateStringsAndOpaqueUtf8() {
        val payload = """{ "future": "Βασίλης" }"""
        val wire = fixture("match-snapshot.json").apply {
            addProperty("data", Base64.getEncoder().encodeToString(payload.toByteArray(Charsets.UTF_8)))
            addProperty("turnDeadline", 1795000080000L)
            addProperty("endReason", "timeout")
            addProperty("starterRule", "futureRule")
            getAsJsonObject("takeback").addProperty("state", "futureState")
            getAsJsonArray("participants")[0].asJsonObject.addProperty("status", "futureStatus")
        }
        val snapshot = MatchSnapshot.decode(wire.toString())
        assertEquals(payload, snapshot.data)
        assertEquals(1795000080000L, snapshot.turnDeadline)
        assertEquals("timeout", snapshot.endReason)
        assertEquals("futureRule", snapshot.starterRule)
        assertEquals(Takeback("futureState", 1), snapshot.takeback)
        assertEquals("futureStatus", snapshot.participants[0].status)
    }

    @Test
    fun rejectsMalformedJsonAndFields() {
        assertFailsWith<JsonParseException> { MatchSnapshot.decode("{matchID:'m_1'}") }
        assertFailsWith<JsonParseException> {
            MatchSnapshot.decode(fixture("match-snapshot-new.json").toString() + " {}")
        }
        rejects { remove("data") }
        rejects { addProperty("isEnded", "false") }
        rejects { addProperty("revision", 1.5) }
        rejects { addProperty("revision", 2147483648L) }
        rejects { getAsJsonObject("lastRoll").remove("die1") }
        rejects { getAsJsonObject("lastRoll").addProperty("die2", 7) }
        rejects { getAsJsonObject("diceHandicap").addProperty("whiteLevel", -5) }
        rejects { getAsJsonArray("participants")[1].asJsonObject.addProperty("color", "W") }
        rejects { addProperty("revision", -1) }
    }

    @Test
    fun rejectsMalformedPayloads() {
        rejects { addProperty("data", "%%%") }
        rejects { addProperty("data", Base64.getEncoder().encodeToString(ByteArray(65537))) }
        rejects { addProperty("data", "/w==") }
        rejects { getAsJsonArray("requests")[0].asJsonObject.addProperty("data", "%%%") }
    }

    private fun rejects(change: JsonObject.() -> Unit) {
        val wire = fixture("match-snapshot.json").apply(change)
        assertFailsWith<JsonParseException> { MatchSnapshot.decode(wire.toString()) }
    }

    private fun fixture(name: String): JsonObject {
        val url = checkNotNull(javaClass.getResource("/server/$name")) { "Missing server fixture $name" }
        return JsonParser.parseString(url.readText()).asJsonObject
    }
}
