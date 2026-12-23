package com.kaitaz.app.data.secure

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.InputStream
import java.io.OutputStream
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

    /** Sandi backup otomatis (opsional), tersimpan terenkripsi di HP ini saja. */
    var backupPassword: String
        get() = prefs.getString("_backup_password", null).orEmpty()
        set(v) { if (v.isBlank()) prefs.edit().remove("_backup_password").apply() else prefs.edit().putString("_backup_password", v).apply() }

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
    /** Kunci utama sudah acak 256-bit, jadi dipakai langsung. ENC1 (lama) menurunkan kunci PBKDF2 untuk SETIAP teks sehingga chat privat lambat. */
    private val masterKey: SecretKeySpec by lazy { SecretKeySpec(Base64.decode(secret, Base64.NO_WRAP), "AES") }
    private val v1 = "ENC1:"
    private val v2 = "ENC2:"

    fun seal(plain: String): String {
        if (plain.isEmpty() || plain.startsWith(v1) || plain.startsWith(v2)) return plain
        return runCatching { v2 + Base64.encodeToString(CryptoUtil.sealWithKey(plain.toByteArray(Charsets.UTF_8), masterKey), Base64.NO_WRAP) }.getOrDefault(plain)
    }

    fun unseal(stored: String): String = when {
        stored.startsWith(v2) -> runCatching { String(CryptoUtil.openWithKey(Base64.decode(stored.removePrefix(v2), Base64.NO_WRAP), masterKey), Charsets.UTF_8) }.getOrDefault(stored)
        stored.startsWith(v1) -> runCatching { CryptoUtil.decryptText(stored.removePrefix(v1), secret) }.getOrDefault(stored)
        else -> stored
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

    fun sealWithKey(plain: ByteArray, key: SecretKeySpec): ByteArray {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    fun openWithKey(blob: ByteArray, key: SecretKeySpec): ByteArray {
        require(blob.size > 28) { "Data terenkripsi rusak" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12))
        return cipher.doFinal(blob, 12, blob.size - 12)
    }

    // ---- KZT2: berkas besar dienkripsi per potongan 1 MB agar tidak memenuhi memori ----
    private const val CHUNK = 1 shl 20
    private const val ITER2 = 200_000

    private fun chunkCipher(mode: Int, key: SecretKeySpec, base: ByteArray, index: Int, last: Boolean): Cipher {
        val iv = base.copyOf()
        for (i in 0..3) iv[8 + i] = (iv[8 + i].toInt() xor (index ushr (24 - 8 * i))).toByte()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, iv))
            updateAAD(byteArrayOf(if (last) 1 else 0)) // potongan terakhir ditandai: arsip yang terpotong ketahuan
        }
    }

    private fun readFully(inp: InputStream, buf: ByteArray, max: Int): Int {
        var n = 0
        while (n < max) { val r = inp.read(buf, n, max - n); if (r < 0) break; n += r }
        return n
    }

    fun encryptStream(inp: InputStream, out: OutputStream, password: String) {
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val key = deriveKey(password, salt, ITER2)
        out.write("KZT2".toByteArray()); out.write(salt); out.write(iv)
        var cur = ByteArray(CHUNK); var next = ByteArray(CHUNK)
        var n = readFully(inp, cur, CHUNK); var i = 0
        while (true) {
            val m = if (n == CHUNK) readFully(inp, next, CHUNK) else 0
            val last = m == 0
            out.write(chunkCipher(Cipher.ENCRYPT_MODE, key, iv, i++, last).doFinal(cur, 0, n))
            if (last) break
            val t = cur; cur = next; next = t; n = m
        }
        out.flush()
    }

    /** Dekripsi KZT2. Pembaca harus sudah melewati 4 byte penanda. */
    fun decryptStream(inp: InputStream, out: OutputStream, password: String) {
        val salt = ByteArray(16); val iv = ByteArray(12)
        require(readFully(inp, salt, 16) == 16 && readFully(inp, iv, 12) == 12) { "Arsip terenkripsi tidak lengkap" }
        val key = deriveKey(password, salt, ITER2)
        val size = CHUNK + 16
        var cur = ByteArray(size); var next = ByteArray(size)
        var n = readFully(inp, cur, size); var i = 0
        while (true) {
            val m = if (n == size) readFully(inp, next, size) else 0
            val last = m == 0
            out.write(chunkCipher(Cipher.DECRYPT_MODE, key, iv, i++, last).doFinal(cur, 0, n))
            if (last) break
            val t = cur; cur = next; next = t; n = m
        }
        out.flush()
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int = 65_536): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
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
