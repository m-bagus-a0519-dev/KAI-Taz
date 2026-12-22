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
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class GoogleDriveBackup(private val ctx: Context, private val c: AppContainer) {
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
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

    suspend fun requestDriveAccessToken(scopeType: String): String = suspendCancellableCoroutine { cont ->
        val scopeUri = if (scopeType == "file") "https://www.googleapis.com/auth/drive.file" else "https://www.googleapis.com/auth/drive.appdata"
        Identity.getAuthorizationClient(ctx).authorize(AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(scopeUri))).build())
            .addOnSuccessListener { res -> val t = res.accessToken; if (t != null && cont.isActive) cont.resume(t) else if (cont.isActive) cont.resumeWithException(IllegalStateException("Perlu izin Google Drive")) }
            .addOnFailureListener { e -> if (cont.isActive) cont.resumeWithException(e) }
    }

    suspend fun uploadNow(password: String): String = withContext(Dispatchers.IO) {
        val s = c.settings.state.value
        val token = requestDriveAccessToken(s.googleBackupScope)
        val bytes = c.backup.createBackupBytes(BackupOptions(includePrivateChats = s.googleBackupIncludePrivate, password = password))
        val name = if (password.isNotBlank()) "kaitaz_backup_latest.kzt" else "kaitaz_backup_latest.zip"
        val parents = if (s.googleBackupScope == "appdata") "\"parents\":[\"appDataFolder\"]," else ""
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart("{$parents\"name\":\"$name\",\"mimeType\":\"application/octet-stream\"}".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(bytes.toRequestBody("application/octet-stream".toMediaType())).build()
        http.newCall(Request.Builder().url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart").header("Authorization", "Bearer $token").post(body).build()).execute().use { res ->
            if (!res.isSuccessful) error("Gagal unggah (${res.code})")
        }
        c.settings.update { it.copy(lastCloudBackupAt = System.currentTimeMillis()) }
        "Backup (${bytes.size / 1024} KB) terunggah ke Google Drive."
    }

    suspend fun restoreLatest(password: String): String = withContext(Dispatchers.IO) {
        val s = c.settings.state.value
        val token = requestDriveAccessToken(s.googleBackupScope)
        val spaces = if (s.googleBackupScope == "appdata") "appDataFolder" else "drive"
        val fileId = http.newCall(Request.Builder().url("https://www.googleapis.com/drive/v3/files?spaces=$spaces&q=name+contains+'kaitaz_backup'&orderBy=modifiedTime+desc&pageSize=1").header("Authorization", "Bearer $token").get().build()).execute().use { res ->
            if (!res.isSuccessful) error("HTTP ${res.code}")
            (((Json.parseToJsonElement(res.body?.string().orEmpty()) as JsonObject)["files"] as? JsonArray)?.firstOrNull() as? JsonObject)?.let { (it["id"] as? JsonPrimitive)?.contentOrNull } ?: error("Backup tidak ditemukan di Drive")
        }
        val bytes = http.newCall(Request.Builder().url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media").header("Authorization", "Bearer $token").get().build()).execute().use { res ->
            if (!res.isSuccessful) error("Gagal unduh (${res.code})"); res.body?.bytes() ?: error("Kosong")
        }
        c.backup.restoreBackupBytes(bytes, password)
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
        return runCatching { c.driveBackup.uploadNow(""); Result.success() }.getOrElse { Result.retry() }
    }
}
