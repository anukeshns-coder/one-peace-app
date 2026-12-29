package app.onepeace

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The one evening reminder. An alarm goes off at the set time each day. When it does,
 * the app looks at whether tonight's close-out is done: if it is, nothing is shown.
 */
object Nudge {
    private const val CHANNEL = "nudge"
    private const val NOTIFICATION_ID = 2

    /** The next time the nudge is due, as a clock time on the phone. */
    fun nextTime(now: LocalDateTime, minutesAfterMidnight: Int): LocalDateTime {
        val today = now.toLocalDate().atStartOfDay().plusMinutes(minutesAfterMidnight.toLong())
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    fun schedule(context: Context) {
        val store = App.store
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, NudgeReceiver::class.java).setAction("app.onepeace.NUDGE"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        am.cancel(pi)
        if (!store.nudgeOn) return
        val at = nextTime(LocalDateTime.now(), store.nudgeMinutes).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        try {
            // An exact alarm that still fires when the phone has been idle. If Android does
            // not allow exact alarms, the fallback can arrive a few minutes late.
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun exactAllowed(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    fun fire(context: Context) {
        val store = App.store
        val day = store.dayIfKnown(store.today())
        if (store.nudgeOn && day?.journalDone != true && !Recorder.recording) show(context)
        schedule(context)
    }

    private fun show(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Evening nudge", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "One reminder in the evening, only if the night close-out is not done"
            },
        )
        val open = PendingIntent.getActivity(
            context, 2, Intent(context, MainActivity::class.java).putExtra("open", "night"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Night walk")
            .setContentText("Close out the day when you are ready.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setColor(0xFFA78BFA.toInt())
            .build()
        try { nm.notify(NOTIFICATION_ID, n) } catch (e: SecurityException) { /* notifications are switched off */ }
    }

    fun clear(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
    }
}

class NudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) = Nudge.fire(context)
}

/** Alarms are lost when the phone restarts or the app is updated. This sets the nudge again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Nudge.schedule(context)
        if (App.store.waiting() > 0) SyncJob.schedule(context)
    }
}
