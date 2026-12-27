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

enum class Tab { HOME, TASKS, BROWSE, SEARCH }

/** Screens pushed on top of a tab. [kind] is the API collection: entries, people, assets, attachments. */
sealed class Screen {
    data class Item(val kind: String, val id: String) : Screen()
    data class Filtered(val title: String, val query: Map<String, String>) : Screen()
    data class Photo(val attachmentId: String, val title: String) : Screen()
    data object Settings : Screen()
    /** Every app idea, grouped under its app. */
    data object AppIdeas : Screen()
    data object Setup : Screen()
    data object Places : Screen()
    /** Adding ([id] empty) or changing a saved place. */
    data class PlaceEdit(val id: String) : Screen()
    /** Ready-made maintenance checklists (spring, fall, year-round). */
    data object Plans : Screen()
    /** Adding ([id] empty) or changing an appliance record. */
    data class AssetEdit(val id: String) : Screen()
}

/** A snackbar line, with an optional button (e.g. Undo). */
data class Msg(val text: String, val action: String = "", val onAction: () -> Unit = {})

/** What a share from another app put in front of the capture box. */
data class Shared(val text: String, val uri: Uri?, val mime: String)

/** A screen's data: what loaded, whether it came from the phone's copy, and any error. */
data class Loaded(val data: JSONObject? = null, val offlineSince: Long = 0, val error: String = "", val loading: Boolean = false)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val auth = AuthManager(app, prefs)
    val api = Api({ prefs.serverUrl }) { force -> auth.token(force) }
    private val outbox = Outbox(File(app.filesDir, "outbox"))
    private val sender = Sender(api, outbox)
    private val cache = Cache(File(app.filesDir, "cache"))
    private val flushLock = Mutex()
    val alerts = AlertScheduler(app)

    var configured by mutableStateOf(prefs.configured)
        private set
    var signedIn by mutableStateOf(auth.signedIn)
        private set
    var layout by mutableStateOf(prefs.layout)
        private set
    var look by mutableStateOf(prefs.look)
        private set
    var tab by mutableStateOf(Tab.HOME)
    val stack = mutableStateListOf<Screen>()

    var home by mutableStateOf(Loaded())
        private set
    var timeline by mutableStateOf(Loaded())
        private set
    var spaces by mutableStateOf(Loaded())
        private set
    var tasks by mutableStateOf(Loaded())
        private set
    var places by mutableStateOf(Loaded())
        private set
    var ideas by mutableStateOf(Loaded())
        private set
    /** The place reminders set on this phone (from the last alert refresh), for the home screen. */
    var placeAlerts by mutableStateOf<List<PlaceAlert>>(emptyList())
        private set
    var watchingPlaces by mutableStateOf(0)
        private set
    var searchQuery by mutableStateOf("")
    var searchResult by mutableStateOf(Loaded())
        private set
    var waiting by mutableStateOf(outbox.size)
        private set
    var shared by mutableStateOf<Shared?>(null)
    var me by mutableStateOf("")
        private set

    private val messageChannel = Channel<Msg>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    val images = object : LruCache<String, ImageBitmap>(48) {}

    init {
        readPlaceAlerts()
    }

    fun say(text: String) {
        messageChannel.trySend(Msg(text))
    }

    fun say(text: String, action: String, onAction: () -> Unit) {
        messageChannel.trySend(Msg(text, action, onAction))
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
            Tab.TASKS -> refreshTasks()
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

    // --- finding a server ---------------------------------------------------------------------------

    private val finder = NetworkFinder(app)
    var finding by mutableStateOf(false)
        private set
    var findNote by mutableStateOf("")
        private set
    var foundServers by mutableStateOf<List<FoundServer>>(emptyList())
        private set
    /** A server offered by a set-up link or QR code, waiting for the user's yes. */
    var offer by mutableStateOf<FoundServer?>(null)
    private var searchedOnce = false

    /** Looks for Home Brain servers announcing themselves on this network, then checks each with
     *  its own /discovery. [auto] runs only once, when the set-up screen first opens. */
    fun findOnNetwork(auto: Boolean = false) {
        if (finding || (auto && searchedOnce)) return
        searchedOnce = true
        finding = true
        findNote = ""
        viewModelScope.launch {
            try {
                val servers = mutableListOf<FoundServer>()
                val errors = mutableListOf<String>()
                for (url in finder.find()) {
                    try {
                        servers.add(SetupInfo.fetch(url))
                    } catch (e: Exception) {
                        errors.add(e.message ?: "A server answered but couldn't be checked")
                    }
                }
                foundServers = servers.distinctBy { it.serverUrl }
                findNote = when {
                    servers.isNotEmpty() -> ""
                    errors.isNotEmpty() -> errors.first()
                    else -> "No Home Brain server answered on this network. Check the phone is on your home Wi-Fi, or use its address or QR code below."
                }
            } catch (e: Exception) {
                findNote = e.message ?: "Couldn't search the network"
            } finally {
                finding = false
            }
        }
    }

    /** Looks a server up by the address the user typed. */
    fun lookUp(address: String) {
        if (finding) return
        finding = true
        findNote = ""
        viewModelScope.launch {
            try {
                foundServers = listOf(SetupInfo.fetch(address))
            } catch (e: Exception) {
                findNote = e.message ?: "Couldn't look that address up"
            } finally {
                finding = false
            }
        }
    }

    /** homebrain://setup?server=... from a QR code or link: read that server's details and ask. */
    fun openSetupLink(server: String) = viewModelScope.launch {
        try {
            offer = SetupInfo.fetch(server)
        } catch (e: Exception) {
            say(e.message ?: "Couldn't read that set-up link")
        }
    }

    fun useServer(f: FoundServer) {
        saveSettings(f.serverUrl, f.issuer, f.clientId)
        offer = null
        foundServers = emptyList()
        findNote = ""
        if (stack.lastOrNull() == Screen.Setup) back()
        say("Set up with ${f.host}")
    }

    fun chooseLook(v: String) {
        prefs.look = v
        look = prefs.look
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
        alerts.clear()
        GeofenceManager(getApplication()).clear()
        AlertWorker.cancel(getApplication())
        auth.signOut()
        cache.clear()
        images.evictAll()
        signedIn = false
        home = Loaded()
        timeline = Loaded()
        spaces = Loaded()
        tasks = Loaded()
        places = Loaded()
        ideas = Loaded()
        placeAlerts = emptyList()
        watchingPlaces = 0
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
        AlertWorker.schedule(getApplication())
        viewModelScope.launch {
            flush()
            refreshHome()
            syncAlerts()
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

    fun refreshTasks() = viewModelScope.launch {
        load("tasks", tasks, { tasks = it }) { api.get("/tasks") }
    }

    fun refreshPlaces() = viewModelScope.launch {
        load("places", places, { places = it }) { api.get("/places", mapOf("limit" to "500")) }
    }

    fun refreshIdeas() = viewModelScope.launch {
        load("ideas", ideas, { ideas = it }) {
            api.get("/entries", mapOf("area" to AppIdeas.AREA, "order" to "created", "limit" to "500"))
        }
    }

    /** Whatever lists are on show, after a change. */
    private fun refreshAfterChange() {
        refreshHome()
        if (tab == Tab.TASKS || tasks.data != null) refreshTasks()
        if (ideas.data != null) refreshIdeas()
        if (tab == Tab.BROWSE) refreshSpaces()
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
            refreshAfterChange()
            syncAlerts()
        } catch (e: SignInRequired) {
            signedIn = false
        } catch (e: Exception) {
            say(e.message ?: "That didn't work")
        }
    }

    fun markDone(id: String, onOk: (JSONObject) -> Unit = {}) =
        act("", { r ->
            val next = r.s("next_due")
            say(if (next.isNotEmpty()) "Done. Next one is due ${Dates.show(next)}" else "Marked done", "Undo") { undone(id, onOk) }
            onOk(r)
        }) { api.post("/entries/$id/done") }

    /** Takes back a mark done: reopens it, or for a recurring item removes the newest occurrence. */
    fun undone(id: String, onOk: (JSONObject) -> Unit = {}) = act("Put back", onOk) { api.post("/entries/$id/undone") }

    /** Quick add from the Tasks tab: a task with a title, maybe a due date (yyyy-mm-dd) and maybe how often
     *  it repeats ("3 months"), counted from when it's ticked done. */
    fun addTask(title: String, due: String, repeat: String = "", onOk: () -> Unit = {}) {
        val t = title.trim()
        if (t.isEmpty()) return
        act(if (repeat.isNotEmpty()) "Added. It repeats every $repeat" else "Added", { onOk() }) {
            val body = JSONObject().put("title", t).put("type", if (repeat.isNotEmpty()) "maintenance" else "task")
            if (due.isNotEmpty()) body.put("next_due", due)
            if (repeat.isNotEmpty()) body.put("recurrence", repeat)
            api.post("/entries", body)
        }
    }

    /** Adds an app idea. [onResult] gets "" when it's saved, or what went wrong (the text stays in the dialog). */
    fun addIdea(text: String, slug: String, onResult: (String) -> Unit) = viewModelScope.launch {
        try {
            api.post("/entries", AppIdeas.newEntry(text, slug))
            onResult("")
            say("Added to " + if (slug.isEmpty()) "App ideas" else AppIdeas.name(slug))
            if (ideas.data == null) refreshIdeas()
            refreshAfterChange()
        } catch (e: SignInRequired) {
            signedIn = false
            onResult("Please sign in again")
        } catch (e: ApiException) {
            onResult(e.message ?: "Couldn't save it")
        } catch (e: Exception) {
            onResult("Can't reach Home Brain, so it isn't saved yet. Try again when you're back online.")
        }
    }

    // --- maintenance plans ------------------------------------------------------------------------

    /** Adds the picked items of a ready-made pack as repeating tasks. [onDone] says whether it worked. */
    fun addPlan(pack: String, items: List<String>, onDone: (Boolean) -> Unit = {}) = viewModelScope.launch {
        try {
            val r = api.post("/plans/$pack/add", JSONObject().put("items", org.json.JSONArray(items)))
            val n = r.optJSONArray("added")?.length() ?: 0
            say(if (n == 1) "Added 1 repeating task" else "Added $n repeating tasks")
            refreshAfterChange()
            syncAlerts()
            onDone(true)
        } catch (e: SignInRequired) {
            signedIn = false
            onDone(false)
        } catch (e: Exception) {
            say(e.message ?: "Couldn't add those")
            onDone(false)
        }
    }

    // --- appliances -------------------------------------------------------------------------------

    /** Adds ([id] empty) or changes an appliance record; [onOk] gets its id. [onDone] runs either way. */
    fun saveAsset(id: String, body: JSONObject, onDone: () -> Unit = {}, onOk: (String) -> Unit) = viewModelScope.launch {
        try {
            val r = if (id.isEmpty()) api.post("/assets", body) else if (body.length() > 0) api.patch("/assets/$id", body) else JSONObject()
            say("Saved")
            onDone()
            onOk(r.s("id").ifEmpty { id })
            refreshSpaces()
            syncAlerts()
        } catch (e: SignInRequired) {
            signedIn = false
            onDone()
        } catch (e: Exception) {
            say(e.message ?: "Couldn't save it")
            onDone()
        }
    }

    // --- places -----------------------------------------------------------------------------------

    /** Adds ([id] empty) or changes a saved place, then refreshes the geofences. */
    fun savePlace(id: String, name: String, address: String, lat: Double, lon: Double, radius: Int, onOk: () -> Unit) =
        viewModelScope.launch {
            try {
                val body = JSONObject().put("name", name.trim()).put("address", address.trim())
                    .put("latitude", lat).put("longitude", lon).put("radius_m", radius)
                if (id.isEmpty()) api.post("/places", body) else api.patch("/places/$id", body)
                say("Place saved")
                refreshPlaces()
                syncAlerts()
                onOk()
            } catch (e: SignInRequired) {
                signedIn = false
            } catch (e: Exception) {
                say(e.message ?: "Couldn't save the place")
            }
        }

    fun deletePlace(id: String, onOk: () -> Unit) = viewModelScope.launch {
        try {
            api.post("/places/$id/delete")
            say("Place removed", "Undo") {
                viewModelScope.launch {
                    try {
                        api.post("/places/$id/restore")
                        refreshPlaces()
                        syncAlerts()
                    } catch (e: Exception) {
                        say(e.message ?: "Couldn't put it back")
                    }
                }
            }
            refreshPlaces()
            syncAlerts()
            onOk()
        } catch (e: SignInRequired) {
            signedIn = false
        } catch (e: Exception) {
            say(e.message ?: "Couldn't remove the place")
        }
    }

    // --- alerts -----------------------------------------------------------------------------------

    /** Counts the alerts set on the phone, for Settings. */
    var alertCount by mutableStateOf(alerts.scheduled.size)
        private set

    /** Fetches the alert list and sets it on the phone. [report] says how it went. */
    fun syncAlerts(report: Boolean = false) = viewModelScope.launch {
        try {
            val n = refreshAlerts(getApplication(), api)
            alertCount = n
            readPlaceAlerts()
            if (report) say(if (n == 1) "1 alert set for the next 45 days" else "$n alerts set for the next 45 days")
        } catch (e: SignInRequired) {
            signedIn = false
        } catch (e: Exception) {
            if (report) say("Couldn't get the alerts: " + (e.message ?: "no connection") + ". The ones already set still ring.")
        }
    }

    /** The phone's stored place reminders (they still work offline). */
    fun readPlaceAlerts() {
        val g = GeofenceManager(getApplication())
        placeAlerts = g.alerts
        watchingPlaces = g.watching
    }

    /** Sets the geofences again, e.g. once location is allowed all the time. */
    fun rewatchPlaces() {
        GeofenceManager(getApplication()).register()
        viewModelScope.launch {
            kotlinx.coroutines.delay(1500)
            readPlaceAlerts()
        }
    }

    /** Rings a test alarm (or notification) [seconds] from now, so the sound and lock screen can be checked. */
    fun testAlert(kind: String, seconds: Int = 10) {
        val a = PhoneAlert(
            key = "test|$kind|" + System.currentTimeMillis(), entryId = TEST_ENTRY,
            title = if (kind == PhoneAlert.KIND_ALARM) "Test alarm" else "Test notification",
            place = "", kind = kind, atMillis = System.currentTimeMillis() + seconds * 1000L, target = "", daysBefore = 0,
        )
        alerts.set(a)
        say("It goes off in $seconds seconds")
    }

    /** From a notification: shows that item. A warranty reminder's id is "asset:<id>" and opens the appliance. */
    fun openEntry(id: String) {
        if (id.isEmpty() || id == TEST_ENTRY) return
        stack.clear()
        tab = Tab.HOME
        if (id.startsWith(PhoneAlert.ASSET_PREFIX)) open(Screen.Item("assets", id.removePrefix(PhoneAlert.ASSET_PREFIX)))
        else open(Screen.Item("entries", id))
    }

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

    /** Sends everything waiting (see [Sender]). */
    suspend fun flush(): FlushResult = flushLock.withLock {
        val r = sender.flush()
        if (r.signInNeeded) signedIn = false
        waiting = outbox.size
        r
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
        const val TEST_ENTRY = "test"

        fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}
