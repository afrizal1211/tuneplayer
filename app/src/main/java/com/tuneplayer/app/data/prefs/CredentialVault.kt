package com.tuneplayer.app.data.prefs

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.tuneplayer.app.log.LogCatcher
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the two long-lived credentials at rest.
 *
 * The YouTube session cookie and the Discord token are bearer credentials:
 * anyone holding them is logged in as the user. Cloud backup no longer carries
 * them, but they were still plaintext in `tuneplayer_settings.xml`, readable by
 * anything with root or a device backup of private storage.
 *
 * The AES key is generated inside the Android Keystore and never leaves it, so
 * the ciphertext in prefs is useless off-device.
 *
 * Failure policy: encryption must never block sign-in. If the Keystore rejects
 * the key (hardware-backed keys can be invalidated by a device change), the
 * value is stored as before and the error is logged. A credential that
 * silently disappears would log the user out with no explanation; one that
 * falls back to plaintext is the old behaviour, not a new leak.
 */
internal class CredentialVault(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("tuneplayer_credentials", Context.MODE_PRIVATE)

    /** Reads [key], decrypting when the stored value is marked as encrypted. */
    fun read(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        // Both forms are marked, so a fallback value that happens to start with
        // the encryption prefix is never mistaken for ciphertext.
        if (stored.startsWith(PLAINTEXT_PREFIX)) {
            return stored.removePrefix(PLAINTEXT_PREFIX).takeIf { it.isNotBlank() }
        }
        if (!stored.startsWith(ENCRYPTED_PREFIX)) return stored.takeIf { it.isNotBlank() }
        val parts = split(stored.removePrefix(ENCRYPTED_PREFIX)) ?: return null
        return runCatching { decrypt(parts.first, parts.second) }
            .onFailure { LogCatcher.w(TAG, "credential decrypt failed for $key", it) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    fun write(key: String, value: String?) {
        if (value.isNullOrBlank()) {
            prefs.edit().remove(key).apply()
            return
        }
        val encoded = runCatching { ENCRYPTED_PREFIX + encrypt(value) }
            .onFailure { LogCatcher.w(TAG, "credential encrypt failed for $key", it) }
            .getOrElse { PLAINTEXT_PREFIX + value }
        prefs.edit().putString(key, encoded).apply()
        // A later successful write must not clear the flag while another key
        // still holds a plaintext fallback.
        degraded = prefs.all.values.any { it is String && it.startsWith(PLAINTEXT_PREFIX) }
    }

    /**
     * True when the most recent write fell back to plaintext because the
     * Keystore rejected the key. Surfaced in Settings so the user knows the
     * stored credential is not encrypted and can re-sign-in after the device
     * change that caused it.
     */
    var degraded: Boolean = false
        private set

    init {
        // Recomputed on construction so a fallback from a previous process is
        // still reported after an app restart.
        degraded = prefs.all.values.any { it is String && it.startsWith(PLAINTEXT_PREFIX) }
    }

    fun remove(key: String) {
        prefs.edit().remove(key).apply()
        degraded = prefs.all.values.any { it is String && it.startsWith(PLAINTEXT_PREFIX) }
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        // Iv is random per encryption and is not a secret; both parts are
        // joined so the value fits in one prefs entry.
        return base64(cipher.iv) + SEPARATOR + base64(ciphertext)
    }

    private fun decrypt(iv: ByteArray, ciphertext: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun split(payload: String): Pair<ByteArray, ByteArray>? {
        val index = payload.indexOf(SEPARATOR)
        if (index < 0) return null
        return runCatching {
            Base64.decode(payload.substring(0, index), Base64.NO_WRAP) to
                Base64.decode(payload.substring(index + SEPARATOR.length), Base64.NO_WRAP)
        }.getOrNull()
    }

    private fun base64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private companion object {
        const val TAG = "CredentialVault"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "tuneplayer_credentials_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val SEPARATOR = ":"
        const val ENCRYPTED_PREFIX = "enc:v1:"
        const val PLAINTEXT_PREFIX = "plain:"
    }
}
