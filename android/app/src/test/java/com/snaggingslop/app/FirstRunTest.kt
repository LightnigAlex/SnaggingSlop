package com.snaggingslop.app

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.snaggingslop.app.ui.SnagsRoot
import com.snaggingslop.app.ui.theme.SnagsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [27], qualifiers = "w400dp-h860dp-xxhdpi")
class FirstRunTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun setupConnectsAndShowsRooms() {
        val rig = TestRig(ApplicationProvider.getApplicationContext())
        val server = TestServer.url
        compose.setContent { SnagsTheme(dynamicColor = false) { SnagsRoot(rig.repo) } }
        compose.waitForIdle()
        compose.onNodeWithText("Connect to your NAS").assertExists()
        compose.onRoot().captureRoboImage("screenshots/00-setup.png")

        // Typed without the http:// the way most people would
        compose.onNode(hasSetTextAction() and hasText("Server address")).performTextInput(server.removePrefix("http://"))
        compose.onNodeWithText("Connect").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Kitchen").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(server, rig.prefs.server.value?.url)
        compose.onNodeWithText("Rooms").assertExists() // bottom bar is showing

    }

    @Test
    fun badAddressShowsError() {
        val rig = TestRig(ApplicationProvider.getApplicationContext())
        compose.setContent { SnagsTheme(dynamicColor = false) { SnagsRoot(rig.repo) } }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText("Server address")).performTextInput("127.0.0.1:9")
        compose.onNodeWithText("Connect").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Save this address anyway").fetchSemanticsNodes().isNotEmpty() }
        compose.onRoot().captureRoboImage("screenshots/00b-setup-error.png")
        assertEquals(null, rig.prefs.server.value)
    }

    @Test
    fun phoneOnlyNeedsNoServer() {
        val rig = TestRig(ApplicationProvider.getApplicationContext())
        compose.setContent { SnagsTheme(dynamicColor = false) { SnagsRoot(rig.repo) } }
        compose.waitForIdle()
        compose.onNodeWithText("Use on this phone only").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Kitchen").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(true, rig.prefs.local.value)
        // No sync icon when there's nothing to sync with
        assertEquals(0, compose.onAllNodes(hasContentDescription("Synced")).fetchSemanticsNodes().size)
        compose.onRoot().captureRoboImage("screenshots/13-local-home.png")

        compose.onNodeWithText("Kitchen").performClick()
        compose.onNodeWithContentDescription("Add snag").performClick()
        compose.onNode(hasText("What's wrong?")).performTextInput("Hob wobbles")
        compose.onNodeWithText("Save snag").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Snag #1").fetchSemanticsNodes().isNotEmpty() }
        compose.onRoot().captureRoboImage("screenshots/14-local-detail.png")

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/15-local-settings.png")
        compose.onNodeWithText("Connect a NAS").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/16-connect-nas.png")
    }
}
