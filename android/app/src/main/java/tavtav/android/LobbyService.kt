package tavtav.android

import com.google.gson.JsonObject
import tavtav.android.auth.OnlineApi
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

private const val PORTES = "portes"
private val routeId = Regex("[A-Za-z0-9_-]{1,64}")
private val inviteCode = Regex("[A-Z0-9]{6,12}")

internal enum class LobbyFormat(val targetWins: Int, val label: Int) {
    SINGLE(1, R.string.lobby_single),
    BEST_OF_THREE(2, R.string.lobby_best_of_three);

    companion object {
        fun from(row: JsonObject): LobbyFormat? =
            if (row.text("variant") == PORTES) entries.find { it.targetWins == row["targetWins"]?.asInt }
            else null
    }
}

internal enum class LobbyMatchStatus { INCOMING, YOUR_TURN, THEIR_TURN, SENT, OPEN_SEAT, FINISHED }

internal data class LobbyMatch(
    val id: String,
    val format: LobbyFormat,
    val opponent: String?,
    val status: LobbyMatchStatus,
    val code: String?,
    val updatedAt: Long? = null,
)

internal data class LobbyFinishedPage(val matches: List<LobbyMatch>, val nextCursor: String?)

internal data class LobbyInvite(val code: String, val format: LobbyFormat)
internal data class LobbyInvitePreview(val invite: LobbyInvite, val inviter: String)
internal data class LobbyPlayer(val id: String, val name: String, val canChallenge: Boolean)
internal class LobbyFailure(val messageRes: Int) : Exception()

internal fun normalizeLobbyCode(raw: String): String? {
    val trimmed = raw.trim()
    val code = if ('/' in trimmed) {
        val url = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (url.scheme?.lowercase(Locale.ROOT) !in listOf("http", "https") || url.host == null) return null
        Regex("/join/([A-Za-z0-9]{6,12})/?").matchEntire(url.rawPath.orEmpty())
            ?.groupValues?.get(1) ?: return null
    } else {
        trimmed.filterNot { it.isWhitespace() || it == '-' }
    }
    return code.uppercase(Locale.ROOT).takeIf(inviteCode::matches)
}

internal fun lobbySearchQuery(raw: String): String? {
    val query = raw.trim().removePrefix("@").trim()
    return query.takeIf { it.codePointCount(0, it.length) in 2..20 }
}

internal class LobbyService(private val api: OnlineApi, private val playerId: String) {
    suspend fun matches(): List<LobbyMatch> {
        val rows = linkedMapOf<String, LobbyMatch>()
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val path = "matches?state=active" + cursor?.let { "&cursor=${encode(it)}" }.orEmpty()
            val page = api.get(path)
            for (element in page.getAsJsonArray("matches")) {
                parseMatch(element.asJsonObject)?.let { rows.putIfAbsent(it.id, it) }
            }
            cursor = page.text("nextCursor")
            check(cursor == null || seen.add(cursor))
        } while (cursor != null)
        return rows.values.toList()
    }

    suspend fun finishedMatches(cursor: String? = null): LobbyFinishedPage {
        val path = "matches?state=ended" + cursor?.let { "&cursor=${encode(it)}" }.orEmpty()
        val page = api.get(path)
        val matches = page.getAsJsonArray("matches").mapNotNull { element ->
            parseMatch(element.asJsonObject, finished = true)
        }
        val nextCursor = page.text("nextCursor")
        check(nextCursor == null || nextCursor != cursor)
        return LobbyFinishedPage(matches, nextCursor)
    }

    suspend fun preview(raw: String): LobbyInvitePreview {
        val code = normalizeLobbyCode(raw) ?: throw LobbyFailure(R.string.lobby_invalid_code)
        val reply = api.get("invites/$code")
        check(reply.text("code") == code)
        val format = LobbyFormat.from(reply) ?: throw LobbyFailure(R.string.lobby_other_game)
        if (reply.text("status") != "open") throw LobbyFailure(R.string.lobby_closed)
        val from = reply.getAsJsonObject("from")
        if (from.text("playerID") == playerId) throw LobbyFailure(R.string.lobby_own_invite)
        return LobbyInvitePreview(LobbyInvite(code, format), requireNotNull(from.text("displayName")))
    }

    suspend fun join(preview: LobbyInvitePreview): String {
        val code = preview.invite.code
        check(inviteCode.matches(code))
        return playable(requireNotNull(api.post("invites/$code/accept")), preview.invite.format)
    }

    suspend fun create(format: LobbyFormat): LobbyInvite {
        val reply = requireNotNull(api.post("invites", format.body()))
        check(LobbyFormat.from(reply.getAsJsonObject("match")) == format)
        val code = requireNotNull(reply.text("code"))
        check(inviteCode.matches(code))
        return LobbyInvite(code, format)
    }

    suspend fun search(query: String): List<LobbyPlayer> {
        val reply = api.get("players?q=${encode(query)}")
        return reply.getAsJsonArray("players").map { element ->
            val row = element.asJsonObject
            LobbyPlayer(requireNotNull(row.text("playerID")), requireNotNull(row.text("displayName")),
                row["canChallenge"]?.asBoolean == true)
        }.filter { it.id != playerId }
    }

    suspend fun challenge(player: LobbyPlayer, format: LobbyFormat) {
        check(player.id != playerId && player.canChallenge)
        // The server can return an already accepted match if challenges crossed.
        // Leave it in the lobby until the player chooses to open it.
        api.post("matches", format.body().apply { addProperty("opponentID", player.id) })
    }

    suspend fun accept(match: LobbyMatch): String {
        check(match.status == LobbyMatchStatus.INCOMING && routeId.matches(match.id))
        return playable(requireNotNull(api.post("matches/${match.id}/accept")), match.format, match.id)
    }

    suspend fun decline(match: LobbyMatch) {
        check(match.status == LobbyMatchStatus.INCOMING && routeId.matches(match.id))
        api.post("matches/${match.id}/decline")
    }

    suspend fun resume(match: LobbyMatch): String {
        check(match.status in listOf(LobbyMatchStatus.YOUR_TURN, LobbyMatchStatus.THEIR_TURN))
        check(routeId.matches(match.id))
        return playable(api.get("matches/${match.id}"), match.format, match.id)
    }

    private fun playable(row: JsonObject, format: LobbyFormat, expectedId: String? = null): String {
        val id = requireNotNull(row.text("matchID"))
        check(routeId.matches(id) && (expectedId == null || expectedId == id))
        if (LobbyFormat.from(row) != format) throw LobbyFailure(R.string.lobby_other_game)
        val players = row.getAsJsonArray("participants").map { it.asJsonObject }
        if (row["isEnded"]?.asBoolean != false || players.size != 2 ||
            players.any { it.text("playerID").isNullOrEmpty() || it.text("status") != "active" } ||
            players.none { it.text("playerID") == playerId }
        ) throw LobbyFailure(R.string.lobby_match_unavailable)
        return id
    }

    private fun parseMatch(row: JsonObject, finished: Boolean = false): LobbyMatch? {
        val format = LobbyFormat.from(row) ?: return null
        val id = row.text("matchID")?.takeIf(routeId::matches) ?: return null
        val opponent = row.getAsJsonObject("opponent")
        val opponentId = opponent.text("playerID")
        val challenge = row.getAsJsonObject("challenge")?.text("status")
        val state = row.text("state")
        if (finished) {
            // Ended index rows also include invitations and matches that expired before play.
            if (state != "ended" || opponentId == null ||
                row.text("outcome") in listOf(null, "none") || row.text("endReason") == "notPlayed" ||
                (challenge != null && challenge != "accepted")
            ) return null
            return LobbyMatch(id, format, opponent.text("displayName"), LobbyMatchStatus.FINISHED,
                code = null, updatedAt = row.text("updatedAt")?.toLongOrNull())
        }
        if (challenge != null && challenge !in listOf("pending", "accepted")) return null
        val code = row.getAsJsonObject("invite")?.text("code")?.takeIf(inviteCode::matches)
        val status = when {
            state == "invited" && opponentId != null -> LobbyMatchStatus.INCOMING
            state !in listOf("yourTurn", "theirTurn", "waitingForOpponent") -> return null
            opponentId == null -> {
                if (code == null) return null
                LobbyMatchStatus.OPEN_SEAT
            }
            challenge == "pending" || state == "waitingForOpponent" -> LobbyMatchStatus.SENT
            state == "yourTurn" -> LobbyMatchStatus.YOUR_TURN
            else -> LobbyMatchStatus.THEIR_TURN
        }
        return LobbyMatch(id, format, opponent.text("displayName"), status, code)
    }
}

private fun LobbyFormat.body() = JsonObject().apply {
    addProperty("variant", PORTES)
    addProperty("targetWins", targetWins)
}

private fun JsonObject.text(name: String): String? = get(name)?.takeUnless { it.isJsonNull }?.asString

private fun encode(raw: String): String =
    URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")
