package io.github.cstone1983.homebrain

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException

enum class Tab { HOME, BROWSE, SEARCH }

/** Screens pushed on top of a tab. [kind] is the API collection: entries, people, assets, attachments. */
sealed class Screen {
    data class Item(val kind: String, val id: String) : Screen()
    data class Filtered(val title: String, val query: Map<String, String>) : Screen()
    data class Photo(val attachmentId: String, val title: String) : Screen()
    data object Settings : Screen()
}

/** What a share from another app put in front of the capture box. */
data class Shared(val text: String, val uri: Uri?, val mime: String)

/** A screen's data: what loaded, whether it came from the phone's copy, and any error. */
data class Loaded(val data: JSONObject? = null, val offlineSince: Long = 0, val error: String = "", val loading: Boolean = false)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val auth = AuthManager(app, prefs)
    val api = Api(prefs, auth)
    private val outbox = Outbox(File(app.filesDir, "outbox"))
    private val cache = Cache(File(app.filesDir, "cache"))
    private val flushLock = Mutex()

    var configured by mutableStateOf(prefs.configured)
        private set
    var signedIn by mutableStateOf(auth.signedIn)
        private set
    var layout by mutableStateOf(prefs.layout)
        private set
    var tab by mutableStateOf(Tab.HOME)
    val stack = mutableStateListOf<Screen>()

    var home by mutableStateOf(Loaded())
        private set
    var timeline by mutableStateOf(Loaded())
        private set
    var spaces by mutableStateOf(Loaded())
        private set
    var searchQuery by mutableStateOf("")
    var searchResult by mutableStateOf(Loaded())
        private set
    var waiting by mutableStateOf(outbox.size)
        private set
    var shared by mutableStateOf<Shared?>(null)
    var me by mutableStateOf("")
        private set

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    val images = object : LruCache<String, ImageBitmap>(48) {}

    fun say(text: String) {
        messageChannel.trySend(text)
    }

    // --- navigation -----------------------------------------------------------------------------

    fun open(screen: Screen) {
        stack.add(screen)
    }

    fun back(): Boolean {
        if (stack.isEmpty()) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    fun selectTab(t: Tab) {
        stack.clear()
        tab = t
        when (t) {
            Tab.HOME -> refreshHome()
            Tab.BROWSE -> refreshSpaces()
            Tab.SEARCH -> Unit
        }
    }

    // --- settings and sign-in ---------------------------------------------------------------------

    fun saveSettings(server: String, issuer: String, clientId: String) {
        val changedServer = Prefs.cleanUrl(server) != prefs.serverUrl || issuer.trim() != prefs.issuer || clientId.trim() != prefs.clientId
        prefs.serverUrl = server
        prefs.issuer = issuer
        prefs.clientId = clientId
        configured = prefs.configured
        if (changedServer && auth.signedIn) signOut()
    }

    fun chooseLayout(v: String) {
        prefs.layout = v
        layout = prefs.layout
        refreshHome()
    }

    suspend fun signInIntent(): Intent = auth.signInIntent()

    fun finishSignIn(data: Intent?) = viewModelScope.launch {
        try {
            auth.finishSignIn(data)
            signedIn = auth.signedIn
            onResume()
        } catch (e: Exception) {
            say(e.message ?: "Sign-in didn't finish")
        }
    }

    fun signOut() {
        auth.signOut()
        cache.clear()
        images.evictAll()
        signedIn = false
        home = Loaded()
        timeline = Loaded()
        spaces = Loaded()
        searchResult = Loaded()
        stack.clear()
    }

    suspend fun checkServer(): String = try {
        val h = api.health()
        val problems = h.optJSONArray("problems").strings()
        when {
            h.optBoolean("ok") -> "Server is up (version ${h.s("version")}, photo reading ${h.s("photo_reading").ifEmpty { "off" }})"
            problems.isNotEmpty() -> "Server answered but isn't ready: " + problems.joinToString("; ")
            else -> "Server answered but isn't ready"
        }
    } catch (e: Exception) {
        "Couldn't reach the server: " + (e.message ?: "no answer")
    }

    // --- loading ----------------------------------------------------------------------------------

    fun onResume() {
        if (!configured || !signedIn) return
        viewModelScope.launch {
            flush()
            refreshHome()
            if (me.isEmpty()) try {
                me = api.get("/me").s("username")
            } catch (e: Exception) {
                // only shown in Settings
            }
        }
    }

    /** Runs [block]; on a dropped connection falls back to the cached copy named [cacheName]. */
    private suspend fun load(cacheName: String, current: Loaded, set: (Loaded) -> Unit, block: suspend () -> JSONObject) {
        set(current.copy(loading = true, error = ""))
        try {
            val data = block()
            cache.put(cacheName, data)
            set(Loaded(data = data))
        } catch (e: SignInRequired) {
            signedIn = false
            set(current.copy(loading = false))
        } catch (e: ApiException) {
            set(current.copy(loading = false, error = e.message ?: "Error"))
        } catch (e: Exception) {
            val cached = cache.get(cacheName)
            if (cached != null) set(Loaded(data = cached.first, offlineSince = cached.second))
            else set(current.copy(loading = false, error = "Can't reach Home Brain: " + (e.message ?: "no connection")))
        }
    }

    fun refreshHome() {
        when (layout) {
            Prefs.LAYOUT_TIMELINE -> refreshTimeline()
            Prefs.LAYOUT_SPACES -> refreshSpaces()
            else -> viewModelScope.launch { load("home", home, { home = it }) { api.get("/home", mapOf("days" to "14")) } }
        }
    }

    fun refreshTimeline() = viewModelScope.launch {
        load("timeline", timeline, { timeline = it }) {
            api.get("/entries", mapOf("order" to "date_desc", "limit" to "300"))
        }
    }

    fun refreshSpaces() = viewModelScope.launch {
        load("spaces", spaces, { spaces = it }) { api.get("/spaces") }
    }

    fun search(q: String) {
        searchQuery = q
        if (q.isBlank()) {
            searchResult = Loaded()
            return
        }
        viewModelScope.launch {
            searchResult = searchResult.copy(loading = true, error = "")
            searchResult = try {
                Loaded(data = api.get("/search", mapOf("q" to q.trim(), "limit" to "100")))
            } catch (e: SignInRequired) {
                signedIn = false
                Loaded()
            } catch (e: Exception) {
                Loaded(error = e.message ?: "Search failed")
            }
        }
    }

    /** One-off fetch for a pushed screen. Returns null after reporting the problem. */
    suspend fun fetch(path: String, query: Map<String, String> = emptyMap()): Loaded = try {
        Loaded(data = api.get(path, query))
    } catch (e: SignInRequired) {
        signedIn = false
        Loaded(error = "Please sign in again")
    } catch (e: Exception) {
        Loaded(error = e.message ?: "Couldn't load this")
    }

    /** Runs a change and reports how it went; refreshes the home data after. */
    fun act(done: String, onOk: (JSONObject) -> Unit = {}, block: suspend () -> JSONObject) = viewModelScope.launch {
        try {
            val r = block()
            onOk(r)
            if (done.isNotEmpty()) say(done)
            refreshHome()
        } catch (e: SignInRequired) {
            signedIn = false
        } catch (e: Exception) {
            say(e.message ?: "That didn't work")
        }
    }

    fun markDone(id: String, onOk: (JSONObject) -> Unit = {}) =
        act("", { r ->
            val next = r.s("next_due")
            say(if (next.isNotEmpty()) "Done. Next one is due ${Dates.show(next)}" else "Marked done")
            onOk(r)
        }) { api.post("/entries/$id/done") }

    // --- capture ----------------------------------------------------------------------------------

    fun captureNote(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        outbox.addNote(t)
        waiting = outbox.size
        viewModelScope.launch { reportFlush(flush()) }
    }

    /** Copies a picked or shared file into the outbox, then sends it. */
    fun captureUri(uri: Uri, mime: String, caption: String, field: String = "", targetId: String = "") = viewModelScope.launch {
        val ext = when {
            mime == "application/pdf" -> ".pdf"
            mime == "image/png" -> ".png"
            mime.startsWith("image/") -> ".jpg"
            else -> ""
        }
        val ok = withContext(Dispatchers.IO) {
            try {
                val f = outbox.newFile(ext)
                getApplication<Application>().contentResolver.openInputStream(uri).use { input ->
                    if (input == null) return@withContext false
                    f.outputStream().use { input.copyTo(it) }
                }
                outbox.addFile(f, mime.ifEmpty { "application/octet-stream" }, caption.trim(), field, targetId)
                true
            } catch (e: Exception) {
                false
            }
        }
        if (!ok) {
            say("Couldn't read that file")
            return@launch
        }
        waiting = outbox.size
        reportFlush(flush())
    }

    /** A camera shot already saved to [file]; moves it into the outbox. */
    fun capturePhoto(file: File, caption: String, field: String = "", targetId: String = "") = viewModelScope.launch {
        val moved = withContext(Dispatchers.IO) {
            val dest = outbox.newFile(".jpg")
            if (file.renameTo(dest)) dest else try {
                file.copyTo(dest, overwrite = true).also { file.delete() }
            } catch (e: Exception) {
                null
            }
        }
        if (moved == null) {
            say("Couldn't keep that photo")
            return@launch
        }
        outbox.addFile(moved, "image/jpeg", caption.trim(), field, targetId)
        waiting = outbox.size
        reportFlush(flush())
    }

    fun sendNow() = viewModelScope.launch {
        val r = flush()
        reportFlush(r)
        if (r.sent == 0 && r.offline) say("Still can't reach Home Brain")
    }

    private fun reportFlush(r: FlushResult) {
        when {
            r.sent > 0 && r.left == 0 -> say(if (r.sent == 1) "Saved to Home Brain" else "Saved ${r.sent} items to Home Brain")
            r.left > 0 && r.offline -> say("Saved on the phone. It'll go to Home Brain when you're back online")
            r.failed.isNotEmpty() -> say(r.failed.first())
        }
        if (r.sent > 0) refreshHome()
    }

    data class FlushResult(val sent: Int = 0, val left: Int = 0, val offline: Boolean = false, val failed: List<String> = emptyList())

    /** Sends everything waiting. Stops at the first dropped connection; drops items the server refuses. */
    suspend fun flush(): FlushResult = flushLock.withLock {
        var sent = 0
        var offline = false
        val failed = ArrayList<String>()
        for (item in outbox.items()) {
            try {
                if (item.s("kind") == "note") {
                    api.post("/entries/capture", JSONObject().put("text", item.s("text")).put("id", item.s("id")).put("source", "app"))
                } else {
                    val f = outbox.fileOf(item)
                    if (!f.exists()) {
                        outbox.remove(item.s("id"))
                        continue
                    }
                    val fields = mutableMapOf("caption" to item.s("caption"), "source" to "app")
                    if (item.s("field") in setOf("entry_id", "asset_id", "person_id")) fields[item.s("field")] = item.s("target")
                    api.upload(f, item.s("mime"), fields)
                }
                outbox.remove(item.s("id"))
                sent++
            } catch (e: SignInRequired) {
                signedIn = false
                offline = true
                break
            } catch (e: ApiException) {
                if (e.code in 400..499 && e.code != 408 && e.code != 429) {
                    // The server will never take this one (bad input, too big): drop it and say so.
                    outbox.remove(item.s("id"))
                    failed.add("Home Brain refused a saved item: " + (e.message ?: "HTTP ${e.code}"))
                } else {
                    offline = true
                    break
                }
            } catch (e: IOException) {
                offline = true
                break
            }
        }
        waiting = outbox.size
        FlushResult(sent, waiting, offline, failed)
    }

    // --- images -----------------------------------------------------------------------------------

    suspend fun image(path: String, maxSide: Int): ImageBitmap? {
        images.get(path)?.let { return it }
        return try {
            val bytes = api.bytes(path)
            val bmp = withContext(Dispatchers.Default) { decode(bytes, maxSide) } ?: return null
            bmp.asImageBitmap().also { images.put(path, it) }
        } catch (e: Exception) {
            null
        }
    }

    /** Downloads an attachment to the cache so another app can open it. */
    suspend fun download(attachmentId: String, name: String): File? = try {
        val bytes = api.bytes("/attachments/$attachmentId/file")
        withContext(Dispatchers.IO) {
            val dir = File(getApplication<Application>().cacheDir, "open").apply { mkdirs() }
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "file" }
            File(dir, safe).apply { writeBytes(bytes) }
        }
    } catch (e: Exception) {
        say(e.message ?: "Couldn't download it")
        null
    }

    override fun onCleared() {
        auth.dispose()
    }

    companion object {
        fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}
