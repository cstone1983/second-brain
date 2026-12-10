package io.github.cstone1983.homebrain

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale
import kotlin.coroutines.resume

/** A saved place, as GET /alerts and /places list it. */
data class SavedPlace(val id: String, val name: String, val address: String, val lat: Double, val lon: Double, val radius: Int) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("address", address)
        .put("latitude", lat).put("longitude", lon).put("radius_m", radius)

    companion object {
        fun fromJson(o: JSONObject): SavedPlace? = try {
            SavedPlace(o.s("id"), o.s("name"), o.s("address"), o.getDouble("latitude"), o.getDouble("longitude"),
                o.optInt("radius_m", 150)).takeIf { it.id.isNotEmpty() }
        } catch (e: Exception) {
            null
        }

        fun listFrom(a: JSONArray?): List<SavedPlace> = a.objects().mapNotNull { fromJson(it) }
    }
}

/** An item's "when I arrive at / leave" reminder, as GET /alerts lists it under place_alerts. */
data class PlaceAlert(
    val key: String, val entryId: String, val title: String, val kind: String,
    val whenType: String, val placeId: String, val placeName: String, val from: String,
) {
    /** Fires once for each date it starts from, so a recurring item rings again after its next due date. */
    val firedKey: String get() = "$key|$from"

    fun toJson(): JSONObject = JSONObject().put("key", key).put("entry_id", entryId).put("title", title).put("kind", kind)
        .put("when", whenType).put("place_id", placeId).put("place_name", placeName).put("from", from)

    companion object {
        const val ARRIVE = "arrive"
        const val LEAVE = "leave"

        fun fromJson(o: JSONObject): PlaceAlert? = PlaceAlert(
            o.s("key"), o.s("entry_id"), o.s("title").ifEmpty { "Home Brain" },
            if (o.s("kind") == PhoneAlert.KIND_ALARM) PhoneAlert.KIND_ALARM else PhoneAlert.KIND_NOTIFY,
            if (o.s("when") == LEAVE) LEAVE else ARRIVE, o.s("place_id"), o.s("place_name"), o.s("from"),
        ).takeIf { it.key.isNotEmpty() && it.entryId.isNotEmpty() && it.placeId.isNotEmpty() }

        fun listFrom(a: JSONArray?): List<PlaceAlert> = a.objects().mapNotNull { fromJson(it) }
    }
}

object Location {
    fun hasFine(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Geofences only fire with the app closed once "Allow all the time" is given (Android 10 and later). */
    fun hasBackground(ctx: Context): Boolean = hasFine(ctx) && (Build.VERSION.SDK_INT < 29 ||
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)

    private suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { cont ->
        addOnCompleteListener { t -> if (cont.isActive) cont.resume(if (t.isSuccessful) t.result else null) }
    }

    /** Where the phone is now, or null if it can't tell (no permission, location off, timed out). */
    @SuppressLint("MissingPermission")
    suspend fun here(ctx: Context): Pair<Double, Double>? {
        if (!hasFine(ctx)) return null
        return try {
            val client = LocationServices.getFusedLocationProviderClient(ctx)
            val cancel = CancellationTokenSource()
            val loc = withTimeoutOrNull(20_000) {
                client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cancel.token).await()
            } ?: run {
                cancel.cancel()
                client.lastLocation.await()
            }
            loc?.let { it.latitude to it.longitude }
        } catch (e: Exception) {
            Log.w(TAG, "couldn't get the location", e)
            null
        }
    }

    /** One line for an address the geocoder found. */
    fun line(a: Address): String =
        (0..a.maxAddressLineIndex).mapNotNull { a.getAddressLine(it) }.joinToString(", ").ifEmpty {
            listOfNotNull(a.featureName, a.locality, a.adminArea).joinToString(", ")
        }

    /** Looks an address up with the phone's geocoder. Empty when nothing matched or there's no geocoder. */
    suspend fun lookUp(ctx: Context, text: String): List<Address> {
        if (text.isBlank() || !Geocoder.isPresent()) return emptyList()
        val g = Geocoder(ctx, Locale.getDefault())
        return try {
            if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { cont ->
                g.getFromLocationName(text.trim(), 5, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) { if (cont.isActive) cont.resume(addresses) }
                    override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(emptyList()) }
                })
            } else withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                g.getFromLocationName(text.trim(), 5) ?: emptyList()
            }
        } catch (e: Exception) {
            Log.w(TAG, "geocoder failed", e)
            emptyList()
        }
    }

    /** The street address at a spot, or "" when the geocoder can't say. */
    suspend fun addressAt(ctx: Context, lat: Double, lon: Double): String {
        if (!Geocoder.isPresent()) return ""
        val g = Geocoder(ctx, Locale.getDefault())
        return try {
            val found: List<Address> = if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { cont ->
                g.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) { if (cont.isActive) cont.resume(addresses) }
                    override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(emptyList()) }
                })
            } else withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                g.getFromLocation(lat, lon, 1) ?: emptyList()
            }
            found.firstOrNull()?.let { line(it) } ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    const val TAG = "HomeBrainPlaces"
}

/**
 * Keeps the phone's geofences in step with the server's place reminders. The lists are stored on
 * the phone, so the reminders still fire with no connection and come back after a restart.
 */
class GeofenceManager(context: Context) {
    private val ctx = context.applicationContext
    private val store = ctx.getSharedPreferences("geofences", Context.MODE_PRIVATE)

    val places: List<SavedPlace>
        get() = try {
            SavedPlace.listFrom(JSONArray(store.getString("places", "[]")))
        } catch (e: Exception) {
            emptyList()
        }

    val alerts: List<PlaceAlert>
        get() = try {
            PlaceAlert.listFrom(JSONArray(store.getString("alerts", "[]")))
        } catch (e: Exception) {
            emptyList()
        }

    /** How many places are being watched right now (0 when location isn't allowed all the time). */
    val watching: Int get() = store.getInt("watching", 0)

    private val fired: MutableSet<String>
        get() = (store.getStringSet("fired", emptySet()) ?: emptySet()).toMutableSet()

    /** Replaces the stored lists and sets the geofences again. */
    fun apply(places: List<SavedPlace>, alerts: List<PlaceAlert>) {
        val p = JSONArray().also { a -> places.forEach { a.put(it.toJson()) } }
        val l = JSONArray().also { a -> alerts.forEach { a.put(it.toJson()) } }
        // Forget reminders that are gone, so one that comes back (reopened) can fire again.
        val live = alerts.map { it.firedKey }.toSet()
        store.edit().putString("places", p.toString()).putString("alerts", l.toString())
            .putStringSet("fired", fired.filter { it in live }.toSet()).apply()
        register()
    }

    private fun pending(): PendingIntent {
        val i = Intent(ctx, GeofenceReceiver::class.java).setAction(GeofenceReceiver.ACTION)
        // Play services fills in the event, so this one has to be mutable.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, 7001, i, flags)
    }

    /** Sets a geofence for each saved place that has a reminder on it. */
    @SuppressLint("MissingPermission")
    fun register() {
        val used = alerts.map { it.placeId }.toSet()
        val watch = places.filter { it.id in used }.take(90)
        val client = LocationServices.getGeofencingClient(ctx)
        try {
            client.removeGeofences(pending())
        } catch (e: Exception) {
            // nothing set yet
        }
        if (watch.isEmpty() || !Location.hasBackground(ctx)) {
            store.edit().putInt("watching", 0).apply()
            return
        }
        val fences = watch.map {
            Geofence.Builder().setRequestId(it.id)
                .setCircularRegion(it.lat, it.lon, it.radius.toFloat().coerceAtLeast(100f))
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                .setNotificationResponsiveness(60_000)
                .build()
        }
        // No initial trigger: being inside a place when the list is refreshed isn't an arrival.
        val req = GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(fences).build()
        try {
            client.addGeofences(req, pending())
                .addOnSuccessListener { store.edit().putInt("watching", watch.size).apply() }
                .addOnFailureListener { e ->
                    Log.w(Location.TAG, "couldn't set geofences", e)
                    store.edit().putInt("watching", 0).apply()
                }
        } catch (e: SecurityException) {
            store.edit().putInt("watching", 0).apply()
        }
    }

    fun clear() {
        try {
            LocationServices.getGeofencingClient(ctx).removeGeofences(pending())
        } catch (e: Exception) {
            // nothing set
        }
        store.edit().clear().apply()
    }

    /** Arriving at or leaving [placeId]: raises each reminder that is due and hasn't fired yet. */
    fun onTransition(placeId: String, whenType: String, today: LocalDate = LocalDate.now()) {
        val done = fired
        val now = System.currentTimeMillis()
        for (a in alerts) {
            if (a.placeId != placeId || a.whenType != whenType) continue
            val start = Dates.parse(a.from)
            if (start != null && start.isAfter(today)) continue
            if (a.firedKey in done) continue
            done.add(a.firedKey)
            val label = (if (whenType == PlaceAlert.LEAVE) "Leaving " else "Arrived at ") + a.placeName
            AlertReceiver.show(ctx, PhoneAlert(key = "place|" + a.key, entryId = a.entryId, title = a.title, place = "",
                kind = a.kind, atMillis = now, target = "", daysBefore = 0, label = label))
        }
        store.edit().putStringSet("fired", done).apply()
    }
}

/** Play services calls this when the phone enters or leaves a saved place. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            Log.w(Location.TAG, "geofence error ${event.errorCode}")
            return
        }
        val whenType = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> PlaceAlert.ARRIVE
            Geofence.GEOFENCE_TRANSITION_EXIT -> PlaceAlert.LEAVE
            else -> return
        }
        val m = GeofenceManager(context)
        for (g in event.triggeringGeofences ?: emptyList()) m.onTransition(g.requestId, whenType)
    }

    companion object {
        const val ACTION = "io.github.cstone1983.homebrain.GEOFENCE"
    }
}
