package tavtav.android.auth

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resumeWithException

internal suspend fun openMatchSocket(
    http: OkHttpClient,
    request: Request,
    token: AccessToken,
    onMessage: (JsonObject) -> Unit,
    onClosed: () -> Unit,
    pingIntervalMs: Long,
): MatchSocket = suspendCancellableCoroutine { continuation ->
    val connection = MatchConnection(continuation, token, onMessage, onClosed, pingIntervalMs)
    val socket = http.newWebSocket(request, connection)
    continuation.invokeOnCancellation {
        connection.abandon()
        socket.cancel()
    }
}

private class MatchConnection(
    ready: CancellableContinuation<MatchSocket>,
    private val token: AccessToken,
    private val onMessage: (JsonObject) -> Unit,
    private val onClosed: () -> Unit,
    pingIntervalMs: Long,
) : WebSocketListener(), MatchSocket {
    private val pending = AtomicReference<CancellableContinuation<MatchSocket>?>(ready)
    private val closed = AtomicBoolean(false)
    private val waitingForPong = AtomicBoolean(false)
    @Volatile private var socket: WebSocket? = null

    private val keepalive = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
        while (isActive) {
            delay(pingIntervalMs)
            val current = socket ?: return@launch
            if (waitingForPong.getAndSet(true) || !current.send("""{"type":"ping"}""")) {
                current.cancel()
                finish()
                return@launch
            }
        }
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        socket = webSocket
        val result = pending.getAndSet(null) ?: return
        keepalive.start()
        result.resume(this) { _, connection, _ -> connection.close() }
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (closed.get()) return
        val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        if (json["type"]?.takeIf { it.isJsonPrimitive }?.asString == "pong") {
            waitingForPong.set(false)
        } else {
            onMessage(json)
        }
    }

    override fun send(hand: JsonObject) {
        if (closed.get()) return
        socket?.send(JsonObject().apply {
            addProperty("type", "hand")
            add("hand", hand)
        }.toString())
    }

    override fun close() {
        if (abandon()) socket?.close(1000, null)
    }

    fun abandon(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        pending.set(null)
        keepalive.cancel()
        return true
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        if (code == 4401) token.expired = true
        // A peer may close without a status code. Reply with a valid normal closure in that case.
        webSocket.close(if (code == 1005) 1000 else code, null)
        finish()
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        val result = pending.getAndSet(null)
        if (result == null) {
            finish()
        } else {
            abandon()
            val failure = response?.takeUnless { it.code == 101 }?.accountFailure()
                ?: IOException("Match socket connection failed")
            result.resumeWithException(failure)
        }
    }

    private fun finish() {
        if (abandon()) onClosed()
    }
}
