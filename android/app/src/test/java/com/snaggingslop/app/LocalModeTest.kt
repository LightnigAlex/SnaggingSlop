package com.snaggingslop.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.snaggingslop.app.data.ApiException
import com.snaggingslop.app.data.ExportRequest
import com.snaggingslop.app.data.PageSink
import com.snaggingslop.app.data.PdfReport
import com.snaggingslop.app.data.PhotoKind
import com.snaggingslop.app.data.ServerConfig
import com.snaggingslop.app.data.SnagForm
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.data.sortedForReport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Phone-only mode: no server at all (except the last test, which moves everything to one). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [27])
class LocalModeTest {
    private lateinit var rig: TestRig

    @Before
    fun setUp() = runBlocking {
        rig = TestRig(ApplicationProvider.getApplicationContext())
        rig.repo.useLocally()
    }

    private suspend fun room(name: String) = rig.dao.roomsNow().first { it.name == name }.id

    @Test
    fun snagsPhotosAndNumbersStayOnThePhone() = runBlocking {
        assertTrue(rig.prefs.local.value)
        assertEquals(20, rig.dao.roomsNow().size)
        assertEquals("My New Build", rig.repo.settings.first()["propertyName"])

        val a = rig.repo.createSnag(SnagForm(room("Kitchen"), "Chipped worktop", priority = "high"), listOf(rig.photo("one")), PhotoKind.BEFORE)
        val b = rig.repo.createSnag(SnagForm(room("Bathroom"), "Loose tap"), emptyList(), PhotoKind.BEFORE)
        assertEquals(1, rig.repo.snag(a).first()!!.snag.serverId)
        assertEquals(2, rig.repo.snag(b).first()!!.snag.serverId)

        rig.repo.setStatus(a, Status.REPORTED)
        rig.repo.addPhotos(a, listOf(rig.photo("two", 800, 600, false)), PhotoKind.AFTER)
        val s = rig.repo.snag(a).first()!!
        assertEquals("reported", s.snag.status)
        assertNotNull(s.snag.reportedAt)
        assertFalse("never 'waiting to upload' locally", s.snag.dirty)
        assertEquals(2, s.photos.size)
        assertTrue(s.photos.all { File(it.localPath!!).exists() })
        assertEquals("nothing queued for a server", 0, rig.dao.pendingNow())
        assertTrue("sync is a no-op", rig.repo.sync())

        val gone = s.photos.first { it.kind == "after" }
        rig.repo.deletePhoto(gone.id)
        assertFalse(File(gone.localPath!!).exists())

        rig.repo.deleteSnag(b)
        assertNull(rig.repo.snag(b).first())
        // Numbers keep counting up rather than reusing #2
        val c = rig.repo.createSnag(SnagForm(room("Landing"), "Scuffed wall"), emptyList(), PhotoKind.BEFORE)
        assertEquals(2, rig.repo.snag(c).first()!!.snag.serverId)
        assertEquals(0, rig.dao.pendingNow())
    }

    @Test
    fun roomsAndSettingsAreEditedLocally() = runBlocking {
        rig.repo.addRoom("Garden", "Outside")
        val garden = room("Garden")
        rig.repo.updateRoom(garden, "Back Garden", "Outside")
        assertTrue(rig.dao.roomsNow().any { it.name == "Back Garden" })
        try {
            rig.repo.addRoom("kitchen", "")
            fail("duplicate name allowed")
        } catch (e: ApiException) {
            assertEquals(409, e.code)
        }

        rig.repo.moveRoom(garden, -1)
        val names = rig.dao.roomsNow().map { it.name }
        assertEquals("Back Garden", names[names.size - 2])

        rig.repo.createSnag(SnagForm(garden, "Fence panel loose"), emptyList(), PhotoKind.BEFORE)
        try {
            rig.repo.deleteRoom(garden)
            fail("deleted a room with snags")
        } catch (e: ApiException) {
            assertTrue(e.message!!.contains("1 snag"))
        }

        rig.repo.saveSettings(mapOf("propertyName" to "Plot 7", "builder" to "Acme Homes"))
        assertEquals("Plot 7", rig.repo.settings.first()["propertyName"])
        assertEquals("Acme Homes", rig.repo.settings.first()["builder"])
    }

    @Test
    fun reportsAreMadeOnThePhone() = runBlocking {
        rig.repo.saveSettings(mapOf("propertyName" to "Plot 7, Orchard Rise", "address" to "7 Orchard Rise", "builder" to "Acme Homes"))
        val kitchen = room("Kitchen")
        rig.repo.createSnag(
            SnagForm(kitchen, "Chipped worktop near hob", location = "Left of hob", category = "kitchen", priority = "high",
                description = "Small chip on the front edge of the worktop, about 5mm across. Noticed at handover."),
            listOf(rig.photo("CHIP"), rig.photo("CLOSE-UP", 1600, 1200, false)), PhotoKind.BEFORE,
        )
        rig.repo.createSnag(SnagForm(kitchen, "Cupboard door misaligned", status = "reported", builderRef = "NH-1042"), listOf(rig.photo("DOOR", 1200, 1600, false)), PhotoKind.BEFORE)
        rig.repo.createSnag(SnagForm(room("Bathroom"), "Grout missing between tiles behind the bath, by the taps, which will let water in", priority = "high"), listOf(rig.photo("GROUT", 1600, 1200, false)), PhotoKind.BEFORE)
        rig.repo.createSnag(SnagForm(room("Landing"), "Squeaky floorboard", status = "closed"), emptyList(), PhotoKind.BEFORE)

        val dir = File(rig.context.cacheDir, "exports")
        val csv = rig.repo.export(ExportRequest(ExportRequest.Format.CSV), dir)
        val lines = csv.readText().trim().lines()
        assertEquals(5, lines.size)
        assertTrue(lines[1].startsWith("\"1\",\"Kitchen\",\"Chipped worktop near hob\""))
        assertTrue(lines.any { it.contains("\"NH-1042\"") })

        // Filtered: open + reported only (the closed one is left out)
        val req = ExportRequest(ExportRequest.Format.PDF, statuses = setOf("open", "reported"))
        if (pdfSupported()) {
            val pdf = rig.repo.export(req, dir)
            assertTrue(pdf.name.startsWith("snag-report-") && pdf.name.endsWith(".pdf"))
            assertTrue(pdf.readBytes().copyOfRange(0, 4).decodeToString() == "%PDF")
            val one = rig.repo.export(ExportRequest(ExportRequest.Format.PDF, numbers = setOf(2)), dir)
            assertTrue(one.name.startsWith("snag-2-"))
        }

        // Render the same report to images so the layout can be looked at
        val snags = sortedForReport(rig.repo.snags.first(), rig.dao.roomsNow()).filter { req.matches(it.snag) }
        assertEquals(3, snags.size)
        val report = PdfReport(snags, rig.dao.roomsNow(), rig.repo.settings.first(), req, single = false)
        val out = File("build/local-report").apply { deleteRecursively(); mkdirs() }
        val pages = report.render(BitmapSink(out), totalPages = 0)
        assertTrue("cover + details", pages >= 2)
        assertEquals(pages, out.listFiles()!!.size)
    }

    /** Robolectric has no native PdfDocument; on a device it's always there. Layout is tested via BitmapSink. */
    private fun pdfSupported() = try {
        android.graphics.pdf.PdfDocument().run {
            finishPage(startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(10, 10, 1).create()))
            close()
        }
        true
    } catch (_: IllegalStateException) {
        false
    }

    @Test
    fun movingToANasUploadsEverything() = runBlocking {
        val url = TestServer.url // skips without a server
        rig.repo.addRoom("Summer House", "Outside")
        val title = "Moved snag " + System.nanoTime()
        val uid = rig.repo.createSnag(SnagForm(room("Summer House"), title, priority = "high"), listOf(rig.photo("MOVE", 800, 600, false)), PhotoKind.BEFORE)
        rig.repo.setStatus(uid, Status.REPORTED)

        rig.repo.connect(ServerConfig(url))

        assertFalse(rig.prefs.local.value)
        assertEquals(0, rig.dao.pendingNow())
        val onServer = rig.api.sync()
        val snag = onServer.snags.single { it.uid == uid }
        assertEquals(title, snag.title)
        assertEquals("reported", snag.status)
        assertEquals(1, snag.photos.size)
        val summerHouse = onServer.rooms.single { it.name == "Summer House" }
        assertEquals(summerHouse.id, snag.room_id)
        // The phone now shows the server's copy, numbered by the server
        val local = rig.repo.snag(uid).first()!!
        assertEquals(snag.id, local.snag.serverId)
        assertNull(local.photos.single().localPath)
        assertTrue(rig.dao.roomsNow().any { it.id == summerHouse.id && it.name == "Summer House" })

        // Clean up the extra room for other test runs
        rig.api.deleteSnag(snag.id)
        rig.api.deleteRoom(summerHouse.id)
    }
}

/** Test-only page sink: each page becomes a PNG (2x scale) so the layout can be eyeballed. */
class BitmapSink(private val dir: File) : PageSink {
    private var bitmap: Bitmap? = null
    private var n = 0
    override fun startPage(number: Int): Canvas {
        n = number
        val b = Bitmap.createBitmap(PdfReport.PAGE_W * 2, PdfReport.PAGE_H * 2, Bitmap.Config.ARGB_8888)
        bitmap = b
        return Canvas(b).apply { scale(2f, 2f) }
    }

    override fun finishPage() {
        File(dir, "page-$n.png").outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap = null
    }
}
