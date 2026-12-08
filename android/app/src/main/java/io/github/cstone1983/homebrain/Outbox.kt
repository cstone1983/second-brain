package io.github.cstone1983.homebrain

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Captures made on the phone wait here until the server takes them, so a note or photo taken
 * with no signal isn't lost. Notes carry an id made on the phone, so a note sent twice lands
 * once; photos are matched by their checksum on the server.
 */
class Outbox(private val dir: File) {
    private val index = File(dir, "outbox.json")
    private val lock = Any()

    init {
        dir.mkdirs()
    }

    fun items(): List<JSONObject> = synchronized(lock) {
        try {
            if (index.exists()) JSONArray(index.readText()).objects() else emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    val size: Int get() = items().size

    fun addNote(text: String): JSONObject = add(JSONObject().put("kind", "note").put("id", UUID.randomUUID().toString()).put("text", text))

    /** [file] must already be inside this outbox's folder (see [newFile]). */
    /** [field] is entry_id, asset_id or person_id (with [targetId]); with no target the server
     *  files the file as a new capture. */
    fun addFile(file: File, mime: String, caption: String, field: String = "", targetId: String = ""): JSONObject =
        add(
            JSONObject().put("kind", "file").put("id", UUID.randomUUID().toString()).put("path", file.name)
                .put("mime", mime).put("caption", caption).put("field", field).put("target", targetId)
        )

    fun newFile(ext: String): File = File(dir, UUID.randomUUID().toString() + ext)

    fun fileOf(item: JSONObject): File = File(dir, item.s("path"))

    fun remove(id: String) = synchronized(lock) {
        val keep = items().filter { it.s("id") != id }
        val gone = items().filter { it.s("id") == id }
        write(keep)
        for (g in gone) if (g.s("kind") == "file") File(dir, g.s("path")).delete()
    }

    private fun add(item: JSONObject): JSONObject = synchronized(lock) {
        item.put("created", System.currentTimeMillis())
        write(items() + item)
        item
    }

    private fun write(list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        val tmp = File(dir, "outbox.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(index)
    }
}

/** Last good copies of the screens' data, shown when the server can't be reached. */
class Cache(private val dir: File) {
    init {
        dir.mkdirs()
    }

    fun put(name: String, value: JSONObject) {
        try {
            val tmp = File(dir, "$name.tmp")
            tmp.writeText(JSONObject().put("saved", System.currentTimeMillis()).put("data", value).toString())
            tmp.renameTo(File(dir, "$name.json"))
        } catch (e: Exception) {
            // a missing cache only costs the offline view
        }
    }

    /** The data and when it was saved (ms), or null. */
    fun get(name: String): Pair<JSONObject, Long>? = try {
        val f = File(dir, "$name.json")
        if (!f.exists()) null else JSONObject(f.readText()).let { Pair(it.obj("data"), it.optLong("saved")) }
    } catch (e: Exception) {
        null
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }
}
