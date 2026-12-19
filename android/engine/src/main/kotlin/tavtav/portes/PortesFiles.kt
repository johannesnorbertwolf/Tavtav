package tavtav.portes

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.Strictness
import java.io.File
import java.io.IOException
import java.util.UUID

/** Use a private, local app directory. Writes are serialized by the game owner.
 * The on-disk keys are independent of class names and Android minification. */
class PortesFiles(private val directory: File) : PortesStore {
    private val json = GsonBuilder().setStrictness(Strictness.STRICT).create()
    private fun file(id: UUID) = File(directory, "$id.json")

    override fun save(record: PortesRecord) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create game directory")
        val target = file(record.id)
        // Do not replace a save that this version cannot understand.
        if (target.exists()) read(target, record.id)
        val bytes = encode(record).toString().toByteArray()
        val tmp = File.createTempFile("game-", ".tmp", directory)
        try {
            tmp.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            // Same-directory rename replaces the previous file atomically on Android.
            if (!tmp.renameTo(target)) throw IOException("Cannot commit game ${record.id}")
        } finally {
            tmp.delete()
        }
    }

    override fun load(id: UUID): PortesRecord? {
        val target = file(id)
        return if (target.exists()) read(target, id) else null
    }

    fun history(): List<PortesRecord> = directory.listFiles().orEmpty().mapNotNull { entry ->
        if (entry.extension != "json") return@mapNotNull null
        val id = try { UUID.fromString(entry.nameWithoutExtension) }
                 catch (_: IllegalArgumentException) { return@mapNotNull null }
        try {
            read(entry, id).also { PortesGame.replay(it) }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }.sortedByDescending { it.startedAtMillis }

    private fun read(path: File, id: UUID): PortesRecord {
        try {
            val obj = json.fromJson(path.readText(), JsonObject::class.java)
            require(obj != null && obj.int("version") == 1 && obj.string("variant") == "portes")
            require(obj.string("id") == id.toString())
            val plies = obj.array("plies").map { elem ->
                require(elem.isJsonObject)
                val ply = elem.asJsonObject
                val steps = ply.array("steps").map {
                    require(it.isJsonArray && it.asJsonArray.size() == 2)
                    Step(it.asJsonArray[0].number(), it.asJsonArray[1].number())
                }
                CompletedTurn(ply.array("dice").roll(), steps)
            }
            return PortesRecord(
                id, requireNotNull(obj.get("startedAtMillis")).digits().toLong(), Side.valueOf(obj.string("starter")),
                obj.optionalSide("computer"), plies,
                if (obj.has("pending")) obj.array("pending").roll() else null,
                obj.optionalSide("winner"), obj.int("points"),
            )
        } catch (e: JsonParseException) {
            throw IOException("Invalid game file $id", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Unsupported or damaged game file $id", e)
        }
    }

    private fun JsonObject.string(key: String): String {
        val value = get(key)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString
    }

    private fun JsonObject.optionalSide(key: String) = if (has(key)) Side.valueOf(string(key)) else null
    private fun JsonObject.int(key: String) = requireNotNull(get(key)).number()
    private fun JsonElement.number() = digits().toInt()
    private fun JsonElement.digits(): String {
        require(isJsonPrimitive && asJsonPrimitive.isNumber)
        return asString
    }
    private fun JsonObject.array(key: String): JsonArray {
        val value = get(key)
        require(value != null && value.isJsonArray)
        return value.asJsonArray
    }
    private fun JsonArray.roll(): Roll {
        require(size() == 2)
        return Roll(get(0).number(), get(1).number())
    }

    private fun pair(a: Int, b: Int) = JsonArray().apply { add(a); add(b) }
    private fun encode(record: PortesRecord) = JsonObject().apply {
        addProperty("version", 1)
        addProperty("variant", "portes")
        addProperty("id", record.id.toString())
        addProperty("startedAtMillis", record.startedAtMillis)
        addProperty("starter", record.starter.name)
        record.computer?.let { addProperty("computer", it.name) }
        add("plies", JsonArray().apply {
            for (ply in record.plies) add(JsonObject().apply {
                add("dice", pair(ply.roll.die1, ply.roll.die2))
                add("steps", JsonArray().apply {
                    for (step in ply.steps) add(pair(step.from, step.to))
                })
            })
        })
        record.pending?.let { add("pending", pair(it.die1, it.die2)) }
        record.winner?.let { addProperty("winner", it.name) }
        addProperty("points", record.points)
    }
}
