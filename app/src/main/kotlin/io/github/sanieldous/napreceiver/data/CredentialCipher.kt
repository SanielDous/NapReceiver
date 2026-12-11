package io.github.sanieldous.napreceiver.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * F4: encrypts credentials with a key that lives in the Android Keystore and never leaves it.
 * The key needs no unlock by the user, because monitoring must be able to start and reconnect
 * while the phone is locked.
 */
class CredentialCipher(private val keyAlias: String = DEFAULT_KEY_ALIAS) {

    /** Returns the encrypted text in a form that fits into a preference value. */
    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return encode(cipher.iv) + SEPARATOR + encode(encrypted)
    }

    /**
     * Returns the plain text, or `null` if the value cannot be read. That happens when the key is
     * gone, for example after the app data was copied to another device.
     */
    fun decrypt(stored: String): String? = runCatching {
        val parts = stored.split(SEPARATOR)
        require(parts.size == 2)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Without a key nothing can be read; do not create one just to fail with it.
        val key = existingKey() ?: return null
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, decode(parts[0])))
        String(cipher.doFinal(decode(parts[1])), Charsets.UTF_8)
    }.getOrNull()

    /** Removes the key. Everything encrypted with it becomes unreadable. */
    fun deleteKey() {
        synchronized(LOCK) {
            keyStore().deleteEntry(keyAlias)
        }
    }

    private fun key(): SecretKey = synchronized(LOCK) { existingKey() ?: createKey() }

    private fun existingKey(): SecretKey? = synchronized(LOCK) {
        keyStore().getKey(keyAlias, null) as? SecretKey
    }

    private fun createKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    private companion object {
        const val DEFAULT_KEY_ALIAS = "napreceiver.credentials"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val TAG_BITS = 128
        const val SEPARATOR = ":"
        val LOCK = Any()
    }
}
