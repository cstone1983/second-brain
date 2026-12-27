package io.github.cstone1983.homebrain

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.cstone1983.homebrain.ui.AddIdeaDialog
import io.github.cstone1983.homebrain.ui.AppIdeasList
import io.github.cstone1983.homebrain.ui.HomeBrainTheme
import io.github.cstone1983.homebrain.ui.SpacesList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** What the App ideas section shows for made-up ideas. Pictures go in the CI report. */
@RunWith(AndroidJUnit4::class)
class AppIdeasScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val vm by lazy {
        AppViewModel(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application)
    }

    private fun idea(id: String, title: String, body: String, status: String, vararg tags: String) =
        JSONObject().put("id", id).put("title", title).put("body", body).put("status", status).put("type", "note")
            .put("area", AppIdeas.AREA).put("tags", JSONArray(tags.toList()))

    private val ideas = Loaded(data = JSONObject().put("items", JSONArray(listOf(
        idea("1", "Scan a cookbook page", "Read the text and split out the steps.", "open", "app:recipe-box"),
        idea("2", "Show the outdoor temperature", "", "open", "app-idea", "app:hvac-demo"),
        idea("3", "Shopping list from a recipe", "Skip what's already in the cupboard.", "open", "app:recipe-box"),
        idea("4", "An app for borrowed tools", "", "open"),
        idea("5", "Dark colours", "", "done", "app:recipe-box"),
    ))))

    private fun SemanticsNodeInteraction.save(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val bmp = captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun showIdeas(look: String) = rule.setContent {
        HomeBrainTheme(look) { Surface(color = MaterialTheme.colorScheme.background) { AppIdeasList(vm, ideas, onRefresh = {}) } }
    }

    @Test
    fun ideasAreGroupedUnderTheirApp() {
        showIdeas("sunrise")
        // once as the group's name, once under the finished idea
        assertEquals(2, rule.onAllNodesWithText("Recipe Box").fetchSemanticsNodes().size)
        for (t in listOf("HVAC Demo", AppIdeas.NO_APP, "Finished", "Scan a cookbook page", "An app for borrowed tools"))
            rule.onNodeWithText(t).assertExists()
        assertEquals(4, rule.onAllNodesWithContentDescription("Mark done").fetchSemanticsNodes().size)
        rule.onRoot().save("app-ideas-sunrise")
        rule.onNodeWithText("Scan a cookbook page").performClick()
        assertEquals(Screen.Item("entries", "1"), vm.stack.last())
    }

    @Test
    fun ideasInTheDarkLook() {
        showIdeas("lagoon")
        rule.onNodeWithText("HVAC Demo").assertExists()
        rule.onRoot().save("app-ideas-lagoon")
    }

    @Test
    fun browseHasItsOwnCardForAppIdeas() {
        val spaces = Loaded(data = JSONObject().put("areas", JSONArray(listOf(
            JSONObject().put("area", AppIdeas.AREA).put("entries", 5).put("open", 4),
            JSONObject().put("area", "house").put("entries", 9).put("open", 2),
        ))))
        rule.setContent {
            HomeBrainTheme("sunrise") { Surface(color = MaterialTheme.colorScheme.background) { SpacesList(vm, spaces) } }
        }
        rule.onNodeWithText("App ideas").assertExists() // once: not also among the areas
        rule.onNodeWithText("4 ideas, grouped by app").assertExists()
        rule.onNodeWithText("House").assertExists()
        rule.onRoot().save("browse")
        rule.onNodeWithText("App ideas").performClick()
        assertEquals(Screen.AppIdeas, vm.stack.last())
    }

    @Test
    fun addingAnIdeaPicksItsApp() {
        val saved = ArrayList<Pair<String, String>>()
        var closed = 0
        rule.setContent {
            HomeBrainTheme("sunrise") {
                AddIdeaDialog(listOf("hvac-demo", "recipe-box"), onClose = { closed++ }) { text, slug, onResult ->
                    saved.add(text to slug)
                    onResult(if (saved.size == 1) "No connection" else "")
                }
            }
        }
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("What's the idea?").performTextInput("Timer for each step")
        rule.onNodeWithText("Recipe Box").performClick()
        rule.onNode(isDialog()).save("add-idea")
        // a failed save keeps the dialog and what was typed
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("No connection").assertExists()
        rule.onNodeWithText("Timer for each step").assertExists()
        assertEquals(0, closed)
        // a new app needs a name
        rule.onNodeWithText("New app").performClick()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("App name").performTextInput("Garden Timer")
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle {
            assertEquals(listOf("Timer for each step" to "recipe-box", "Timer for each step" to "garden-timer"), saved)
            assertEquals(1, closed)
        }
    }
}
