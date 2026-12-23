package com.kaitaz.app.workflow

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.kaitaz.app.AppContainer
import com.kaitaz.app.KaiTazApp
import com.kaitaz.app.R
import com.kaitaz.app.data.db.NoteEntity
import com.kaitaz.app.engine.Notifier

class WfScheduler(private val ctx: Context, private val c: AppContainer) {
    private val am get() = ctx.getSystemService(AlarmManager::class.java)
    fun canExact(): Boolean = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    fun batteryUnrestricted(): Boolean = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    fun exactAlarmSettingsIntent(): Intent? = if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")) else null
    fun batterySettingsIntent(): Intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
    fun nextAt(wfId: String): Long? = c.workflows.get(wfId)?.takeIf { it.schedule.enabled }?.let { WfTime.next(it.schedule, System.currentTimeMillis()) }
    /** Dipanggil saat app dibuka / HP menyala: jadwal yang terlewat selama mati dijalankan bila diizinkan. */
    fun rescheduleAll() = c.workflows.workflows.value.forEach { wf ->
        val planned = c.workflows.plannedAt(wf.id)
        if (wf.schedule.enabled && planned in 1..System.currentTimeMillis()) enqueue(ctx, wf.id, planned)
        reschedule(wf)
    }
    fun reschedule(wf: Workflow) {
        cancel(wf.id); if (!wf.schedule.enabled) { c.workflows.setPlannedAt(wf.id, 0); return }
        val at = WfTime.next(wf.schedule, System.currentTimeMillis()); val pi = pending(wf.id, at)
        c.workflows.setPlannedAt(wf.id, at)
        runCatching { if (canExact()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
            .onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
    }
    fun cancel(wfId: String) = am.cancel(pending(wfId, 0))
    private fun pending(wfId: String, at: Long) = PendingIntent.getBroadcast(ctx, wfId.hashCode(), Intent(ctx, WfAlarmReceiver::class.java).putExtra("wfId", wfId).putExtra("at", at), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    companion object {
        const val LATE_MS = 30 * 60_000L
        fun enqueue(ctx: Context, wfId: String, plannedAt: Long) {
            val req = OneTimeWorkRequestBuilder<WfScheduleWorker>()
                .setInputData(Data.Builder().putString("wfId", wfId).putLong("at", plannedAt).build())
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("wf_$wfId", ExistingWorkPolicy.KEEP, req)
        }
    }
}

class WfAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val wfId = intent.getStringExtra("wfId") ?: return
        WfScheduler.enqueue(context, wfId, intent.getLongExtra("at", 0L))
        // Alarm berikutnya dipasang sekarang juga, tidak menunggu alur selesai.
        (context.applicationContext as? KaiTazApp)?.container?.let { c -> runCatching { c.workflows.get(wfId)?.let { c.wfScheduler.reschedule(it) } } }
    }
}

class WfBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { (context.applicationContext as? KaiTazApp)?.let { runCatching { it.container.wfScheduler.rescheduleAll() } } }
}

class WfScheduleWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, Notifier.CH_CHAT).setSmallIcon(R.drawable.ic_launcher).setContentTitle("Menjalankan alur terjadwal…").setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(103, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(103, n)
    }
    override suspend fun doWork(): Result {
        val wfId = inputData.getString("wfId") ?: return Result.failure()
        val c = (applicationContext as? KaiTazApp)?.container ?: return Result.failure()
        val wf = c.workflows.get(wfId)?.takeIf { it.schedule.enabled } ?: return Result.success()
        val at = inputData.getLong("at", 0L); val s = wf.schedule
        if (!c.workflows.claimPlanned(wfId, at)) return Result.success()
        if (s.missed == "skip" && at > 0 && System.currentTimeMillis() - at > WfScheduler.LATE_MS) return Result.success()
        val budget = c.settings.state.value.scheduleMonthlyBudgetRp
        if (budget > 0 && c.workflows.scheduledCostThisMonth() >= budget) {
            c.notifier.workflow(wf.id, "Jadwal dijeda: ${wf.name}", "Batas anggaran bulanan tercapai."); return Result.success()
        }
        runCatching { setForeground(getForegroundInfo()) } // tanpa ini Android membatasi 10 menit
        val run = c.wfRunner.runAndAwait(wf, s.inputs, WorkflowRunner.Policy(true, s.autoApprove.toSet(), s.onAsk, s.budget), "schedule")
        if (s.toChat) runCatching { c.wfRunner.sendToChat(run, reuse = true) }
        if (s.toNote && run.status == "done" && !run.result.isNullOrBlank() && wf.nodes.none { it.type == "note" })
            runCatching { c.notes.save(NoteEntity(c.notes.newId(), "${wf.name} · ${WfTime.format(run.startedAt)}", run.result, pinnedToContext = false)) }
        if (s.notify) c.notifier.workflow(wf.id, if (run.status == "done") wf.name else "${wf.name} gagal", run.result?.take(280) ?: run.error ?: "Selesai")
        return Result.success()
    }
}
