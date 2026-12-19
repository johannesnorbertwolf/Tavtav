package tavtav.android.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SessionVaultTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val basename = "test-${UUID.randomUUID()}"
    private val otherBasename = "$basename-other"
    private val vault = SessionVault(context, basename)
    private val otherVault = SessionVault(context, otherBasename)
    private val record = File(context.noBackupFilesDir, "tavtav-auth-$basename.vault")

    @After
    fun cleanUp() {
        try {
            vault.clear()
        } finally {
            otherVault.clear()
        }
    }

    @Test
    fun readsWrittenSessionFromAnotherInstance() {
        assertNull(vault.read())
        val session = """{"token":"test-value","name":"δοκιμή"}"""
        vault.write(session)

        assertEquals(session, SessionVault(context, basename).read())
        assertFalse(record.readText().contains(session))
    }

    @Test
    fun replacesStoredSession() {
        vault.write("first")
        vault.write("second")

        assertEquals("second", vault.read())
    }

    @Test
    fun clearsStoredSessionAndAllowsWritingAgain() {
        vault.write("first")
        vault.clear()
        vault.clear()

        assertFalse(record.exists())
        assertNull(SessionVault(context, basename).read())
        vault.write("second")
        assertEquals("second", vault.read())
    }

    @Test
    fun clearsTruncatedRecord() {
        record.writeBytes(byteArrayOf(1, 2, 3))

        assertNull(vault.read())
        assertFalse(record.exists())
    }

    @Test
    fun clearsRecordWhenAuthenticationFails() {
        vault.write("first")
        val bytes = record.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        record.writeBytes(bytes)

        assertNull(vault.read())
        assertFalse(record.exists())
        vault.write("second")
        assertEquals("second", vault.read())
    }

    @Test
    fun clearsRecordWhenDeviceKeyIsMissing() {
        vault.write("first")
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            .deleteEntry("tavtav-auth-$basename")

        assertNull(vault.read())
        assertFalse(record.exists())
        vault.write("second")
        assertEquals("second", vault.read())
    }

    @Test
    fun isolatesFilesAndKeysByBasename() {
        vault.write("first")
        assertNull(otherVault.read())
        otherVault.write("second")
        assertEquals("first", vault.read())
        assertEquals("second", otherVault.read())

        val otherRecord = File(context.noBackupFilesDir, "tavtav-auth-$otherBasename.vault")
        record.copyTo(otherRecord, overwrite = true)
        assertNull(otherVault.read())
        assertFalse(otherRecord.exists())

        otherVault.clear()
        assertEquals("first", vault.read())
    }

    @Test
    fun rejectsBasenamesWithPathSeparators() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionVault(context, "../$basename")
        }
    }
}
