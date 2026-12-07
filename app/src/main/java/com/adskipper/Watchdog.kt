package com.adskipper

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * «Сторож»: раз в ~15 минут проверяет, не выключился ли сервис AdSkipper.
 *
 * Сам включить сервис обратно приложение не может — Android разрешает это только человеку.
 * Поэтому, если сервис был включён, а теперь выключен (система остановила его, телефон
 * «экономил батарею», обновление и т. п.), сторож один раз показывает уведомление.
 * Нажатие открывает AdSkipper, где одна кнопка снова ведёт к переключателю.
 */
object Watchdog {
    private const val TAG = "AdSkipper"
    private const val JOB_ID = 4201
    private const val CHANNEL_ID = "service_state"
    private const val NOTIFICATION_ID = 1
    private const val PREF_WAS_ENABLED = "was_enabled"
    private const val PREF_NOTIFIED = "off_notified"
    private const val PERIOD_MS = 15 * 60 * 1000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("adskipper", Context.MODE_PRIVATE)

    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java) ?: return
        if (js.getPendingJob(JOB_ID) != null) return
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(ctx, WatchdogJob::class.java))
                .setPeriodic(PERIOD_MS)
                .build()
        )
    }

    /** Сервис включён: запоминаем и убираем старое уведомление, если оно висит. */
    fun markEnabled(ctx: Context) {
        prefs(ctx).edit().putBoolean(PREF_WAS_ENABLED, true).putBoolean(PREF_NOTIFIED, false).apply()
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    fun check(ctx: Context) {
        if (isServiceEnabled(ctx)) {
            markEnabled(ctx)
            return
        }
        val p = prefs(ctx)
        // Напоминаем один раз на каждое выключение и только если сервис раньше был включён
        if (!p.getBoolean(PREF_WAS_ENABLED, false) || p.getBoolean(PREF_NOTIFIED, false)) return
        if (notifyOff(ctx)) p.edit().putBoolean(PREF_NOTIFIED, true).apply()
    }

    fun isServiceEnabled(ctx: Context): Boolean {
        val me = ComponentName(ctx, SkipAdService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        return enabled.split(':').any { it.equals(me, ignoreCase = true) }
    }

    fun canNotify(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun notifyOff(ctx: Context): Boolean {
        if (!canNotify(ctx)) return false
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, ctx.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CHANNEL_ID) else Notification.Builder(ctx)
        val n = b.setSmallIcon(android.R.drawable.ic_media_ff)
            .setContentTitle(ctx.getString(R.string.notif_title))
            .setContentText(ctx.getString(R.string.notif_text))
            .setStyle(Notification.BigTextStyle().bigText(ctx.getString(R.string.notif_text)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        return try {
            nm.notify(NOTIFICATION_ID, n)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Нет разрешения на уведомления", e)
            false
        }
    }
}

/** Периодическая задача Android, которая просто зовёт сторожа. */
class WatchdogJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        try {
            Watchdog.check(this)
        } catch (t: Throwable) {
            Log.w("AdSkipper", "Сторож: ошибка", t)
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
