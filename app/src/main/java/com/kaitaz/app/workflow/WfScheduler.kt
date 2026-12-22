package com.kaitaz.app.workflow

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.work.*
import com.kaitaz.app.AppContainer
import com.kaitaz.app.KaiTazApp
import java.util.Calendar

class WfScheduler(private val ctx: Context, private val c: AppContainer) {
    private val am get() = ctx.getSystemService(AlarmManager::class.java)
    fun canExact(): Boolean = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    fun batteryUnrestricted(): Boolean = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    fun exactAlarmSettingsIntent(): Intent? = if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")) else null
    fun batterySettingsIntent(): Intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
    fun nextAt(wfId: String): Long? = c.workflows.get(wfId)?.takeIf { it.schedule.enabled }?.let { WfTime.next(it.schedule, System.currentTimeMillis()) }
    fun rescheduleAll() = c.workflows.workflows.value.forEach { reschedule(it) }
    fun reschedule(wf: Workflow) {
        cancel(wf.id); if (!wf.schedule.enabled) return
        val at = WfTime.next(wf.schedule, System.currentTimeMillis()); val pi = pending(wf.id)
        if (canExact()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }
    fun cancel(wfId: String) = am.cancel(pending(wfId))
    private fun pending(wfId: String) = PendingIntent.getBroadcast(ctx, wfId.hashCode(), Intent(ctx, WfAlarmReceiver::class.java).putExtra("wfId", wfId), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    companion object { fun monthStart(): Long = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis }
}

class WfAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val wfId = intent.getStringExtra("wfId") ?: return
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<WfScheduleWorker>().setInputData(Data.Builder().putString("wfId", wfId).build()).build())
    }
}

class WfBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { (context.applicationContext as? KaiTazApp)?.let { runCatching { it.container.wfScheduler.rescheduleAll() } } }
}

class WfScheduleWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val wfId = inputData.getString("wfId") ?: return Result.failure()
        val c = (applicationContext as? KaiTazApp)?.container ?: return Result.failure()
        val wf = c.workflows.get(wfId) ?: return Result.success()
        val budget = c.settings.state.value.scheduleMonthlyBudgetRp
        if (budget > 0 && c.workflows.scheduledCostSince(WfScheduler.monthStart()) >= budget) {
            c.notifier.workflow(wf.id, "Jadwal dijeda: ${wf.name}", "Batas anggaran bulanan tercapai."); return Result.success()
        }
        val run = c.wfRunner.runAndAwait(wf, wf.schedule.inputs, WorkflowRunner.Policy(true, wf.schedule.autoApprove.toSet(), wf.schedule.onAsk, wf.schedule.budget), "schedule")
        if (wf.schedule.notify) c.notifier.workflow(wf.id, "Alur terjadwal: ${wf.name}", run.result?.take(280) ?: run.error ?: "Selesai")
        c.wfScheduler.reschedule(wf)
        return Result.success()
    }
}
