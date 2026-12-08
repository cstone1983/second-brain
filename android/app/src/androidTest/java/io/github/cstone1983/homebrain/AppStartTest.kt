package io.github.cstone1983.homebrain

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The app starts on a fresh install, and the phone's keystore encrypts the sign-in state. */
@RunWith(AndroidJUnit4::class)
class AppStartTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun firstStartShowsSetup() {
        rule.onNodeWithText("Set up Home Brain").assertExists()
        rule.onNodeWithText("On your network").assertExists()
        rule.onNodeWithText("Home Brain address").assertExists()
        rule.onNodeWithText("Enter the server and sign-in details yourself").assertExists()
    }

    @Test
    fun keystoreRoundTrip() {
        val blob = SecureStore.encrypt("refresh-token-123")
        assertEquals("refresh-token-123", SecureStore.decrypt(blob))
        assertNull(SecureStore.decrypt("garbage"))
    }
}
