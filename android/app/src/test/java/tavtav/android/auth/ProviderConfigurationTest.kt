package tavtav.android.auth

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tavtav.android.BuildConfig

class ProviderConfigurationTest {
    @Test fun stagingRegistrationsMatchThePreviewAndStayOutOfRelease() {
        val file = File(requireNotNull(System.getProperty("workerConfig")))
        val environments = JsonParser.parseString(file.readText()).asJsonObject.getAsJsonObject("env")
        fun settings(name: String) = environments.getAsJsonObject(name).getAsJsonObject("vars")
        fun audiences(name: String) = settings(name)["GOOGLE_CLIENT_IDS"].asString.split(',').map(String::trim)
        val staging = settings("staging")
        val production = settings("production")
        assertEquals("$STAGING/auth/apple/return", staging["APPLE_RETURN_URL"].asString)
        assertTrue(staging["APPLE_SERVICE_ID"].asString.isNotBlank())
        assertFalse(staging["APPLE_SERVICE_ID"] == production["APPLE_SERVICE_ID"])
        assertFalse(staging["APPLE_RETURN_URL"] == production["APPLE_RETURN_URL"])

        val client = BuildConfig.GOOGLE_WEB_CLIENT_ID
        if (!BuildConfig.DEBUG) {
            assertEquals("", client)
        } else if (!java.lang.Boolean.getBoolean("overrideAudience")) {
            assertTrue(client.isNotBlank())
            assertTrue(client in audiences("staging"))
            assertFalse(client in audiences("production"))
        }
    }
}
