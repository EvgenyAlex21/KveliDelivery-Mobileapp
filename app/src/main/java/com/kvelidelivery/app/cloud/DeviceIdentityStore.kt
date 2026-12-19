package com.kvelidelivery.app.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.SecureRandom

class DeviceIdentityStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("kveli_device_identity", Context.MODE_PRIVATE)

    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)
            if (!existing.isNullOrBlank()) return existing
            val androidId = android.provider.Settings.Secure.getString(
                appContext.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID
            )?.takeIf { it.isNotBlank() && it != "9774d56d682e549c" }
            val stable = if (androidId != null) {
                java.util.UUID.nameUUIDFromBytes("kveli:$androidId".toByteArray(Charsets.UTF_8)).toString()
            } else {
                java.util.UUID.randomUUID().toString()
            }
            prefs.edit().putString(KEY_DEVICE_ID, stable).apply()
            return stable
        }

    var displayName: String
        get() = prefs.getString(KEY_DISPLAY_NAME, "") ?: ""
        set(value) { prefs.edit().putString(KEY_DISPLAY_NAME, value.trim()).apply() }

    var deviceToken: String?
        get() = decrypt(prefs.getString(KEY_DEVICE_TOKEN, null))
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_DEVICE_TOKEN)
                else putString(KEY_DEVICE_TOKEN, encrypt(value))
            }.apply()
        }

    private var pendingDeviceToken: String?
        get() = decrypt(prefs.getString(KEY_PENDING_DEVICE_TOKEN, null))
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_PENDING_DEVICE_TOKEN)
                else putString(KEY_PENDING_DEVICE_TOKEN, encrypt(value))
            }.apply()
        }

    var leaseToken: String?
        get() = decrypt(prefs.getString(KEY_LEASE_TOKEN, null))
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_LEASE_TOKEN)
                else putString(KEY_LEASE_TOKEN, encrypt(value))
            }.apply()
        }

    var leaseDriver: Int?
        get() = prefs.getInt(KEY_LEASE_DRIVER, -1).takeIf { it in 1..3 }
        set(value) {
            prefs.edit().putInt(KEY_LEASE_DRIVER, value ?: -1).apply()
        }

    var adminToken: String?
        get() = decrypt(prefs.getString(KEY_ADMIN_TOKEN, null))
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_ADMIN_TOKEN)
                else putString(KEY_ADMIN_TOKEN, encrypt(value))
            }.apply()
        }

    val isEnrolled: Boolean
        get() = prefs.getBoolean(KEY_ENROLLED, false) && !deviceToken.isNullOrBlank()

    fun ensurePendingDeviceToken(): String {
        pendingDeviceToken?.let { return it }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val created = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
        pendingDeviceToken = created
        return created
    }

    fun markEnrolled() {
        prefs.edit().putBoolean(KEY_ENROLLED, true).apply()
        pendingDeviceToken = null
    }

    fun clearEnrollment() {
        prefs.edit()
            .remove(KEY_DEVICE_TOKEN)
            .remove(KEY_PENDING_DEVICE_TOKEN)
            .remove(KEY_ENROLLED)
            .remove(KEY_LEASE_TOKEN)
            .remove(KEY_LEASE_DRIVER)
            .remove(KEY_ADMIN_TOKEN)
            .apply()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return runCatching {
            val raw = Base64.decode(value, Base64.NO_WRAP)
            require(raw.size > IV_LENGTH)
            val iv = raw.copyOfRange(0, IV_LENGTH)
            val encrypted = raw.copyOfRange(IV_LENGTH, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "kveli_device_identity"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "kveli_device_token_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_DEVICE_TOKEN = "device_token_enc"
        private const val KEY_PENDING_DEVICE_TOKEN = "pending_device_token_enc"
        private const val KEY_ENROLLED = "device_enrolled"
        private const val KEY_LEASE_TOKEN = "lease_token_enc"
        private const val KEY_LEASE_DRIVER = "lease_driver"
        private const val KEY_ADMIN_TOKEN = "admin_token_enc"
    }
}
