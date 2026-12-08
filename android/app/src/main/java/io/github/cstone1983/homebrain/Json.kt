package io.github.cstone1983.homebrain

import org.json.JSONArray
import org.json.JSONObject

/** optString returns the text "null" for JSON nulls; this returns "" instead. */
fun JSONObject.s(key: String): String = if (!has(key) || isNull(key)) "" else optString(key, "")

fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: JSONObject()

fun JSONObject.list(key: String): List<JSONObject> = optJSONArray(key).objects()

fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    val out = ArrayList<JSONObject>(length())
    for (i in 0 until length()) optJSONObject(i)?.let { out.add(it) }
    return out
}

fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) if (!isNull(i)) out.add(optString(i))
    return out
}

/** The API's path segment for a link/search kind (entry -> entries). */
fun collectionOf(kind: String): String = when (kind) {
    "entry", "entries" -> "entries"
    "person", "people" -> "people"
    "asset", "assets" -> "assets"
    "attachment", "attachments" -> "attachments"
    else -> "entries"
}
