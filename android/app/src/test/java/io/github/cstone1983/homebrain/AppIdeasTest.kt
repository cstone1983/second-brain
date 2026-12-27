package io.github.cstone1983.homebrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIdeasTest {
    @Test
    fun namesReadWell() {
        assertEquals("HVAC app", AppIdeas.name("hvac-app"))
        assertEquals("SSH Sync", AppIdeas.name("ssh-sync"))
        assertEquals("Autopilot", AppIdeas.name("autopilot"))
        assertEquals("Recipe Box", AppIdeas.name("recipe_box"))
        assertEquals("App Store", AppIdeas.name("app-store"))
        assertEquals(AppIdeas.NO_APP, AppIdeas.name(""))
    }

    @Test
    fun typedNamesBecomeTags() {
        assertEquals("hvac-app", AppIdeas.slug("HVAC app"))
        assertEquals("recipe-box", AppIdeas.slug("  Recipe / Box! "))
        assertEquals("", AppIdeas.slug(" - "))
        assertTrue("app:".length + AppIdeas.slug("word ".repeat(30)).length <= 60)
        // a name shown to the user types back to the same tag
        for (s in listOf("hvac-app", "ssh-sync", "autopilot")) assertEquals(s, AppIdeas.slug(AppIdeas.name(s)))
    }

    @Test
    fun onlyAppTagsCount() {
        assertEquals(listOf("hvac-app"), AppIdeas.slugs(listOf("app-idea", "heating", "App:HVAC-app", "app:", "app:hvac-app")))
        assertEquals(emptyList<String>(), AppIdeas.slugs(listOf("app-idea")))
    }

    @Test
    fun groupsByAppWithLooseIdeasLast() {
        val tags = mapOf(
            "loose" to listOf("app-idea"),
            "b1" to listOf("app:ssh-sync"),
            "a1" to listOf("app:autopilot"),
            "b2" to listOf("x", "app:ssh-sync"),
            "both" to listOf("app:autopilot", "app:zoo"),
        )
        val groups = AppIdeas.group(tags.keys.toList()) { tags.getValue(it) }
        assertEquals(listOf("Autopilot", "SSH Sync", "Zoo", AppIdeas.NO_APP), groups.map { it.name })
        assertEquals(listOf(listOf("a1", "both"), listOf("b1", "b2"), listOf("both"), listOf("loose")), groups.map { it.ideas })
        assertTrue(AppIdeas.group(emptyList<String>()) { emptyList() }.isEmpty())
    }
}
