package io.github.cstone1983.homebrain

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** Raises a due alert, and handles its Stop, Snooze and Done buttons. */
class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alert = intent.getStringExtra(EXTRA_ALERT)?.let { PhoneAlert.fromJson(JSONObject(it)) } ?: return
        val nm = context.getSystemService(NotificationManager::class.java)
        when (intent.action) {
            ACTION_FIRE -> show(context, alert)
            ACTION_STOP -> nm.cancel(notificationId(alert))
            ACTION_SNOOZE -> {
                nm.cancel(notificationId(alert))
                AlertScheduler(context).snooze(alert, SNOOZE_MINUTES)
            }
            ACTION_DONE -> {
                nm.cancel(notificationId(alert))
                if (!alert.isAsset) DoneWorker.enqueue(context, alert.entryId)
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "io.github.cstone1983.homebrain.ALERT"
        const val ACTION_STOP = "io.github.cstone1983.homebrain.ALERT_STOP"
        const val ACTION_SNOOZE = "io.github.cstone1983.homebrain.ALERT_SNOOZE"
        const val ACTION_DONE = "io.github.cstone1983.homebrain.ALERT_DONE"
        const val EXTRA_ALERT = "alert"
        const val SNOOZE_MINUTES = 10

        /** Snoozed copies share the original's notification, so one Stop clears it. */
        fun notificationId(a: PhoneAlert): Int = a.key.removeSuffix("|snooze").hashCode()

        private fun action(ctx: Context, a: PhoneAlert, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                ctx, notificationId(a) * 31 + code,
                Intent(ctx, AlertReceiver::class.java).setAction(action).putExtra(EXTRA_ALERT, a.toJson().toString()),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        fun show(ctx: Context, a: PhoneAlert) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            AlertScheduler.makeChannels(ctx)
            val open = PendingIntent.getActivity(ctx, notificationId(a), AlertScheduler.openIntent(ctx, a.entryId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val text = listOf(a.whenText, a.place).filter { it.isNotEmpty() }.joinToString(" · ")
            val b = NotificationCompat.Builder(ctx, if (a.isAlarm) AlertScheduler.CHANNEL_ALARM else AlertScheduler.CHANNEL_NOTIFY)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(a.title)
                .setContentText(text)
                .setContentIntent(open)
                .setWhen(a.atMillis)
                .setShowWhen(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
            if (a.isAlarm) {
                val ring = PendingIntent.getActivity(ctx, notificationId(a) + 1,
                    Intent(ctx, AlarmActivity::class.java).putExtra(EXTRA_ALERT, a.toJson().toString())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                b.setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setFullScreenIntent(ring, true)
                    .setOngoing(true)
                    .setAutoCancel(false)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setDeleteIntent(action(ctx, a, ACTION_STOP, 1))
                    .addAction(0, "Stop", action(ctx, a, ACTION_STOP, 1))
                    .addAction(0, "Snooze $SNOOZE_MINUTES min", action(ctx, a, ACTION_SNOOZE, 2))
            } else {
                b.setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .setAutoCancel(true)
                // A warranty reminder is about an appliance, which has nothing to mark done.
                if (!a.isAsset) b.addAction(0, "Mark done", action(ctx, a, ACTION_DONE, 3))
                b.addAction(0, "Snooze $SNOOZE_MINUTES min", action(ctx, a, ACTION_SNOOZE, 2))
            }
            val n = b.build()
            // Alarms keep sounding until they are stopped, snoozed or opened.
            if (a.isAlarm) n.flags = n.flags or Notification.FLAG_INSISTENT
            ctx.getSystemService(NotificationManager::class.java).notify(notificationId(a), n)
        }
    }
}

/** Sets the stored alerts and geofences again after a restart, an app update or a clock change, and makes
 *  sure the background refresh is scheduled. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> {
                AlertScheduler(context).restore()
                GeofenceManager(context).register()
                AlertWorker.schedule(context)
            }
        }
    }
}
