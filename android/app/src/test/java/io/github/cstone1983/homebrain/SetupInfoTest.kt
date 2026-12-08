package io.github.cstone1983.homebrain

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class SetupInfoTest {
    @Test
    fun addressesAreCleanedUp() {
        assertEquals("https://brain.example.com", SetupInfo.normalise("brain.example.com"))
        assertEquals("https://brain.example.com", SetupInfo.normalise("  https://brain.example.com/ "))
        assertEquals("https://brain.example.com/hb", SetupInfo.normalise("HTTPS://brain.example.com/hb/"))
    }

    @Test
    fun plainHttpAndBlanksAreRefused() {
        for (bad in listOf("http://brain.example.com", "", "   ")) {
            try {
                SetupInfo.normalise(bad)
                fail("expected $bad to be refused")
            } catch (e: IOException) {
                // shown to the user as is
            }
        }
    }

    @Test
    fun foundServerShowsHosts() {
        val f = FoundServer("Home Brain", "https://brain.example.com", "https://auth.example.com/application/o/homebrain/", "app")
        assertEquals("brain.example.com", f.host)
        assertEquals("auth.example.com", f.issuerHost)
    }
}
