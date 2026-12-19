package tavtav.android.auth

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

internal const val STAGING = "https://tavtav-server-staging.tavtav.workers.dev"
internal val opaqueKey = Regex("[A-Za-z0-9_-]{43}")
private val random = SecureRandom()

internal fun nonce(): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(32).also(random::nextBytes))

internal fun nonceHash(raw: String): String = MessageDigest.getInstance("SHA-256")
    .digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }

internal class AccountFailure(val status: Int) : Exception()

internal fun interface AccountTransport {
    fun request(path: String, data: JsonObject?, bearer: String?): JsonObject?
}

/** Only sends credentials to the configured HTTPS host. Never retry a rotating token. */
internal class StagingTransport(private val client: String) : AccountTransport {
    override fun request(path: String, data: JsonObject?, bearer: String?): JsonObject? {
        val connection = URL("$STAGING/v1/$path").openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            connection.useCaches = false
            connection.requestMethod = when {
                data == null -> "GET"
                path == "account" -> "PATCH"
                else -> "POST"
            }
            connection.setRequestProperty("X-Tavtav-Client", client)
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            if (data != null) {
                val bytes = data.toString().toByteArray()
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                connection.errorStream?.close()
                throw AccountFailure(status)
            }
            if (status == 204) null else connection.inputStream.bufferedReader().use {
                JsonParser.parseReader(it).asJsonObject
            }
        } finally {
            connection.disconnect()
        }
    }
}

internal data class PlayerAccount(val id: String, val displayName: String, val nameChosen: Boolean, val rating: Int?) {
    companion object {
        fun parse(row: JsonObject) = PlayerAccount(
            row["id"].asString.also { require(it.isNotBlank()) },
            row["displayName"].asString,
            row["nameChosen"]?.asBoolean ?: true,
            row.getAsJsonObject("rating")?.get("value")?.asInt,
        )
    }
}

internal interface AccountStore {
    fun read(): String?
    fun write(value: String)
    fun clear()
}

private fun fields(vararg values: Pair<String, String>) = JsonObject().apply {
    for ((name, value) in values) addProperty(name, value)
}

/** Called serially on an IO dispatcher. Only the server-issued session and
 * the unfinished Apple challenge ever reach encrypted app-private storage. */
internal class Accounts(
    private val http: AccountTransport,
    private val session: AccountStore,
    private val pending: AccountStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private fun save(row: JsonObject, expectedId: String? = null): PlayerAccount {
        val account = PlayerAccount.parse(row.getAsJsonObject("account"))
        require(expectedId == null || account.id == expectedId)
        require(row["accessToken"].asString.isNotBlank() && row["refreshToken"].asString.isNotBlank())
        require(row["refreshExpiresAt"].asLong > now() && row["accessExpiresAt"].asLong > now())
        session.write(row.toString())
        return account
    }

    private fun read(): JsonObject? = session.read()?.let { JsonParser.parseString(it).asJsonObject }

    fun cached(): PlayerAccount? = read()?.let { PlayerAccount.parse(it.getAsJsonObject("account")) }

    fun google(token: String, raw: String): PlayerAccount {
        pending.clear()
        return save(requireNotNull(http.request("auth/google", fields("idToken" to token, "nonce" to raw), null)))
    }

    fun startApple(): String {
        val raw = nonce()
        val digest = nonceHash(raw)
        val reply = requireNotNull(http.request("auth/apple/start", fields("nonceHash" to digest), null))
        val url = URI(reply["url"].asString)
        require(url.scheme == "https" && url.rawAuthority == "appleid.apple.com" &&
            url.rawPath == "/auth/authorize" && url.fragment == null)
        val parts = url.rawQuery.split('&')
        val state = parts.single { it.startsWith("state=") }.substringAfter('=')
        require(opaqueKey.matches(state) && parts.single { it.startsWith("nonce=") } == "nonce=$digest")
        pending.write(fields("state" to state, "nonce" to raw, "expires" to (now() + 300_000).toString()).toString())
        return url.toASCIIString()
    }

    fun cancelApple() = pending.clear()

    fun finishApple(state: String, ticket: String): PlayerAccount? {
        require(opaqueKey.matches(state) && opaqueKey.matches(ticket))
        val handoff = pending.read()?.let { JsonParser.parseString(it).asJsonObject } ?: throw AccountFailure(401)
        if (state != handoff["state"].asString) throw AccountFailure(401)
        pending.clear()
        if (now() >= handoff["expires"].asLong || read() != null) throw AccountFailure(401)
        val json = fields("state" to state, "ticket" to ticket, "nonce" to handoff["nonce"].asString)
        return http.request("auth/apple/finish", json, null)?.let { save(it) }
    }

    private fun active(): JsonObject {
        val current = read() ?: throw AccountFailure(401)
        if (current["refreshExpiresAt"].asLong <= now()) {
            session.clear()
            throw AccountFailure(401)
        }
        if (current["accessExpiresAt"].asLong > now() + 60_000) return current
        val body = fields("refreshToken" to current["refreshToken"].asString)
        val next = requireNotNull(http.request("auth/refresh", body, null))
        save(next, current.getAsJsonObject("account")["id"].asString)
        return next
    }

    fun account(name: String? = null): PlayerAccount {
        try {
            val current = active()
            val profile = requireNotNull(http.request("account", name?.let { fields("displayName" to it) },
                current["accessToken"].asString))
            val id = current.getAsJsonObject("account")["id"].asString
            current.add("account", profile)
            return save(current, id)
        } catch (e: AccountFailure) {
            if (e.status == 401) session.clear()
            throw e
        }
    }

    /** Local sign-out must also work in airplane mode. */
    fun signOut(): Boolean {
        return try {
            pending.clear()
            val auth = active()
            http.request("auth/logout", fields("refreshToken" to auth["refreshToken"].asString), auth["accessToken"].asString)
            true
        } catch (_: IOException) {
            false
        } catch (e: AccountFailure) {
            e.status == 401
        } finally {
            session.clear()
        }
    }
}
