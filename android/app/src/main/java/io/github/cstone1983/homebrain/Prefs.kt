package io.github.cstone1983.homebrain

import android.content.Context

/** Plain settings. The sign-in state is kept separately, encrypted (see [SecureStore]). */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("homebrain", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = p.getString("server_url", "") ?: ""
        set(v) = p.edit().putString("server_url", cleanUrl(v)).apply()

    var issuer: String
        get() = p.getString("issuer", "") ?: ""
        set(v) = p.edit().putString("issuer", v.trim()).apply()

    var clientId: String
        get() = p.getString("client_id", "") ?: ""
        set(v) = p.edit().putString("client_id", v.trim()).apply()

    /** Home layout: today, timeline or spaces. */
    var layout: String
        get() = p.getString("layout", LAYOUT_TODAY) ?: LAYOUT_TODAY
        set(v) = p.edit().putString("layout", if (v in LAYOUTS) v else LAYOUT_TODAY).apply()

    /** Look: follow (Sunrise by day, Lagoon in dark mode), sunrise or lagoon. */
    var look: String
        get() = p.getString("look", LOOK_FOLLOW) ?: LOOK_FOLLOW
        set(v) = p.edit().putString("look", if (v in LOOKS) v else LOOK_FOLLOW).apply()

    var askedNotifications: Boolean
        get() = p.getBoolean("asked_notifications", false)
        set(v) = p.edit().putBoolean("asked_notifications", v).apply()

    var authBlob: String?
        get() = p.getString("auth", null)
        // commit, not apply: Authentik retires the old refresh token the moment it hands out a new
        // one, so the new one must be on disk before the process can be stopped (update, cleanup).
        set(v) {
            p.edit().apply { if (v == null) remove("auth") else putString("auth", v) }.commit()
        }

    val configured: Boolean
        get() = serverUrl.startsWith("https://") && issuer.startsWith("https://") && clientId.isNotBlank()

    companion object {
        const val LAYOUT_TODAY = "today"
        const val LAYOUT_TIMELINE = "timeline"
        const val LAYOUT_SPACES = "spaces"
        val LAYOUTS = listOf(LAYOUT_TODAY, LAYOUT_TIMELINE, LAYOUT_SPACES)
        const val LOOK_FOLLOW = "follow"
        const val LOOK_SUNRISE = "sunrise"
        const val LOOK_LAGOON = "lagoon"
        val LOOKS = listOf(LOOK_FOLLOW, LOOK_SUNRISE, LOOK_LAGOON)

        fun cleanUrl(v: String): String = v.trim().trimEnd('/')
    }
}
