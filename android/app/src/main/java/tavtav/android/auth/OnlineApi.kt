package tavtav.android.auth

import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** REST paths are relative to /v1/ and may include a percent-encoded query. */
internal interface OnlineApi {
    suspend fun get(path: String): JsonObject
    suspend fun post(path: String, body: JsonObject = JsonObject()): JsonObject?

    /**
     * Waits for the upgrade. Callbacks run on the socket's background threads and may arrive
     * before this returns. The caller owns the returned socket and any reconnection.
     */
    suspend fun watch(matchId: String, onMessage: (JsonObject) -> Unit, onClosed: () -> Unit): MatchSocket
}

internal interface MatchSocket {
    /** Sends the inner live hand object in a hand message. */
    fun send(hand: JsonObject)
    /** Ends this watch without invoking its onClosed callback. */
    fun close()
}

internal class SessionOnlineApi(
    private val accounts: Accounts,
    private val transport: StagingTransport,
) : OnlineApi {
    override suspend fun get(path: String): JsonObject = requireNotNull(request("GET", path, null))

    override suspend fun post(path: String, body: JsonObject): JsonObject? {
        val action = path.substringBefore('?').substringAfterLast('/')
        val bodyless = body.size() == 0 && action in setOf("accept", "decline", "cancel")
        return request("POST", path, if (bodyless) null else body)
    }

    private suspend fun request(method: String, path: String, body: JsonObject?): JsonObject? =
        accounts.authorized { token ->
            withContext(Dispatchers.IO) { transport.request(method, path, body, token.value) }
        }

    override suspend fun watch(
        matchId: String,
        onMessage: (JsonObject) -> Unit,
        onClosed: () -> Unit,
    ): MatchSocket {
        require(MATCH_ID.matches(matchId)) { "Invalid match ID" }
        return accounts.authorized { token -> transport.watch(matchId, token, onMessage, onClosed) }
    }

    private companion object {
        val MATCH_ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}
