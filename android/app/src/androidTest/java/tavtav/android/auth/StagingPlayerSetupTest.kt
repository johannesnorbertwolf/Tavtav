package tavtav.android.auth

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import tavtav.android.BuildConfig
import java.security.MessageDigest

/** Opt-in emulator fixture, never part of the application. The setup job receives
 * only the public digest. The one-use value never leaves the device except in
 * the ordinary HTTPS refresh request to staging. */
class StagingPlayerSetupTest {
    @Test fun provision() {
        val mode = InstrumentationRegistry.getArguments().getString("stagingPlayer")
        assumeTrue(mode == "prepare" || mode == "redeem")
        val context = ApplicationProvider.getApplicationContext<Context>()
        check(BuildConfig.DEBUG && context.packageName == "dev.tavtav.android.debug")
        check(STAGING == "https://tavtav-server-staging.tavtav.workers.dev")
        val session = SessionVault(context, "staging-session")
        check(session.read() == null) { "A player is already signed in. No changes made." }
        val pending = SessionVault(context, "staging-test-invite")
        if (mode == "prepare") {
            val value = "rt_" + nonce()
            pending.write(value)
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
                .joinToString("") { "%02x".format(it) }
            report("invitationDigest", digest)
        } else {
            val value = checkNotNull(pending.read()) { "Run the prepare step first" }
            val client = StagingTransport("android/${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            val body = JsonObject().apply { addProperty("refreshToken", value) }
            val result = checkNotNull(client.request("auth/refresh", body, null))
            val account = result.getAsJsonObject("account")
            check(account["displayName"].asString.matches(Regex("Android Test [A-F0-9]{6}")))
            check(account["nameChosen"].asBoolean && account.getAsJsonArray("providers").size() == 0)
            check(result["refreshToken"].asString != value && result["accessToken"].asString.isNotBlank())
            check(session.read() == null)
            session.write(result.toString())
            pending.clear()
            report("testPlayer", account["displayName"].asString)
        }
    }

    private fun report(key: String, value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString(key, value) })
    }
}
