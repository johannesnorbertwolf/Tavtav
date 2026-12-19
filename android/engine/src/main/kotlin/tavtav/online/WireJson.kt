package tavtav.online

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.Strictness

// Gson's convenience accessors coerce quoted numbers and booleans. Require
// the same JSON types as Swift, independent of Kotlin reflection or R8 names.
private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

internal fun parseObject(json: String, key: String) = gson.fromJson(json, JsonElement::class.java).objectValue(key)

internal fun JsonObject.side(key: String) = string(key).takeIf { it == "W" || it == "B" } ?: invalid(key, "W or B")
internal fun JsonObject.int(key: String, range: IntRange) =
    int(key).takeIf { it in range } ?: invalid(key, "an integer in $range")

internal fun invalid(key: String, expected: String): Nothing =
    throw JsonParseException("Expected $expected for $key")

internal fun JsonObject.required(key: String): JsonElement = get(key) ?: invalid(key, "a field")
internal fun JsonElement.unlessNull(): JsonElement? = takeUnless { it.isJsonNull }
internal fun JsonObject.optional(key: String) = get(key)?.unlessNull()
internal fun JsonObject.string(key: String) = required(key).stringValue(key)
internal fun JsonObject.optionalString(key: String) = optional(key)?.stringValue(key)
internal fun JsonObject.optionalObject(key: String) = optional(key)?.objectValue(key)
internal fun JsonObject.int(key: String) = required(key).intValue(key)
internal fun JsonObject.long(key: String) = required(key).longValue(key)

internal fun JsonObject.objects(key: String): List<JsonObject> {
    val value = required(key)
    if (!value.isJsonArray) invalid(key, "an array")
    return value.asJsonArray.mapIndexed { index, item -> item.objectValue("$key[$index]") }
}

internal fun JsonElement?.objectValue(key: String): JsonObject =
    if (this != null && isJsonObject) asJsonObject else invalid(key, "an object")

internal fun JsonElement.stringValue(key: String): String =
    if (isJsonPrimitive && asJsonPrimitive.isString) asString else invalid(key, "a string")

internal fun JsonElement.booleanValue(key: String): Boolean =
    if (isJsonPrimitive && asJsonPrimitive.isBoolean) asBoolean else invalid(key, "a boolean")

internal fun JsonElement.number(key: String): String =
    if (isJsonPrimitive && asJsonPrimitive.isNumber) asString else invalid(key, "a number")

internal fun JsonElement.intValue(key: String): Int {
    val value = longValue(key)
    if (value !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) invalid(key, "a 32-bit integer")
    return value.toInt()
}

internal fun JsonElement.longValue(key: String): Long {
    val decimal = number(key).toBigDecimalOrNull() ?: invalid(key, "an integer")
    return try {
        decimal.longValueExact()
    } catch (e: ArithmeticException) {
        throw JsonParseException("Expected a 64-bit integer for $key", e)
    }
}
