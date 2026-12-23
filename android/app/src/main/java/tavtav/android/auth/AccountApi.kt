package tavtav.android.auth

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val STAGING = "https://tavtav-server-staging.tavtav.workers.dev"
internal val opaqueKey = Regex("[A-Za-z0-9_-]{43}")
private val random = SecureRandom()

internal fun nonce(): String = Base64.getUrlEncoder().withoutPadding()
    .encodeToString(ByteArray(32).also(random::nextBytes))

internal fun nonceHash(raw: String): String = MessageDigest.getInstance("SHA-256")
    .digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }

internal class AccountFailure(val status: Int, val tokenExpired: Boolean = false) : Exception()

internal fun interface AccountTransport {
    fun request(path: String, data: JsonObject?, bearer: String?): JsonObject?
}

/** All authenticated traffic goes to the configured HTTPS origin. */
internal class StagingTransport(
    private val client: String,
    private val origin: HttpUrl = STAGING.toHttpUrl(),
    http: OkHttpClient = OkHttpClient(),
    private val socketPingIntervalMs: Long = 30_000,
) : AccountTransport {
    private val http = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    init {
        require(origin.isHttps && origin.username.isEmpty() && origin.password.isEmpty())
    }

    override fun request(path: String, data: JsonObject?, bearer: String?): JsonObject? {
        val method = when {
            data == null -> "GET"
            path == "account" -> "PATCH"
            else -> "POST"
        }
        return request(method, path, data, bearer)
    }

    fun request(method: String, path: String, data: JsonObject?, bearer: String?): JsonObject? {
        val payload = data?.toString()?.toRequestBody(JSON)
            ?: if (method == "POST") ByteArray(0).toRequestBody() else null
        val body = payload?.let {
            object : RequestBody() {
                override fun contentType() = it.contentType()
                override fun contentLength() = it.contentLength()
                override fun writeTo(sink: okio.BufferedSink) = it.writeTo(sink)
                // In particular, a refresh token may be consumed even if its response is lost.
                override fun isOneShot() = true
            }
        }
        val request = requestBuilder(path, bearer).method(method, body).build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw response.accountFailure()
            if (response.code == 204) null else response.body?.charStream()?.let {
                JsonParser.parseReader(it).asJsonObject
            }
        }
    }

    suspend fun watch(
        matchId: String,
        token: AccessToken,
        onMessage: (JsonObject) -> Unit,
        onClosed: () -> Unit,
    ): MatchSocket = openMatchSocket(
        http, requestBuilder("matches/$matchId/socket", token.value).build(), token,
        onMessage, onClosed, socketPingIntervalMs,
    )

    private fun requestBuilder(path: String, bearer: String?): Request.Builder {
        val endpoint = path.substringBefore('?')
        require(endpoint.isNotEmpty() && !endpoint.startsWith('/') && '#' !in path) { "Invalid API path" }
        val url = origin.newBuilder().encodedPath("/v1/$endpoint")
            .encodedQuery(path.substringAfter('?', "").takeIf { '?' in path }).fragment(null).build()
        require(url.encodedPath == "/v1/$endpoint") { "Invalid API path" }
        return Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("X-Tavtav-Client", client)
            .header("X-Tavtav-Features", "takeback,resign-out-of-turn")
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

internal fun Response.accountFailure(): AccountFailure = AccountFailure(
    code,
    tokenExpired = code == 401 && runCatching {
        val json = JsonParser.parseString(peekBody(8192).string()).asJsonObject
        json.getAsJsonObject("error")?.get("code")?.asString == "token_expired"
    }.getOrDefault(false),
)

internal class AccessToken(val value: String) {
    @Volatile var expired = false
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

/** Blocking account operations run on an IO dispatcher under [serialized]. Only the server-issued session and
 * the unfinished Apple challenge ever reach encrypted app-private storage. */
internal class Accounts(
    private val http: AccountTransport,
    private val session: AccountStore,
    private val pending: AccountStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private var access: AccessToken? = null

    suspend fun <T> serialized(action: suspend () -> T): T = mutex.withLock { action() }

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
            throw AccountFailure(401)
        }
        if (current["accessExpiresAt"].asLong > now() + 60_000 && !token(current).expired) return current
        val body = fields("refreshToken" to current["refreshToken"].asString)
        val next = requireNotNull(http.request("auth/refresh", body, null))
        save(next, current.getAsJsonObject("account")["id"].asString)
        return next
    }

    private fun token(row: JsonObject): AccessToken {
        val value = row["accessToken"].asString
        return access?.takeIf { it.value == value } ?: AccessToken(value).also { access = it }
    }

    suspend fun <T> authorized(request: suspend (AccessToken) -> T): T = serialized {
        try {
            val current = withContext(Dispatchers.IO) { token(active()) }
            try {
                request(current)
            } catch (e: AccountFailure) {
                if (!e.tokenExpired) throw e
                current.expired = true
                request(withContext(Dispatchers.IO) { token(active()) })
            }
        } catch (e: AccountFailure) {
            if (e.status == 401) withContext(Dispatchers.IO) { clearSession() }
            throw e
        }
    }

    private fun clearSession() {
        access = null
        session.clear()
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
            if (e.status == 401) clearSession()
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
            clearSession()
        }
    }
}
