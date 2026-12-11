package io.github.cstone1983.homebrain

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime

/** One notification or alarm the phone has to raise, as the server's GET /alerts lists it. */
data class PhoneAlert(
    val key: String,
    val entryId: String,
    val title: String,
    val place: String,
    val kind: String,
    val atMillis: Long,
    val target: String,
    val daysBefore: Int,
    /** Replaces the "Today"/"Tomorrow" line, e.g. "Arrived at Home" for a place reminder. */
    val label: String = "",
) {
    val isAlarm: Boolean get() = kind == KIND_ALARM
    /** A warranty reminder: about an appliance, so it opens that and has no Mark done. */
    val isAsset: Boolean get() = entryId.startsWith(ASSET_PREFIX)

    /** What the notification says under the title, e.g. "Due tomorrow" or "Today". */
    val whenText: String
        get() = if (label.isNotEmpty()) label else when (daysBefore) {
            0 -> "Today"
            1 -> "Tomorrow"
            else -> "In $daysBefore days, " + Dates.show(target)
        }

    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("entry_id", entryId).put("title", title).put("property", place)
        .put("kind", kind).put("at_millis", atMillis).put("target", target).put("days_before", daysBefore).put("label", label)

    companion object {
        const val KIND_NOTIFY = "notify"
        const val KIND_ALARM = "alarm"
        const val ASSET_PREFIX = "asset:"

        /** From the API's list (with "at" as an ISO time with offset) or from the phone's own copy. */
        fun fromJson(o: JSONObject): PhoneAlert? = try {
            val millis = if (o.has("at_millis")) o.getLong("at_millis")
            else OffsetDateTime.parse(o.s("at")).toInstant().toEpochMilli()
            PhoneAlert(
                key = o.s("key"), entryId = o.s("entry_id"), title = o.s("title").ifEmpty { "Home Brain" },
                place = o.s("property"), kind = if (o.s("kind") == KIND_ALARM) KIND_ALARM else KIND_NOTIFY,
                atMillis = millis, target = o.s("target"), daysBefore = o.optInt("days_before", 0),
                label = o.s("label").ifEmpty {
                    // an alert on a set day: say "Reminder", and the due date when the item has another one
                    val on = o.s("on")
                    when {
                        on.isEmpty() -> ""
                        o.s("target").isEmpty() || o.s("target") == on -> "Reminder"
                        else -> "Reminder, due " + Dates.show(o.s("target"))
                    }
                },
            ).takeIf { it.key.isNotEmpty() && it.entryId.isNotEmpty() }
        } catch (e: Exception) {
            null
        }

        fun listFrom(a: JSONArray?): List<PhoneAlert> = a.objects().mapNotNull { fromJson(it) }
    }
}

/** How an entry's alert rules read in the app. [rules] null means the server's default. */
object AlertRules {
    /** A rule that fires on arriving at or leaving a saved place, not at a time. */
    fun isPlace(rule: JSONObject): Boolean = rule.s("when") == PlaceAlert.ARRIVE || rule.s("when") == PlaceAlert.LEAVE

    /** [placeNames] maps saved place ids to names, for place rules. */
    fun describe(rule: JSONObject, placeNames: Map<String, String> = emptyMap()): String {
        val kind = if (rule.s("kind") == PhoneAlert.KIND_ALARM) "Alarm" else "Notification"
        if (isPlace(rule)) {
            val name = placeNames[rule.s("place")] ?: "a place that was removed"
            return if (rule.s("when") == PlaceAlert.LEAVE) "$kind when you leave $name" else "$kind when you arrive at $name"
        }
        val time = rule.s("time").let { if (it.isEmpty()) "at the usual time" else "at " + Dates.clock(it) }
        val on = rule.s("on")
        if (on.isNotEmpty()) return "$kind on ${Dates.show(on)} $time"
        val days = rule.optInt("days_before", 0)
        val day = when (days) {
            0 -> "on the day"
            1 -> "1 day before"
            else -> "$days days before"
        }
        return "$kind $day $time"
    }

    /** The server's default when an entry has no rules of its own. */
    fun defaultText(entry: JSONObject): String {
        if (entry.s("type") !in DEFAULT_TYPES) return "None (notes and references get no alerts unless you add one)"
        val lead = entry.optInt("lead_days", 0)
        return if (lead > 0) "Notification $lead days before and on the day, at the usual time"
        else "Notification on the day, at the usual time"
    }

    /** A rule on a set day, which works whether or not the item has a date. */
    fun isSetDay(rule: JSONObject): Boolean = rule.s("on").isNotEmpty()

    fun hasDate(entry: JSONObject): Boolean =
        entry.s("next_due").isNotEmpty() || entry.s("date").isNotEmpty() || entry.s("date_from").isNotEmpty()

    private val DEFAULT_TYPES = setOf("task", "maintenance", "agreement", "event")
}

/**
 * Keeps the phone's own alarms in step with the server's list. The list is stored on the phone,
 * so the alerts still fire with no connection and come back after a restart.
 */
class AlertScheduler(context: Context) {
    private val ctx = context.applicationContext
    private val alarms = ctx.getSystemService(AlarmManager::class.java)
    private val store = ctx.getSharedPreferences("alerts", Context.MODE_PRIVATE)

    /** Exact timing needs the "Alarms & reminders" permission on Android 12 and later. */
    val canBeExact: Boolean
        get() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    val scheduled: List<PhoneAlert>
        get() = try {
            PhoneAlert.listFrom(JSONArray(store.getString("list", "[]")))
        } catch (e: Exception) {
            emptyList()
        }

    /** Replaces the phone's alerts with [list]: drops ones no longer there, sets the rest. */
    fun apply(list: List<PhoneAlert>) {
        val now = System.currentTimeMillis()
        val keep = list.filter { it.atMillis > now }
        val keys = keep.map { it.key }.toSet()
        for (old in scheduled) if (old.key !in keys) cancel(old)
        for (a in keep) set(a)
        val arr = JSONArray()
        keep.forEach { arr.put(it.toJson()) }
        store.edit().putString("list", arr.toString()).putLong("updated", now).apply()
    }

    val lastUpdated: Long get() = store.getLong("updated", 0)

    /** After a restart or a clock change: sets the stored alerts again. */
    fun restore() = apply(scheduled)

    fun clear() {
        for (a in scheduled) cancel(a)
        store.edit().clear().apply()
    }

    fun set(a: PhoneAlert) {
        val pi = pending(a)
        when {
            a.isAlarm && canBeExact -> {
                val show = PendingIntent.getActivity(ctx, a.key.hashCode(), openIntent(ctx, a.entryId),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(a.atMillis, show), pi)
            }
            canBeExact -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.atMillis, pi)
            else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.atMillis, pi)
        }
    }

    fun cancel(a: PhoneAlert) = alarms.cancel(pending(a))

    /** Rings again [minutes] later; the snoozed copy is not in the stored list, so a refresh keeps it. */
    fun snooze(a: PhoneAlert, minutes: Int) {
        set(a.copy(key = a.key + "|snooze", atMillis = System.currentTimeMillis() + minutes * 60_000L))
    }

    private fun pending(a: PhoneAlert): PendingIntent {
        val i = Intent(ctx, AlertReceiver::class.java).setAction(AlertReceiver.ACTION_FIRE)
            .putExtra(AlertReceiver.EXTRA_ALERT, a.toJson().toString())
        return PendingIntent.getBroadcast(ctx, a.key.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        const val CHANNEL_NOTIFY = "reminders"
        const val CHANNEL_ALARM = "alarms"
        const val EXTRA_OPEN_ENTRY = "open_entry"

        fun openIntent(ctx: Context, entryId: String): Intent =
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_OPEN_ENTRY, entryId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** Reminders make the usual notification sound; alarms use the alarm sound and the alarm
         *  volume, and count as alarms under Do Not Disturb. */
        fun makeChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_NOTIFY, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Notifications for Home Brain items"
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALARM, "Alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Home Brain items set to ring like an alarm"
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                    )
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 800, 400, 800)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
            )
        }
    }
}

/** Fetches the next weeks of alerts from the server and sets them on the phone, with the
 *  geofences for place reminders. Returns how many timed alerts are set. */
suspend fun refreshAlerts(ctx: Context, api: Api): Int {
    val r = api.get("/alerts", mapOf("days" to "45"))
    val list = PhoneAlert.listFrom(r.optJSONArray("alerts"))
    AlertScheduler(ctx).apply(list)
    // An older server sends no places; leave the phone's copy alone then.
    if (r.has("places") && r.has("place_alerts")) {
        GeofenceManager(ctx).apply(SavedPlace.listFrom(r.optJSONArray("places")), PlaceAlert.listFrom(r.optJSONArray("place_alerts")))
    }
    return list.size
}
