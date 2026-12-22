package com.kaitaz.app.data.secure

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class ApiKeyStore(context: Context) {
    private val prefs: SharedPreferences = runCatching {
        val mk = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "kaitaz_api_keys_enc", mk,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }.getOrElse { context.getSharedPreferences("kaitaz_api_keys_fallback", Context.MODE_PRIVATE) }

    fun get(providerId: String): String? = prefs.getString("key_$providerId", null)?.takeIf { it.isNotBlank() }
    fun set(providerId: String, key: String?) {
        if (key.isNullOrBlank()) prefs.edit().remove("key_$providerId").apply()
        else prefs.edit().putString("key_$providerId", key.trim()).apply()
    }
    fun getSecret(name: String): String? = prefs.getString("sec_$name", null)?.takeIf { it.isNotBlank() }
    fun setSecret(name: String, value: String?) {
        if (value.isNullOrBlank()) prefs.edit().remove("sec_$name").apply()
        else prefs.edit().putString("sec_$name", value.trim()).apply()
    }
    fun secretNames(): List<String> = prefs.all.keys.filter { it.startsWith("sec_") }.map { it.removePrefix("sec_") }.sorted()

    fun getOrCreateVaultMasterKey(): String {
        val existing = prefs.getString("_vault_master_key", null)
        if (!existing.isNullOrBlank()) return existing
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val encoded = Base64.encodeToString(raw, Base64.NO_WRAP)
        prefs.edit().putString("_vault_master_key", encoded).apply()
        return encoded
    }
}

/** Enkripsi konten Chat Privat di SQLite menggunakan AES-256-GCM. */
class PrivateCrypto(keys: ApiKeyStore) {
    private val secret: String by lazy { keys.getOrCreateVaultMasterKey() }
    private val prefix = "ENC1:"

    fun seal(plain: String): String {
        if (plain.isEmpty() || plain.startsWith(prefix)) return plain
        return runCatching { prefix + CryptoUtil.encryptText(plain, secret) }.getOrDefault(plain)
    }

    fun unseal(stored: String): String {
        if (!stored.startsWith(prefix)) return stored
        return runCatching { CryptoUtil.decryptText(stored.removePrefix(prefix), secret) }.getOrDefault(stored)
    }
}

object CryptoUtil {
    private val rnd = SecureRandom()

    fun encryptBytes(plain: ByteArray, password: String): ByteArray {
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain)
        return ByteArray(4 + 16 + 12 + ct.size).apply {
            "KZT1".toByteArray().copyInto(this, 0)
            salt.copyInto(this, 4)
            iv.copyInto(this, 20)
            ct.copyInto(this, 32)
        }
    }

    fun decryptBytes(blob: ByteArray, password: String): ByteArray {
        require(blob.size > 36 && String(blob, 0, 4) == "KZT1") { "Format arsip terenkripsi tidak valid" }
        val salt = blob.copyOfRange(4, 20)
        val iv = blob.copyOfRange(20, 32)
        val ct = blob.copyOfRange(32, blob.size)
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }

    fun encryptText(plain: String, secret: String): String =
        Base64.encodeToString(encryptBytes(plain.toByteArray(Charsets.UTF_8), secret), Base64.NO_WRAP)

    fun decryptText(encoded: String, secret: String): String =
        String(decryptBytes(Base64.decode(encoded, Base64.NO_WRAP), secret), Charsets.UTF_8)

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 65_536, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }
}

class PrivateVault {
    @Volatile var isOpen: Boolean = false
        private set
    @Volatile var backgroundSince: Long = 0L

    fun open() { isOpen = true; backgroundSince = 0L }
    fun lock() { isOpen = false }
    fun onForeground(timeoutMin: Int) {
        if (!isOpen || backgroundSince <= 0L) return
        if (timeoutMin <= 0 || (System.currentTimeMillis() - backgroundSince) >= timeoutMin * 60_000L) isOpen = false
        backgroundSince = 0L
    }
}
