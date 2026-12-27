package io.github.cstone1983.homebrain

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The app's own networking code (Api, Outbox, Sender) against a real Home Brain API. CI starts
 * the API and passes its address and a signed test token as instrumentation arguments
 * (server, token); without them these tests are skipped.
 */
@RunWith(AndroidJUnit4::class)
class EndToEndTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("server") ?: ""
    private val token = args.getString("token") ?: ""
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun api() = Api({ server }) { token }

    @Before
    fun needServer() {
        assumeTrue("no test server given", server.isNotEmpty() && token.isNotEmpty())
    }

    @Test
    fun captureNotePhotoAndReadThemBack() = runBlocking {
        val api = api()
        assertTrue(api.get("/home").has("counts"))

        val outbox = Outbox(File(ctx.cacheDir, "e2e-" + System.nanoTime()))
        val note = outbox.addNote("E2E buy water softener salt")
        val photo = outbox.newFile(".jpg")
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        photo.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        outbox.addFile(photo, "image/jpeg", "E2E fridge filter label")

        val r = Sender(api, outbox).flush()
        assertEquals(2, r.sent)
        assertEquals(0, r.left)
        assertTrue(r.failed.isEmpty())

        // The note kept the phone's id, and sending it again doesn't make a second one.
        val again = api.post("/entries/capture", JSONObject().put("text", "E2E buy water softener salt").put("id", note.s("id")))
        assertEquals(note.s("id"), again.s("id"))
        val entry = api.get("/entries/${note.s("id")}").obj("item")
        assertEquals("unreviewed", entry.s("review_status"))
        assertEquals("app", entry.s("source"))

        // The photo became a capture with a thumbnail the app can download and show.
        val hit = api.get("/search", mapOf("q" to "fridge filter label")).list("items").first { it.s("kind") == "entry" }
        val att = api.get("/entries/${hit.s("id")}").list("attachments").first()
        assertEquals("image/jpeg", att.s("mime_type"))
        val thumb = api.bytes("/attachments/${att.s("id")}/thumb")
        assertNotNull(BitmapFactory.decodeByteArray(thumb, 0, thumb.size))
        assertNotNull(AppViewModel.decode(api.bytes("/attachments/${att.s("id")}/file"), 256))
    }

    @Test
    fun doneEditUndoAndBrowse() = runBlocking {
        val api = api()
        val task = api.post("/entries", JSONObject().put("title", "E2E furnace filter").put("type", "maintenance")
            .put("area", "house").put("next_due", "2026-01-01").put("recurrence", "6 months"))
        val done = api.post("/entries/${task.s("id")}/done")
        assertTrue(done.s("next_due").isNotEmpty())

        api.patch("/entries/${task.s("id")}", JSONObject().put("title", "E2E furnace filter renamed"))
        val latest = api.get("/entries/${task.s("id")}").list("history").first()
        api.post("/history/${latest.s("id")}/revert")
        assertEquals("E2E furnace filter", api.get("/entries/${task.s("id")}").obj("item").s("title"))

        val spaces = api.get("/spaces")
        assertTrue(spaces.list("areas").any { it.s("area") == "house" })
        assertTrue(api.get("/entries", mapOf("area" to "house")).list("items").any { it.s("id") == task.s("id") })

        api.post("/entries/${task.s("id")}/delete")
        try {
            api.get("/entries/${task.s("id")}")
            fail("a deleted entry should not open")
        } catch (e: ApiException) {
            assertEquals(404, e.code)
        }
    }

    @Test
    fun tasksUndoAndPlaces(): Unit = runBlocking {
        val api = api()
        val home = api.post("/places", JSONObject().put("name", "E2E Home").put("latitude", 44.0).put("longitude", -70.0).put("radius_m", 200))
        val task = api.post("/entries", JSONObject().put("title", "E2E take out the bins").put("type", "task")
            .put("alerts", org.json.JSONArray().put(JSONObject().put("kind", "notify").put("when", "arrive").put("place", home.s("id")))))
        val open = api.get("/tasks").list("open").first { it.s("id") == task.s("id") }
        assertEquals("E2E Home", open.list("place_rules").first().s("name"))

        val alerts = api.get("/alerts", mapOf("days" to "45"))
        val places = SavedPlace.listFrom(alerts.optJSONArray("places"))
        val placeAlerts = PlaceAlert.listFrom(alerts.optJSONArray("place_alerts"))
        assertTrue(places.any { it.id == home.s("id") && it.radius == 200 })
        assertTrue(placeAlerts.any { it.entryId == task.s("id") && it.whenType == PlaceAlert.ARRIVE })

        api.post("/entries/${task.s("id")}/done")
        assertTrue(api.get("/tasks").list("done").any { it.s("id") == task.s("id") })
        assertEquals("open", api.post("/entries/${task.s("id")}/undone").obj("entry").s("status"))
        api.post("/entries/${task.s("id")}/delete")
        api.post("/places/${home.s("id")}/delete")
    }

    @Test
    fun setDayAlertOnUndatedTask(): Unit = runBlocking {
        val api = api()
        val day = java.time.LocalDate.now().plusDays(2).toString()
        val task = api.post("/entries", JSONObject().put("title", "E2E undated reminder").put("type", "task")
            .put("alerts", org.json.JSONArray().put(JSONObject().put("kind", "alarm").put("on", day).put("time", "18:30"))))
        val rule = task.optJSONArray("alerts").objects().first()
        assertTrue(AlertRules.isSetDay(rule))
        val mine = PhoneAlert.listFrom(api.get("/alerts", mapOf("days" to "45")).optJSONArray("alerts"))
            .filter { it.entryId == task.s("id") }
        assertEquals(1, mine.size)
        assertTrue(mine.first().isAlarm)
        assertEquals("Reminder", mine.first().whenText)
        api.post("/entries/${task.s("id")}/delete")
    }

    @Test
    fun maintenancePlanAndWarrantyAlert(): Unit = runBlocking {
        val api = api()
        // one item of the year-round pack becomes a repeating task
        val r = api.post("/plans/year-round/add", JSONObject().put("items", org.json.JSONArray().put("yr-smoke-co")))
        assertEquals(1, r.optJSONArray("added").objects().size + r.optJSONArray("skipped").let { it?.length() ?: 0 })
        val pack = api.get("/plans").optJSONArray("packs").objects().first { it.s("key") == "year-round" }
        val item = pack.optJSONArray("items").objects().first { it.s("key") == "yr-smoke-co" }
        assertTrue(item.s("added").isNotEmpty())
        assertEquals("Every 6 months", io.github.cstone1983.homebrain.ui.repeatLabel(item.s("recurrence")))

        // an appliance whose warranty ends in 40 days gets its 30-day reminder; opening it goes to the appliance
        val end = java.time.LocalDate.now().plusDays(40).toString()
        val asset = api.post("/assets", JSONObject().put("name", "E2E dishwasher").put("brand", "Acme")
            .put("purchase_price", 499.5).put("warranty_end", end))
        val mine = PhoneAlert.listFrom(api.get("/alerts", mapOf("days" to "45")).optJSONArray("alerts"))
            .filter { it.entryId == PhoneAlert.ASSET_PREFIX + asset.s("id") }
        assertEquals(1, mine.size)
        assertTrue(mine.first().isAsset)
        assertTrue(mine.first().whenText, mine.first().whenText.startsWith("Warranty ends in 30 days"))
        api.post("/assets/${asset.s("id")}/delete")
    }

    @Test
    fun appIdeasComeBackUnderTheirApp(): Unit = runBlocking {
        val api = api()
        val slug = AppIdeas.slug("E2E Recipe Box")
        val tied = api.post("/entries", AppIdeas.newEntry("E2E scan a cookbook page\nRead the text and split out the steps", slug))
        val loose = api.post("/entries", AppIdeas.newEntry("E2E an app for borrowed tools", ""))
        assertEquals("E2E scan a cookbook page", tied.s("title"))

        val ideas = api.get("/entries", mapOf("area" to AppIdeas.AREA, "order" to "created", "limit" to "500")).list("items")
        val groups = AppIdeas.group(ideas) { it.optJSONArray("tags").strings() }
        assertEquals(listOf(tied.s("id")), groups.first { it.slug == slug }.ideas.map { it.s("id") })
        assertEquals("", groups.last().slug)
        assertTrue(groups.last().ideas.any { it.s("id") == loose.s("id") })
        assertTrue(api.get("/spaces").list("areas").any { it.s("area") == AppIdeas.AREA && it.optInt("open") >= 2 })

        // ticking an idea off works though it's a note, and it stays out of the task list
        assertTrue(io.github.cstone1983.homebrain.ui.canBeDone(tied))
        api.post("/entries/${tied.s("id")}/done")
        assertEquals("done", api.get("/entries/${tied.s("id")}").obj("item").s("status"))
        api.post("/entries/${tied.s("id")}/delete")
        api.post("/entries/${loose.s("id")}/delete")
    }

    @Test
    fun badTokenAsksForSignIn() = runBlocking {
        try {
            Api({ server }) { "not-a-token" }.get("/home")
            fail("expected SignInRequired")
        } catch (e: SignInRequired) {
            // the app sends the user back to the sign-in screen
        }
    }

    @Test
    fun noConnectionKeepsCapturesQueued() = runBlocking {
        val outbox = Outbox(File(ctx.cacheDir, "e2e-off-" + System.nanoTime()))
        outbox.addNote("kept for later")
        val r = Sender(Api({ "http://10.0.2.2:9" }) { token }, outbox).flush()
        assertTrue(r.offline)
        assertEquals(1, r.left)
    }
}
