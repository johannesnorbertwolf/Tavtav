package tavtav.android

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import tavtav.android.auth.MatchSocket
import tavtav.android.auth.OnlineApi

class LobbyServiceTest {
    @Test fun normalizesTypedCodesAndPastedLinks() {
        assertEquals("AB23CD", normalizeLobbyCode(" ab-23 cd "))
        assertEquals("AB23CD", normalizeLobbyCode("https://example.test/join/ab23cd"))
        assertNull(normalizeLobbyCode("AB23?D"))
        assertNull(normalizeLobbyCode("https://example.test/a/join/AB23CD"))
        assertNull(normalizeLobbyCode("javascript:/join/AB23CD"))
        assertNull(normalizeLobbyCode("AB2"))
    }

    @Test fun previewsBothFormatsBeforeAccepting() = runBlocking {
        for (format in LobbyFormat.entries) {
            val api = FakeLobbyApi().apply {
                reads["invites/AB23CD"] = preview(target = format.targetWins)
                replies["invites/AB23CD/accept"] = snapshot(target = format.targetWins)
            }
            val lobby = LobbyService(api, "acc_me")
            val result = lobby.preview("ab23-cd")
            assertEquals(LobbyInvitePreview(LobbyInvite("AB23CD", format), "Alex"), result)
            assertTrue(api.writes.isEmpty())
            assertEquals("m_play", lobby.join(result))
            assertEquals(listOf("invites/AB23CD/accept" to JsonObject()), api.writes)
        }
    }

    @Test fun unavailablePreviewsNeverPost() = runBlocking {
        val cases = listOf(
            preview(variant = "fevga") to R.string.lobby_other_game,
            preview(target = 3) to R.string.lobby_other_game,
            preview(status = "expired") to R.string.lobby_closed,
            preview(inviter = "acc_me") to R.string.lobby_own_invite,
        )
        for ((reply, message) in cases) {
            val api = FakeLobbyApi().apply { reads["invites/AB23CD"] = reply }
            val lobby = LobbyService(api, "acc_me")
            assertEquals(message, runCatching { lobby.preview("AB23CD") }.exceptionOrNull()
                .let { (it as LobbyFailure).messageRes })
            assertTrue(api.writes.isEmpty())
        }
    }

    @Test fun createsPortesInvitesWithRequestedLength() = runBlocking {
        for (format in LobbyFormat.entries) {
            val api = FakeLobbyApi().apply {
                replies["invites"] = json("""{"code":"AB23CD","match":${snapshot(target = format.targetWins)}}""")
            }
            val lobby = LobbyService(api, "acc_me")
            assertEquals(LobbyInvite("AB23CD", format), lobby.create(format))
            assertEquals(listOf("invites" to json("""{"variant":"portes","targetWins":${format.targetWins}}""")),
                api.writes)
        }
    }

    @Test fun searchesAnEncodedNameAndChallengesForPortes() = runBlocking {
        val api = FakeLobbyApi().apply {
            reads["players?q=Zo%C3%AB%20A"] = json(
                """{"players":[{"playerID":"acc_zoe","displayName":"Zoë A","canChallenge":true}]}""",
            )
            replies["matches"] = snapshot(target = 2)
        }
        val lobby = LobbyService(api, "acc_me")
        val opponent = lobby.search(requireNotNull(lobbySearchQuery(" @Zoë A "))).single()
        assertEquals(LobbyPlayer("acc_zoe", "Zoë A", true), opponent)
        lobby.challenge(opponent, LobbyFormat.BEST_OF_THREE)
        assertEquals(listOf("matches" to json("""{"variant":"portes","targetWins":2,"opponentID":"acc_zoe"}""")),
            api.writes)
    }

    @Test fun listsPagedPortesRowsAndKeepsPendingChallengesOutOfResume() = runBlocking {
        val api = FakeLobbyApi().apply {
            reads["matches?state=active"] = json(
                """{"matches":[
                    ${row("m_fevga", "yourTurn", variant = "fevga")},
                    ${row("m_in", "invited", extra = ""","challenge":{"status":"pending"}""")},
                    ${row("m_wait", "yourTurn", extra = ""","challenge":{"status":"pending"}""")},
                    ${row("m_expired", "invited", extra = ""","challenge":{"status":"expired"}""")}
                ],"nextCursor":"100~m_expired"}""",
            )
            reads["matches?state=active&cursor=100%7Em_expired"] = json(
                """{"matches":[
                    ${row("m_code", "yourTurn", opponent = "null", extra = ""","invite":{"code":"AB23CD"}""")},
                    ${row("m_play", "theirTurn")}
                ],"nextCursor":null}""",
            )
            reads["matches/m_play"] = snapshot()
            replies["matches/m_in/accept"] = snapshot(id = "m_in")
            replies["matches/m_in/decline"] = null
        }
        val lobby = LobbyService(api, "acc_me")
        val (incoming, sent, invite, playable) = lobby.matches()
        assertEquals(LobbyMatchStatus.INCOMING, incoming.status)
        assertEquals(LobbyMatchStatus.SENT, sent.status)
        assertEquals(LobbyMatchStatus.OPEN_SEAT, invite.status)
        assertEquals("AB23CD", invite.code)
        assertEquals(LobbyMatchStatus.THEIR_TURN, playable.status)
        assertEquals("m_play", lobby.resume(playable))
        assertEquals("m_in", lobby.accept(incoming))
        lobby.decline(incoming)
        assertEquals(listOf("matches/m_in/accept", "matches/m_in/decline"), api.writes.map { it.first })
    }

    @Test fun staleResumeVerifiesTheMatchIsStillPlayable() = runBlocking {
        val match = LobbyMatch("m_play", LobbyFormat.SINGLE, "Alex", LobbyMatchStatus.YOUR_TURN, null)
        val api = FakeLobbyApi().apply {
            reads["matches/m_play"] = snapshot().apply {
                getAsJsonArray("participants")[1].asJsonObject.addProperty("status", "invited")
            }
        }
        val lobby = LobbyService(api, "acc_me")
        assertEquals(R.string.lobby_match_unavailable,
            (runCatching { lobby.resume(match) }.exceptionOrNull() as LobbyFailure).messageRes)
    }

    @Test fun finishedMatchesFilterUnplayedRowsAndReturnOnePageAtATime() = runBlocking {
        val api = FakeLobbyApi().apply {
            reads["matches?state=ended"] = json(
                """{"matches":[
                    ${row("m_fevga", "ended", variant = "fevga", extra = ""","outcome":"won"""")},
                    ${row("m_active", "yourTurn")},
                    ${row("m_declined", "ended", extra = ""","outcome":"won","challenge":{"status":"declined"}""")},
                    ${row("m_unplayed", "ended", extra = ""","outcome":"none","endReason":"notPlayed"""")},
                    ${row("m_empty", "ended", opponent = "null", extra = ""","outcome":"quit"""")},
                    ${row("m_new", "ended", extra = ""","outcome":"won","updatedAt":1700000000000""")}
                ],"nextCursor":"100~m_new"}""",
            )
        }
        val lobby = LobbyService(api, "acc_me")
        val first = lobby.finishedMatches()
        assertEquals("100~m_new", first.nextCursor)
        assertEquals(
            LobbyMatch("m_new", LobbyFormat.SINGLE, "Alex", LobbyMatchStatus.FINISHED, null, 1700000000000L),
            first.matches.single(),
        )

        api.reads["matches?state=ended&cursor=100%7Em_new"] = json(
            """{"matches":[${row("m_older", "ended", extra = ""","outcome":"lost","challenge":{"status":"accepted"}""")}],
                "nextCursor":null}""",
        )
        val older = lobby.finishedMatches(first.nextCursor)
        assertEquals("m_older", older.matches.single().id)
        assertNull(older.nextCursor)
        assertTrue(api.writes.isEmpty())
    }

    private fun preview(target: Int = 1, variant: String = "portes", status: String = "open",
                        inviter: String = "acc_alex") = json(
        """{"code":"AB23CD","from":{"playerID":"$inviter","displayName":"Alex"},"variant":"$variant",
            "targetWins":$target,"status":"$status","expiresAt":100}""",
    )

    private fun snapshot(id: String = "m_play", target: Int = 1) = json(
        """{"matchID":"$id","variant":"portes","targetWins":$target,"isEnded":false,
            "participants":[{"playerID":"acc_me","status":"active"},{"playerID":"acc_alex","status":"active"}]}""",
    )

    private fun row(id: String, state: String, variant: String = "portes",
                    opponent: String = "\"acc_alex\"", extra: String = "") = """
        {"matchID":"$id","variant":"$variant","targetWins":1,"state":"$state",
         "opponent":{"playerID":$opponent,"displayName":"Alex"}$extra}
    """.trimIndent()

    private fun json(raw: String) = JsonParser.parseString(raw).asJsonObject

    private class FakeLobbyApi : OnlineApi {
        val reads = mutableMapOf<String, JsonObject>()
        val replies = mutableMapOf<String, JsonObject?>()
        val writes = mutableListOf<Pair<String, JsonObject>>()

        override suspend fun get(path: String) = reads.getValue(path)
        override suspend fun post(path: String, body: JsonObject): JsonObject? {
            writes.add(path to body.deepCopy())
            return replies.getValue(path)
        }

        override suspend fun watch(matchId: String, onMessage: (JsonObject) -> Unit, onClosed: () -> Unit):
            MatchSocket = error("The lobby uses foreground polling")
    }
}
