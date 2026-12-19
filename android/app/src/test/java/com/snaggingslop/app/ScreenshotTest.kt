package com.snaggingslop.app

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.ui.SnagsRoot
import com.snaggingslop.app.ui.theme.SnagsTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the real app (real database, synced from a real server) on the JVM
 * and saves screenshots to android/screenshots/. Run with:
 *   SNAGS_SERVER=http://127.0.0.1:3000 ./gradlew recordRoborazziDebug --tests '*ScreenshotTest*'
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// API 27: Robolectric lacks ImageDecoder, which Coil uses on 28+ (see ImageLoadTest).
@Config(sdk = [27], qualifiers = "w400dp-h860dp-xxhdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()
    private lateinit var rig: TestRig

    @Before
    fun setUp() {
        rig = TestRig(ApplicationProvider.getApplicationContext())
        rig.online()
        runBlocking { check(rig.repo.sync()) { "sync failed: ${rig.repo.syncState.value}" } }
    }

    private fun settle() {
        compose.waitForIdle()
        Thread.sleep(1500) // let photos load from the server
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        settle()
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    private fun show() {
        compose.setContent { SnagsTheme(dynamicColor = false) { SnagsRoot(rig.repo) } }
    }

    @Test
    fun walkThrough() {
        show()
        shot("01-home")

        compose.onNodeWithText("Kitchen").performClick()
        shot("02-room-list")

        compose.onNodeWithText("Chipped worktop near hob").performClick()
        shot("03-snag-detail")

        compose.onNodeWithContentDescription("Edit").performClick()
        shot("04-edit")
        compose.onNodeWithContentDescription("Cancel").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithText("All snags").performClick()
        shot("05-all-snags")

        compose.onNodeWithContentDescription("Add snag").performClick()
        compose.onNode(hasText("What's wrong?")).performTextInput("Scratch on window sill")
        shot("06-new-snag")
        compose.onNodeWithContentDescription("Cancel").performClick()

        compose.onNodeWithText("Export").performClick()
        shot("07-export")

        compose.onNodeWithText("Settings").performClick()
        shot("08-settings")
    }

    @Test
    fun offline() {
        // A snag logged with no connection, waiting to upload
        rig.offline()
        runBlocking {
            val kitchen = rig.dao.roomsNow().first { it.name == "Kitchen" }.id
            rig.repo.createSnag(
                com.snaggingslop.app.data.SnagForm(kitchen, "Tap drips when off", location = "Island sink", priority = "medium"),
                listOf(rig.photo("TAP", 1600, 1200, rotate = false)),
                com.snaggingslop.app.data.PhotoKind.BEFORE,
            )
            rig.repo.sync()
        }
        show()
        shot("09-home-offline")
        compose.onNodeWithText("Kitchen").performClick()
        shot("10-room-offline")
    }

    @Test
    @Config(qualifiers = "+night")
    fun dark() {
        show()
        shot("11-home-dark")
        compose.onNodeWithText("Kitchen").performClick()
        compose.onNodeWithText("Chipped worktop near hob").performClick()
        shot("12-detail-dark")
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [27], qualifiers = "w400dp-h860dp-xxhdpi")
class CreateSnagUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun logSnagThroughTheForm() {
        val rig = TestRig(ApplicationProvider.getApplicationContext())
        rig.online()
        runBlocking { check(rig.repo.sync()) }
        compose.setContent { SnagsTheme(dynamicColor = false) { SnagsRoot(rig.repo) } }
        compose.waitForIdle()

        compose.onNodeWithText("Kitchen").performClick()
        compose.onNodeWithContentDescription("Add snag").performClick()
        val title = "Form test " + System.nanoTime()
        compose.onNode(hasText("What's wrong?")).performTextInput(title)
        compose.onNodeWithText("High").performClick()
        compose.onNodeWithText("Save snag").performScrollTo().performClick()

        // Lands on the new snag's page, and it reaches the server with the room preselected
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Save snag").fetchSemanticsNodes().isEmpty() }
        } catch (e: Throwable) {
            compose.onRoot().captureRoboImage("screenshots/debug-save.png")
            throw e
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("STATUS").fetchSemanticsNodes().isNotEmpty() } // detail page
        compose.waitUntil(15_000) {
            runBlocking { rig.dao.pendingNow() == 0 && rig.repo.snags.first().any { it.snag.title == title && it.snag.serverId != null } }
        }
        val onServer = runBlocking { rig.api.sync() }.snags.single { it.title == title }
        val kitchen = runBlocking { rig.dao.roomsNow().first { it.name == "Kitchen" } }
        assert(onServer.room_id == kitchen.id) { "room not preselected" }
        assert(onServer.priority == "high")
    }
}
