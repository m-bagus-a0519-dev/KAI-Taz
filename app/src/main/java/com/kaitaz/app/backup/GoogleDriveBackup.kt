package com.kaitaz.app.backup

import android.app.Activity
import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.work.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.kaitaz.app.AppContainer
import com.kaitaz.app.KaiTazApp
import com.kaitaz.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class GoogleDriveBackup(private val ctx: Context, private val c: AppContainer) {
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(120, TimeUnit.SECONDS).build()
    fun isConfigured(): Boolean = ctx.getString(R.string.google_web_client_id).isNotBlank()

    suspend fun signIn(activity: Activity): String {
        val webClientId = ctx.getString(R.string.google_web_client_id).trim()
        require(webClientId.isNotBlank()) { "Isi google_web_client_id di res/values/strings.xml dulu (lihat README)." }
        val res = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(GetGoogleIdOption.Builder().setFilterByAuthorizedAccounts(false).setServerClientId(webClientId).build()).build())
        val email = GoogleIdTokenCredential.createFrom(res.credential.data).id
        c.settings.update { it.copy(googleAccountEmail = email) }
        return email
    }

    fun signOut() { c.settings.update { it.copy(googleAccountEmail = null, googleBackupEnabled = false) }; WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME) }

    class NeedPermission : IllegalStateException("Setujui akses Google Drive di layar yang muncul, lalu ketuk tombolnya sekali lagi.")

    /** activity diisi bila dipanggil dari layar: izin Drive yang belum diberikan akan diminta lewat dialog Google. */
    suspend fun requestDriveAccessToken(scopeType: String, activity: Activity? = null): String = suspendCancellableCoroutine { cont ->
        val scopeUri = if (scopeType == "file") "https://www.googleapis.com/auth/drive.file" else "https://www.googleapis.com/auth/drive.appdata"
        Identity.getAuthorizationClient(activity ?: ctx).authorize(AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(scopeUri))).build())
            .addOnSuccessListener { res ->
                val t = res.accessToken; val pi = res.pendingIntent
                when {
                    !cont.isActive -> Unit
                    t != null -> cont.resume(t)
                    else -> {
                        if (activity != null && pi != null) runCatching { activity.startIntentSenderForResult(pi.intentSender, 7001, null, 0, 0, 0) }
                        cont.resumeWithException(NeedPermission())
                    }
                }
            }
            .addOnFailureListener { e -> if (cont.isActive) cont.resumeWithException(e) }
    }

    private fun spaces(scope: String) = if (scope == "appdata") "appDataFolder" else "drive"

    /** Backup terbaru yang sudah ada di Drive, atau null. */
    private fun findLatest(token: String, scope: String): String? =
        http.newCall(Request.Builder().url("https://www.googleapis.com/drive/v3/files?spaces=${spaces(scope)}&q=" + java.net.URLEncoder.encode("name contains 'kaitaz_backup' and trashed = false", "UTF-8") + "&orderBy=modifiedTime+desc&pageSize=1&fields=files(id)").header("Authorization", "Bearer $token").get().build()).execute().use { res ->
            if (!res.isSuccessful) error("Google Drive menolak (HTTP ${res.code})")
            (((Json.parseToJsonElement(res.body?.string().orEmpty()) as JsonObject)["files"] as? JsonArray)?.firstOrNull() as? JsonObject)?.let { (it["id"] as? JsonPrimitive)?.contentOrNull }
        }

    suspend fun uploadNow(password: String, activity: Activity? = null): String = withContext(Dispatchers.IO) {
        val s = c.settings.state.value
        val token = requestDriveAccessToken(s.googleBackupScope, activity)
        val file = c.backup.createBackupFile(BackupOptions(includePrivateChats = s.googleBackupIncludePrivate, password = password))
        try {
            val existing = findLatest(token, s.googleBackupScope)
            val name = if (password.isNotBlank()) "kaitaz_backup_latest.kzt" else "kaitaz_backup_latest.zip"
            val parents = if (s.googleBackupScope == "appdata" && existing == null) "\"parents\":[\"appDataFolder\"]," else ""
            val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
                .addPart("{$parents\"name\":\"$name\",\"mimeType\":\"application/octet-stream\"}".toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addPart(file.asRequestBody("application/octet-stream".toMediaType())).build()
            // Perbarui berkas yang sama (Drive menyimpan revisinya), bukan menumpuk berkas baru.
            val base = "https://www.googleapis.com/upload/drive/v3/files"
            val req = Request.Builder().header("Authorization", "Bearer $token")
                .url(if (existing != null) "$base/$existing?uploadType=multipart" else "$base?uploadType=multipart")
                .let { if (existing != null) it.patch(body) else it.post(body) }.build()
            http.newCall(req).execute().use { res -> if (!res.isSuccessful) error("Gagal unggah (HTTP ${res.code})") }
            c.settings.update { it.copy(lastCloudBackupAt = System.currentTimeMillis()) }
            "Backup (${file.length() / 1024} KB${if (password.isNotBlank()) ", terenkripsi" else ""}) terunggah ke Google Drive."
        } finally { file.delete() }
    }

    suspend fun restoreLatest(password: String, activity: Activity? = null): String = withContext(Dispatchers.IO) {
        val s = c.settings.state.value
        val token = requestDriveAccessToken(s.googleBackupScope, activity)
        val fileId = findLatest(token, s.googleBackupScope) ?: error("Backup tidak ditemukan di Drive")
        http.newCall(Request.Builder().url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media").header("Authorization", "Bearer $token").get().build()).execute().use { res ->
            if (!res.isSuccessful) error("Gagal unduh (HTTP ${res.code})")
            c.backup.restore(res.body?.byteStream() ?: error("Kosong"), password)
        }
    }

    fun scheduleAutoBackup(enabled: Boolean, wifiOnly: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (!enabled) { wm.cancelUniqueWork(WORK_NAME); return }
        val req = PeriodicWorkRequestBuilder<GoogleBackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()).build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
    companion object { const val WORK_NAME = "kaitaz_google_drive_backup" }
}

class GoogleBackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as? KaiTazApp)?.container ?: return Result.failure()
        if (!c.settings.state.value.googleBackupEnabled) return Result.success()
        return try { c.driveBackup.uploadNow(c.keys.backupPassword); Result.success() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            // Izin dicabut tidak akan sembuh dengan mengulang; beri tahu pengguna.
            if (e is GoogleDriveBackup.NeedPermission || runAttemptCount >= 3) {
                c.notifier.workflow("drive_backup", "Backup Google Drive gagal", if (e is GoogleDriveBackup.NeedPermission) "Buka Pengaturan › Backup lalu ketuk Backup Sekarang untuk memberi izin lagi." else e.message ?: "Coba lagi nanti.")
                Result.failure()
            } else Result.retry()
        }
    }
}
