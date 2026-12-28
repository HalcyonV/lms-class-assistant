package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StoredCredentials(
    val username: String,
    val password: String
)

interface CredentialVault {
    fun save(username: String, password: String)
    fun load(): StoredCredentials?
    fun hasCredentials(): Boolean
    fun maskedUsername(): String?
    fun clear()
}

/**
 * Encrypts LMS username/password locally using an Android Keystore AES-256-GCM key.
 * Keys never leave the hardware-backed/TEE Keystore, and plaintext is never written to disk or logs.
 */
class KeystoreCredentialVault(context: Context) : CredentialVault {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plaintext: String): Pair<String, String> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ct = Base64.encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return ct to iv
    }

    private fun decrypt(ciphertextB64: String, ivB64: String): String? {
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ciphertextB64, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override fun save(username: String, password: String) {
        val (uCt, uIv) = encrypt(username.trim())
        val (pCt, pIv) = encrypt(password)
        prefs.edit {
            putString(KEY_USER_CT, uCt)
            putString(KEY_USER_IV, uIv)
            putString(KEY_PASS_CT, pCt)
            putString(KEY_PASS_IV, pIv)
            putString(KEY_USER_HINT, com.example.domain.PersianTextUtils.maskUsername(username))
        }
    }

    override fun load(): StoredCredentials? {
        val uCt = prefs.getString(KEY_USER_CT, null) ?: return null
        val uIv = prefs.getString(KEY_USER_IV, null) ?: return null
        val pCt = prefs.getString(KEY_PASS_CT, null) ?: return null
        val pIv = prefs.getString(KEY_PASS_IV, null) ?: return null
        val username = decrypt(uCt, uIv) ?: return null
        val password = decrypt(pCt, pIv) ?: return null
        if (username.isBlank() || password.isEmpty()) return null
        return StoredCredentials(username = username, password = password)
    }

    override fun hasCredentials(): Boolean {
        return prefs.contains(KEY_USER_CT) && prefs.contains(KEY_PASS_CT)
    }

    override fun maskedUsername(): String? {
        return prefs.getString(KEY_USER_HINT, null)
    }

    override fun clear() {
        prefs.edit { clear() }
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Best effort key wipe
        }
    }

    companion object {
        const val PREFS_NAME = "lms_secure_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "ui_lms_credential_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_USER_CT = "u_ct"
        private const val KEY_USER_IV = "u_iv"
        private const val KEY_PASS_CT = "p_ct"
        private const val KEY_PASS_IV = "p_iv"
        private const val KEY_USER_HINT = "u_hint"
    }
}
