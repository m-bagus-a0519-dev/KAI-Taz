package com.kaitaz.app.engine

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kaitaz.app.R

class Notifier(private val ctx: Context) {
    private val nm get() = ctx.getSystemService(NotificationManager::class.java)
    fun canPost(): Boolean = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    fun ensureChannels() {
        nm.createNotificationChannel(NotificationChannel(CH_CHAT, "Percakapan & Agen", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_WF, "Alur Kerja & Jadwal", NotificationManager.IMPORTANCE_DEFAULT))
    }
    fun workflow(id: String, title: String, body: String) {
        if (!canPost()) return
        nm.notify(id.hashCode(), NotificationCompat.Builder(ctx, CH_WF).setSmallIcon(R.drawable.ic_launcher).setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body)).setAutoCancel(true).build())
    }
    companion object { const val CH_CHAT = "kaitaz_chat"; const val CH_WF = "kaitaz_workflow" }
}

class StreamService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(101, NotificationCompat.Builder(this, Notifier.CH_CHAT).setSmallIcon(R.drawable.ic_launcher).setContentTitle("KAI Taz sedang memproses…").setOngoing(true).build())
        return START_NOT_STICKY
    }
    companion object {
        fun start(ctx: Context) = runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, StreamService::class.java)) }
        fun stop(ctx: Context) = runCatching { ctx.stopService(Intent(ctx, StreamService::class.java)) }
        /** Hanya berhenti bila tidak ada jawaban maupun alur yang masih berjalan. */
        fun stopIfIdle(c: com.kaitaz.app.AppContainer) { if (c.engine.streams.value.isEmpty() && c.wfRunner.active.value.isEmpty()) stop(c.app) }
    }
}
