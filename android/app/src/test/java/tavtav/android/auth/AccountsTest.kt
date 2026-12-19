package tavtav.android.auth

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class AccountsTest {
    private class Memory : AccountStore {
        var record: String? = null
        override fun read() = record
        override fun write(value: String) { record = value }
        override fun clear() { record = null }
    }

    private val saved = Memory()
    private val pending = Memory()
    private var now = 1795000000000L
    private val fixture get() = JsonParser.parseString(
        java.io.File(requireNotNull(System.getProperty("authFixture"))).readText()
    ).asJsonObject

    private fun accounts(transport: AccountTransport) = Accounts(transport, saved, pending) { now }

    @Test fun appleReturnsOnlyToTheInitiatingAttempt() {
        val state = nonce()
        val ticket = nonce()
        var hash = ""
        var exchanges = 0
        val transport = AccountTransport { path, data, bearer ->
            assertNull(bearer)
            val body = requireNotNull(data)
            if (path == "auth/apple/start") {
                hash = body["nonceHash"].asString
                assertTrue(hash.matches(Regex("[a-f0-9]{64}")))
                JsonObject().apply { addProperty("url", "https://appleid.apple.com/auth/authorize?state=$state&nonce=$hash") }
            } else {
                assertEquals("auth/apple/finish", path)
                assertEquals(state, body["state"].asString)
                assertEquals(ticket, body["ticket"].asString)
                assertEquals(hash, nonceHash(body["nonce"].asString))
                exchanges++
                fixture
            }
        }
        accounts(transport).startApple()
        val resumed = accounts(transport)
        assertThrows(AccountFailure::class.java) { resumed.finishApple(nonce(), ticket) }
        assertEquals(0, exchanges)
        val account = resumed.finishApple(state, ticket)!!
        assertEquals(1532, account.rating)
        assertEquals(account, accounts(transport).cached())
        assertNull(pending.read())
        assertThrows(AccountFailure::class.java) { resumed.finishApple(state, ticket) }
        assertEquals(1, exchanges)
    }

    @Test fun rejectUnexpectedBrowserOrigin() {
        val api = accounts { _, _, _ -> JsonObject().apply {
            addProperty("url", "https://appleid.apple.com.example.org/auth/authorize")
        } }
        assertThrows(IllegalArgumentException::class.java) { api.startApple() }
        assertNull(pending.read())
    }

    @Test fun expiryAndCancellationDoNotCreateAccounts() {
        val state = nonce()
        val api = accounts { path, data, _ ->
            if (path == "auth/apple/start") JsonObject().apply {
                addProperty("url", "https://appleid.apple.com/auth/authorize?state=$state&nonce=" + data!!["nonceHash"].asString)
            } else null
        }
        api.startApple()
        now += 300_001
        assertThrows(AccountFailure::class.java) { api.finishApple(state, nonce()) }
        assertNull(pending.read())
        api.startApple()
        assertNull(api.finishApple(state, nonce()))
        assertNull(api.cached())
    }

    @Test fun googleSignInRefreshRenameAndOfflineLogout() {
        val raw = nonce()
        val api = accounts { path, data, bearer ->
            when (path) {
                "auth/google" -> {
                    assertEquals("test-id", data!!["idToken"].asString)
                    assertEquals(raw, data["nonce"].asString)
                    fixture
                }
                "auth/refresh" -> {
                    assertEquals(fixture["refreshToken"], data!!["refreshToken"])
                    fixture.apply {
                        addProperty("accessExpiresAt", now + 3600000)
                        addProperty("accessToken", "rotated")
                        addProperty("refreshToken", "another-refresh")
                    }
                }
                "account" -> {
                    assertEquals("rotated", bearer)
                    fixture.getAsJsonObject("account").apply { add("displayName", data!!["displayName"]) }
                }
                "auth/logout" -> {
                    assertEquals("another-refresh", data!!["refreshToken"].asString)
                    throw IOException()
                }
                else -> error("Unexpected call")
            }
        }
        api.google("test-id", raw)
        assertFalse(saved.record!!.contains("test-id"))
        now += 3600001
        assertEquals("Sam", api.account("Sam").displayName)
        assertEquals("Sam", api.cached()?.displayName)
        assertFalse(api.signOut())
        assertNull(saved.read())
    }

    @Test fun networkOutageKeepsTheSessionButUnauthorizedClearsIt() {
        saved.write(fixture.toString())
        assertThrows(IOException::class.java) { accounts { _, _, _ -> throw IOException() }.account() }
        assertNotNull(saved.read())
        assertThrows(AccountFailure::class.java) { accounts { _, _, _ -> throw AccountFailure(401) }.account() }
        assertNull(saved.read())
    }
}
