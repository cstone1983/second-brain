package io.github.cstone1983.homebrain

import org.json.JSONArray
import org.json.JSONObject

/** One app's ideas. [slug] is the part after "app:" in the tag, empty for ideas not tied to an app. */
data class IdeaGroup<T>(val slug: String, val name: String, val ideas: List<T>)

/**
 * App ideas are ordinary entries with area [AREA] and one tag "app:<slug>" naming the app
 * (e.g. app:recipe-box). The apps are whatever the tags say, so a new one needs no code change.
 */
object AppIdeas {
    const val AREA = "app_ideas"
    private const val PREFIX = "app:"
    private const val MAX_TAG = 60 // the server's limit for one tag
    const val NO_APP = "Not tied to an app yet"

    private val ACRONYMS = setOf("ai", "api", "atc", "cli", "dns", "gps", "ha", "hvac", "ip", "nas", "nfc", "os", "pc", "pdf",
        "qr", "rfid", "sms", "ssh", "tv", "ui", "usb", "vm", "vpn")

    fun isIdea(e: JSONObject): Boolean = e.s("area") == AREA

    /** An idea with no date or reminder of its own: it belongs in the App ideas section, not among the tasks. */
    fun isUndated(e: JSONObject): Boolean =
        isIdea(e) && e.s("due_on").ifEmpty { e.s("next_due") }.isEmpty() && (e.optJSONArray("alerts")?.length() ?: 0) == 0

    /** The apps named in an entry's tags. */
    fun slugs(tags: List<String>): List<String> =
        tags.map { it.trim().lowercase() }.filter { it.startsWith(PREFIX) }.map { it.removePrefix(PREFIX).trim() }
            .filter { it.isNotEmpty() }.distinct()

    /** hvac-app -> "HVAC app", ssh-sync -> "SSH Sync". */
    fun name(slug: String): String {
        val words = slug.split('-', '_', ' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return NO_APP
        return words.mapIndexed { i, w ->
            when {
                w in ACRONYMS -> w.uppercase()
                w == "app" && i > 0 -> w
                else -> w.replaceFirstChar { it.uppercase() }
            }
        }.joinToString(" ")
    }

    /** What someone types for an app's name, as the slug in its tag: "HVAC app" -> hvac-app. */
    fun slug(typed: String): String =
        typed.lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("")
            .split('-').filter { it.isNotEmpty() }.joinToString("-").take(MAX_TAG - PREFIX.length).trimEnd('-')

    /** Ideas under each app, apps by name, those with no app last. An idea tagged with two apps is under both. */
    fun <T> group(ideas: List<T>, tagsOf: (T) -> List<String>): List<IdeaGroup<T>> {
        val bySlug = LinkedHashMap<String, MutableList<T>>()
        for (idea in ideas) for (slug in slugs(tagsOf(idea)).ifEmpty { listOf("") }) bySlug.getOrPut(slug) { ArrayList() }.add(idea)
        return bySlug.map { (slug, list) -> IdeaGroup(slug, name(slug), list) }
            .sortedWith(compareBy({ it.slug.isEmpty() }, { it.name.lowercase() }))
    }

    /** The entry for an idea typed in the app: the first line is its title, and [slug] (may be empty) its app. */
    fun newEntry(text: String, slug: String): JSONObject {
        val t = text.trim()
        val first = t.lineSequence().first().trim()
        val tags = JSONArray()
        if (slug.isNotEmpty()) tags.put(PREFIX + slug)
        return JSONObject().put("title", first.take(200)).put("body", if (t != first || first.length > 200) t else "")
            .put("type", "note").put("area", AREA).put("tags", tags)
    }
}
