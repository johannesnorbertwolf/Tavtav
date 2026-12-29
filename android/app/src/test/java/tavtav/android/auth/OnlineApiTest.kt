package tavtav.android.auth

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OnlineApiTest {
    private val server = MockWebServer()
    private val now = 1_795_000_000_000L
    private val store = MemoryStore()
    private lateinit var accounts: Accounts
    private lateinit var api: OnlineApi

    @Before fun start() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start()
        val http = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        val transport = StagingTransport("android/0.1 (1)", server.url("/"), http, socketPingIntervalMs = 300)
        accounts = Accounts(transport, store, MemoryStore()) { now }
        api = SessionOnlineApi(accounts, transport)
        store.write(session("first"))
    }

    @After fun stop() = server.shutdown()

    @Test fun restPreservesEncodedQueryAndSupportsBothPostBodies() = runBlocking<Unit> {
        server.enqueue(reply("""{"players":[]}"""))
        assertTrue(api.get("players?q=A%2BB%20C%26D")["players"].isJsonArray)
        val search = request("GET", "/v1/players?q=A%2BB%20C%26D")
        assertEquals("A+B C&D", search.requestUrl!!.queryParameter("q"))

        server.enqueue(MockResponse().setResponseCode(204))
        assertNull(api.post("matches/m_1/accept"))
        val accept = request("POST", "/v1/matches/m_1/accept")
        assertEquals(0L, accept.bodySize)
        assertNull(accept.getHeader("Content-Type"))

        server.enqueue(reply("""{"revision":7}""", 201))
        val turn = json("""{"baseRevision":6}""")
        assertEquals(7, api.post("matches/m_1/end-turn", turn)!!["revision"].asInt)
        val write = request("POST", "/v1/matches/m_1/end-turn")
        assertEquals(turn, json(write.body.readUtf8()))
        assertTrue(write.getHeader("Content-Type")!!.startsWith("application/json"))
    }

    @Test fun onlyTokenExpiredIsRefreshedAndHttpFailuresKeepTheirStatus() = runBlocking<Unit> {
        server.enqueue(expired())
        server.enqueue(reply(session("second")))
        server.enqueue(reply("""{"revision":2}"""))
        assertEquals(2, api.post("matches/m_1/save-turn")!!["revision"].asInt)
        request("POST", "/v1/matches/m_1/save-turn")
        assertRefresh()
        request("POST", "/v1/matches/m_1/save-turn", "access-second")

        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", server.url("/other")))
        assertFailure(307) { api.get("matches") }
        request("GET", "/v1/matches", "access-second")

        server.enqueue(reply("""{"error":{"code":"unauthorized"}}""", 401))
        assertFailure(401) { api.get("matches") }
        request("GET", "/v1/matches", "access-second")
        assertNull(store.read())
        assertEquals(5, server.requestCount)
    }

    @Test fun concurrentAccountAndLobbyCallsShareOneRefresh() = runBlocking<Unit> {
        store.write(session("first", accessExpiresAt = now + 5_000))
        val refreshes = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/auth/refresh" -> {
                    refreshes.incrementAndGet()
                    reply(session("second"))
                }
                "/v1/account", "/v1/matches" -> if (request.getHeader("Authorization") == "Bearer access-second") {
                    reply(ACCOUNT)
                } else {
                    expired()
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val lobby = async(Dispatchers.Default) { api.get("matches") }
        val profile = async(Dispatchers.Default) {
            accounts.serialized { withContext(Dispatchers.IO) { accounts.account() } }
        }
        assertEquals("Sam", lobby.await()["displayName"].asString)
        assertEquals("Sam", profile.await().displayName)
        assertEquals(1, refreshes.get())
        assertRefresh()
        assertEquals(3, server.requestCount)
    }

    @Test fun socketRefreshesRejectedUpgradeThenRelaysHandsAndKeepsAlive() = runBlocking<Unit> {
        val peer = Peer()
        server.enqueue(expired())
        server.enqueue(reply(session("second")))
        server.enqueue(MockResponse().withWebSocketUpgrade(peer))
        val messages = Channel<JsonObject>(Channel.UNLIMITED)
        val closed = Channel<Unit>(Channel.UNLIMITED)
        val socket = api.watch("m_1", { messages.trySend(it) }, { closed.trySend(Unit) })
        try {
            request("GET", "/v1/matches/m_1/socket")
            assertRefresh()
            val upgrade = request("GET", "/v1/matches/m_1/socket", "access-second")
            assertEquals("websocket", upgrade.getHeader("Upgrade"))
            assertEquals("hello", withTimeout(3_000) { messages.receive() }["type"].asString)

            val hand = json("""{"slot":4,"gameIndex":0,"plyIndex":1,"seq":1}""")
            socket.send(hand)
            assertEquals(hand, withTimeout(3_000) { peer.hands.receive() }["hand"])
            withTimeout(3_000) { peer.pings.receive() }

            assertTrue(withTimeout(3_000) { peer.socket.receive() }.close(4401, null))
            withTimeout(3_000) { closed.receive() }
            server.enqueue(reply(session("third")))
            server.enqueue(reply("""{"revision":3}"""))
            assertEquals(3, api.get("matches/m_1")["revision"].asInt)
            assertRefresh("refresh-second")
            request("GET", "/v1/matches/m_1", "access-third")
        } finally {
            socket.close()
        }
    }

    @Test fun cancellingUpgradeReleasesAccountLockAndSuppressesCloseCallback() = runBlocking<Unit> {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val closed = AtomicInteger()
        val opening = async(Dispatchers.Default) { api.watch("m_1", {}, { closed.incrementAndGet() }) }
        request("GET", "/v1/matches/m_1/socket")
        opening.cancelAndJoin()
        server.enqueue(reply("""{"matches":[]}"""))
        assertTrue(api.get("matches")["matches"].isJsonArray)
        request("GET", "/v1/matches")
        assertEquals(0, closed.get())
    }

    private fun request(method: String, path: String, bearer: String? = "access-first"): RecordedRequest {
        val request = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        assertEquals(method, request.method)
        assertEquals(path, request.path)
        assertEquals(bearer?.let { "Bearer $it" }, request.getHeader("Authorization"))
        assertEquals("android/0.1 (1)", request.getHeader("X-Tavtav-Client"))
        assertEquals("takeback,resign-out-of-turn", request.getHeader("X-Tavtav-Features"))
        return request
    }

    private fun assertRefresh(value: String = "refresh-first") {
        val body = json(request("POST", "/v1/auth/refresh", null).body.readUtf8())
        assertEquals(value, body["refreshToken"].asString)
    }

    private suspend fun assertFailure(status: Int, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected HTTP $status")
        } catch (e: AccountFailure) {
            assertEquals(status, e.status)
        }
    }

    private fun session(version: String, accessExpiresAt: Long = now + 3_600_000) = """
        {"account":$ACCOUNT,"accessToken":"access-$version","accessExpiresAt":$accessExpiresAt,
         "refreshToken":"refresh-$version","refreshExpiresAt":${now + 7_200_000}}
    """.trimIndent()

    private class MemoryStore : AccountStore {
        private var value: String? = null
        override fun read() = value
        override fun write(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private class Peer : WebSocketListener() {
        val socket = Channel<WebSocket>(1)
        val hands = Channel<JsonObject>(Channel.UNLIMITED)
        val pings = Channel<Unit>(Channel.UNLIMITED)

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket.trySend(webSocket)
            webSocket.send("""{"type":"hello","matchID":"m_1","revision":1}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val data = json(text)
            when (data["type"].asString) {
                "ping" -> {
                    webSocket.send("""{"type":"pong"}""")
                    pings.trySend(Unit)
                }
                "hand" -> hands.trySend(data)
            }
        }
    }

    private companion object {
        const val ACCOUNT = """{"id":"acc_test","displayName":"Sam","nameChosen":true}"""
        fun json(text: String): JsonObject = JsonParser.parseString(text).asJsonObject
        fun reply(body: String, status: Int = 200): MockResponse =
            MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
        fun expired(): MockResponse = reply("""{"error":{"code":"token_expired"}}""", 401)
    }
}
