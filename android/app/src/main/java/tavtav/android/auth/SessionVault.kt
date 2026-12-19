package tavtav.android.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Blocking session storage for the app process. Call from an I/O thread. */
internal class SessionVault(context: Context, basename: String = "session") : AccountStore {
    init {
        require(SAFE_BASENAME.matches(basename)) { "Invalid session vault basename" }
    }

    private val keyAlias = "tavtav-auth-$basename"
    private val file = AtomicFile(File(context.noBackupFilesDir, "$keyAlias.vault"))

    override fun read(): String? = synchronized(lock) {
        val record = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return@synchronized null
        }
        if (record.size < IV_BYTES + TAG_BITS / Byte.SIZE_BITS) {
            file.delete()
            return@synchronized null
        }

        val keys = openKeyStore()
        try {
            val key = keys.getKey(keyAlias, null) as? SecretKey
            if (key == null) {
                file.delete()
                return@synchronized null
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, record, 0, IV_BYTES))
            val plaintext = cipher.doFinal(record, IV_BYTES, record.size - IV_BYTES)
            try {
                plaintext.toString(Charsets.UTF_8)
            } finally {
                plaintext.fill(0)
            }
        } catch (_: BadPaddingException) {
            file.delete()
            null
        } catch (_: KeyPermanentlyInvalidatedException) {
            file.delete()
            keys.deleteEntry(keyAlias)
            null
        }
    }

    override fun write(value: String) = synchronized(lock) {
        val keys = openKeyStore()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            val key = keys.getKey(keyAlias, null) as? SecretKey ?: generateKey()
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } catch (_: KeyPermanentlyInvalidatedException) {
            file.delete()
            keys.deleteEntry(keyAlias)
            cipher.init(Cipher.ENCRYPT_MODE, generateKey())
        }

        // The record is the provider-generated IV followed by ciphertext and its GCM tag.
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "Unexpected session vault IV length" }
        val plaintext = value.toByteArray(Charsets.UTF_8)
        val encrypted = try {
            cipher.doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }

        val stream = file.startWrite()
        try {
            stream.write(iv)
            stream.write(encrypted)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        file.finishWrite(stream)
    }

    override fun clear() = synchronized(lock) {
        file.delete()
        openKeyStore().deleteEntry(keyAlias)
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun openKeyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val SAFE_BASENAME = Regex("[A-Za-z0-9_-]{1,64}")

        // AtomicFile requires callers to serialize access, including across vault instances.
        val lock = Any()
    }
}
