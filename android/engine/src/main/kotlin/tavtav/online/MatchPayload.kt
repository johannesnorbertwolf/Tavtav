package tavtav.online

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException

/** Contents of MatchSnapshot.data. Keep field names explicit for both Swift and minified builds. */
data class MatchPayload(
    val schemaVersion: Int = 2,
    val targetWins: Int,
    val startingPlayer: String,
    val colorByPlayerID: Map<String, String>,
    val games: List<GameLog>,
    val variant: String,
    val liveTurn: LiveTurn? = null,
    val diceHandicap: DiceHandicap? = null,
    val loserStarts: Boolean = false,
) {
    init {
        require(schemaVersion in 1..2) { "Unsupported match schema" }
        require(startingPlayer.isSide() && targetWins in 1..2 && games.isNotEmpty())
        require(colorByPlayerID.values.all { it.isSide() } && colorByPlayerID.values.toSet().size == colorByPlayerID.size)
        val scores = mutableMapOf<String, Int>()
        for (i in 0 until games.lastIndex) {
            val game = games[i]
            require(game.finished) { "Unfinished game before the current game" }
            val winner = game.winnerRaw ?: continue
            val score = (scores[winner] ?: 0) + (game.points ?: 1)
            require(score < targetWins) { "Extra game after match result" }
            scores[winner] = score
        }
    }

    /** A draw passes the start to the other side. Legacy matches always alternate. */
    fun starter(game: Int): String {
        require(game in games.indices)
        var side = startingPlayer
        for (i in 0 until game) {
            val previous = if (loserStarts) games[i].winnerRaw ?: side else side
            side = if (previous == "W") "B" else "W"
        }
        return side
    }

    fun score(side: String): Int = games.filter { it.winnerRaw == side }.sumOf { it.points ?: 1 }

    fun encode(): String = JsonObject().apply {
        addProperty("schemaVersion", schemaVersion)
        addProperty("targetWins", targetWins)
        addProperty("startingPlayer", startingPlayer)
        add("colorByPlayerID", JsonObject().apply { colorByPlayerID.forEach { (id, value) -> addProperty(id, value) } })
        addProperty("variant", variant)
        add("games", JsonArray().apply { games.forEach { add(it.json()) } })
        liveTurn?.let { add("liveTurn", it.json()) }
        diceHandicap?.let { dice ->
            add("diceHandicap", JsonObject().apply {
                addProperty("whiteLevel", dice.whiteLevel)
                addProperty("rev", dice.rev)
                dice.by?.let { addProperty("by", it) }
            })
        }
        if (loserStarts) addProperty("loserStarts", true)
    }.toString().also { require(it.toByteArray().size <= MAX_BYTES) }

    companion object {
        internal const val MAX_BYTES = 64 * 1024

        fun decode(json: String): MatchPayload {
            require(json.toByteArray().size <= MAX_BYTES)
            val root = parseObject(json, "match")
            val schema = root.optInt("schemaVersion") ?: 1
            require(schema in 1..2) { "Unsupported match schema" }
            val colors = root.required("colorByPlayerID").objectValue("colorByPlayerID")
            val flat = root.optional("games") == null
            val logs = if (flat) {
                // Older clients sent the first game's plies directly at the top level.
                listOf(GameLog(if (root.optional("plies") == null) emptyList() else root.plies()))
            } else root.objects("games").map {
                GameLog(it.plies(), it.optionalString("winnerRaw"), it.flag("drawn"), it.optInt("points"), it.flag("resigned"))
            }
            return MatchPayload(
                schema, if (flat) 1 else (root.optInt("targetWins") ?: 1).coerceAtLeast(1),
                root.string("startingPlayer"), colors.entrySet().associate { it.key to it.value.stringValue("color") },
                logs.ifEmpty { listOf(GameLog(emptyList())) }, root.optionalString("variant") ?: "plakoto",
                liveTurn = root.transient("liveTurn") {
                    LiveTurn(int("gameIndex"), int("plyIndex"), string("player"), int("die1"), int("die2"), hops(), int("seq"))
                },
                diceHandicap = root.transient("diceHandicap") {
                    DiceHandicap(
                        (optInt("whiteLevel") ?: 0).coerceIn(-4, 4),
                        (optInt("rev") ?: 0).coerceAtLeast(0),
                        optionalString("by"),
                    )
                },
                loserStarts = root.optional("loserStarts")?.let {
                    it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
                } == true,
            )
        }
    }
}

data class GameLog(
    val plies: List<Ply>,
    val winnerRaw: String? = null,
    val drawn: Boolean? = null,
    val points: Int? = null,
    val resigned: Boolean? = null,
) {
    val finished get() = winnerRaw != null || drawn == true
    init {
        require(winnerRaw == null || winnerRaw.isSide() && drawn != true)
        require(points == null || winnerRaw != null && points in 1..2)
        require(resigned != true || winnerRaw != null)
    }

    internal fun json() = JsonObject().apply {
        add("plies", JsonArray().apply { plies.forEach { add(it.json()) } })
        winnerRaw?.let { addProperty("winnerRaw", it) }
        drawn?.let { addProperty("drawn", it) }
        points?.let { addProperty("points", it) }
        resigned?.let { addProperty("resigned", it) }
    }
}

data class Ply(
    val die1: Int,
    val die2: Int,
    val halfMoves: List<List<Int>>,
    val weighted: Int? = null,
    val autoplayed: Boolean? = null,
) {
    init {
        checkSteps(die1, die2, halfMoves)
        require(weighted == null || weighted in -4..4)
    }
    internal fun json() = moveJson(die1, die2, halfMoves).apply {
        weighted?.let { addProperty("weighted", it) }
        autoplayed?.let { addProperty("autoplayed", it) }
    }
}

data class LiveTurn(
    val gameIndex: Int, val plyIndex: Int, val player: String, val die1: Int, val die2: Int,
    val halfMoves: List<List<Int>>, val seq: Int,
) {
    init {
        require(gameIndex >= 0 && plyIndex >= 0 && seq >= 0 && player.isSide())
        checkSteps(die1, die2, halfMoves)
    }
    internal fun json() = moveJson(die1, die2, halfMoves).apply {
        addProperty("gameIndex", gameIndex)
        addProperty("plyIndex", plyIndex)
        addProperty("player", player)
        addProperty("seq", seq)
    }
}

private fun String.isSide() = this == "W" || this == "B"
private fun JsonObject.optInt(key: String) = optional(key)?.intValue(key)
private fun JsonObject.flag(key: String) = optional(key)?.booleanValue(key)
private fun JsonObject.plies() = objects("plies").map {
    Ply(it.int("die1"), it.int("die2"), it.hops(), it.optInt("weighted"), it.flag("autoplayed"))
}

private fun JsonObject.hops(): List<List<Int>> {
    val moves = required("halfMoves")
    require(moves.isJsonArray)
    return moves.asJsonArray.map { pair ->
        require(pair.isJsonArray && pair.asJsonArray.size() == 2)
        pair.asJsonArray.map { it.intValue("point") }
    }
}

private fun checkSteps(a: Int, b: Int, moves: List<List<Int>>) {
    require(a in 1..6 && b in 1..6 && moves.size <= (if (a == b) 4 else 2))
    require(moves.all { pair -> pair.size == 2 && pair.all { it in 0..25 } })
}

private fun moveJson(a: Int, b: Int, steps: List<List<Int>>) = JsonObject().apply {
    addProperty("die1", a)
    addProperty("die2", b)
    add("halfMoves", JsonArray().apply {
        for ((from, to) in steps) add(JsonArray().apply {
            add(from)
            add(to)
        })
    })
}

// Swift discards invalid optional previews without losing the underlying match.
private inline fun <T> JsonObject.transient(key: String, read: JsonObject.() -> T): T? = try {
    optional(key)?.objectValue(key)?.read()
} catch (_: JsonParseException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
