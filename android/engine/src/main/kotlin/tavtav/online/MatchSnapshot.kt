package tavtav.online

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64

class MatchSnapshot private constructor(
    val matchId: String,
    val revision: Int,
    val variant: String,
    val targetWins: Int,
    val startingPlayer: String,
    val data: String?,
    val participants: List<Participant>,
    val currentPlayerId: String?,
    val isEnded: Boolean,
    val diceHandicap: DiceHandicap,
    val lastRoll: MatchRoll?,
    val requests: List<OutOfTurnRequest>,
    val createdAt: Long,
    val updatedAt: Long,
    val turnDeadline: Long?,
    val endReason: String?,
    val rated: Boolean?,
    val starterRule: String?,
    val canResignOutOfTurn: Boolean,
    val takeback: Takeback?,
) {
    companion object {
        /** Decodes the envelope with opaque UTF-8 payloads. Throws [JsonParseException] for invalid input. */
        fun decode(json: String): MatchSnapshot {
            val snapshot = parseObject(json, "snapshot")
            return with(snapshot) {
                val seats = objects("participants")
                if (seats.size != 2 || seats.map { it.string("color") }.toSet() != setOf("W", "B")) {
                    invalid("participants", "one seat per side")
                }
                val pending = objects("requests")
                if (pending.size > 50) invalid("requests", "at most 50 requests")
                MatchSnapshot(
                    matchId = string("matchID"),
                    revision = int("revision", 0..Int.MAX_VALUE),
                    variant = string("variant"),
                    targetWins = int("targetWins", 1..2),
                    startingPlayer = side("startingPlayer"),
                    data = required("data").unlessNull()?.payload("data"),
                    participants = seats.map { it.participant() },
                    currentPlayerId = required("currentPlayerID").unlessNull()?.stringValue("currentPlayerID"),
                    isEnded = required("isEnded").booleanValue("isEnded"),
                    diceHandicap = required("diceHandicap").objectValue("diceHandicap").let {
                        DiceHandicap(it.int("whiteLevel", -4..4), it.int("rev", 0..Int.MAX_VALUE), it.optionalString("by"))
                    },
                    lastRoll = required("lastRoll").unlessNull()?.objectValue("lastRoll")?.roll(),
                    requests = pending.map {
                        OutOfTurnRequest(
                            it.string("id"), it.string("from"),
                            it.required("data").payload("requests.data"), it.long("sentAt"),
                        )
                    },
                    createdAt = long("createdAt"),
                    updatedAt = long("updatedAt"),
                    turnDeadline = optional("turnDeadline")?.longValue("turnDeadline"),
                    endReason = optionalString("endReason"),
                    rated = optional("rated")?.booleanValue("rated"),
                    starterRule = optionalString("starterRule"),
                    canResignOutOfTurn = optional("canResignOutOfTurn")?.booleanValue("canResignOutOfTurn") ?: false,
                    takeback = optionalObject("takeback")?.let {
                        Takeback(it.string("state"), it.int("done", 0..Int.MAX_VALUE))
                    },
                )
            }
        }
    }
}

data class Participant(
    val playerId: String?,
    val displayName: String?,
    val color: String,
    val status: String,
    val outcome: String,
    val rating: Rating?,
    val ratingChange: RatingChange?,
)

data class Rating(val value: Int, val provisional: Boolean, val ratedMatches: Int)
data class RatingChange(val before: Int, val after: Int, val delta: Int)
data class DiceHandicap(val whiteLevel: Int, val rev: Int, val by: String?)

data class MatchRoll(
    val gameIndex: Int,
    val plyIndex: Int,
    val player: String,
    val die1: Int,
    val die2: Int,
    val weighted: Int?,
    val beta: Double?,
    val rolledAt: Long,
)

data class OutOfTurnRequest(val id: String, val from: String, val data: String, val sentAt: Long)
data class Takeback(val state: String, val done: Int)

private fun JsonObject.participant() = Participant(
    playerId = required("playerID").unlessNull()?.stringValue("playerID"),
    displayName = required("displayName").unlessNull()?.stringValue("displayName"),
    color = string("color"),
    status = string("status"),
    outcome = string("outcome"),
    rating = optionalObject("rating")?.let {
        Rating(it.int("value"), it.required("provisional").booleanValue("provisional"), it.int("ratedMatches"))
    },
    ratingChange = optionalObject("ratingChange")?.let {
        RatingChange(it.int("before"), it.int("after"), it.int("delta"))
    },
)

private fun JsonObject.roll() = MatchRoll(
    gameIndex = int("gameIndex", 0..MatchPayload.MAX_BYTES),
    plyIndex = int("plyIndex", 0..2000),
    player = side("player"),
    die1 = int("die1", 1..6),
    die2 = int("die2", 1..6),
    weighted = optional("weighted")?.let { int("weighted", -4..4) },
    beta = optional("beta")?.let {
        it.number("beta").toDoubleOrNull()?.takeIf(Double::isFinite) ?: invalid("beta", "a finite number")
    },
    rolledAt = long("rolledAt"),
)

private fun JsonElement.payload(key: String): String {
    val encoded = stringValue(key)
    val limit = MatchPayload.MAX_BYTES
    if (encoded.length > (limit + 2) / 3 * 4) invalid(key, "at most $limit bytes")
    return try {
        val bytes = Base64.getDecoder().decode(encoded)
        if (bytes.size > limit) invalid(key, "at most $limit bytes")
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: IllegalArgumentException) {
        throw JsonParseException("Invalid base64 for $key", e)
    } catch (e: CharacterCodingException) {
        throw JsonParseException("Invalid UTF-8 for $key", e)
    }
}
