package tavtav.android.auth

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import tavtav.android.BuildConfig
import tavtav.android.R

class AccountSheetTest {
    @get:Rule val ui = createComposeRule()

    @Test fun appleHandoffAcrossRestartThenChooseNameRefreshAndSignOut() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val name = "test-${UUID.randomUUID()}"
        val stored = SessionVault(app, name)
        val pending = SessionVault(app, "$name-apple")
        val state = nonce()
        val ticket = nonce()
        var hash = ""
        val profile = JsonObject().apply {
            addProperty("id", "acc_test")
            addProperty("nameChosen", false)
            addProperty("displayName", "Sam")
            add("rating", JsonObject().apply { addProperty("value", 1520) })
        }
        val http = AccountTransport { path, data, bearer ->
            when (path) {
                "auth/apple/start" -> {
                    hash = data!!["nonceHash"].asString
                    JsonObject().apply {
                        addProperty("url", "https://appleid.apple.com/auth/authorize?state=$state&nonce=$hash")
                    }
                }
                "auth/apple/finish" -> {
                    assertEquals(hash, nonceHash(data!!["nonce"].asString))
                    assertEquals(ticket, data["ticket"].asString)
                    JsonObject().apply {
                        addProperty("accessToken", "test-token")
                        addProperty("refreshToken", "test-refresh")
                        addProperty("accessExpiresAt", System.currentTimeMillis() + 3600000)
                        addProperty("refreshExpiresAt", System.currentTimeMillis() + 7200000)
                        add("account", profile)
                    }
                }
                "account" -> {
                    assertEquals("test-token", bearer)
                    if (data != null) {
                        profile.add("displayName", data["displayName"])
                        profile.addProperty("nameChosen", true)
                    }
                    profile
                }
                "auth/logout" -> {
                    assertEquals("test-token", bearer)
                    null
                }
                else -> error("Unexpected account call")
            }
        }
        fun accounts() = Accounts(http, stored, pending)
        fun text(id: Int) = ui.onNodeWithText(app.getString(id))
        try {
            accounts().startApple()
            val vm = AccountViewModel(app, accounts())
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(
                "${BuildConfig.APPLICATION_ID}://apple-return?state=$state&ticket=$ticket"))
            ui.setContent { MaterialTheme { if (vm.visible) AccountSheet(vm) } }
            ui.runOnIdle { vm.receive(intent) }
            ui.waitUntil(10000) { !vm.busy }
            assertEquals("Sam", vm.account?.displayName)
            ui.onNode(hasSetTextAction()).performTextReplacement("Alex")
            text(R.string.auth_save_name).performScrollTo().performClick()
            ui.waitUntil(10000) { !vm.busy }
            assertEquals("Alex", accounts().cached()?.displayName)
            assertTrue(accounts().cached()!!.nameChosen)
            ui.runOnIdle { vm.open() }
            ui.waitUntil(10000) { !vm.busy }
            ui.onNodeWithText("Alex").assertExists()
            text(R.string.auth_sign_out).performScrollTo().performClick()
            ui.waitUntil(15000) { !vm.busy }
            assertNull(stored.read())
            text(R.string.auth_apple).assertExists()
            text(R.string.auth_google).assertExists()
        } finally {
            pending.clear()
            stored.clear()
        }
    }
}
