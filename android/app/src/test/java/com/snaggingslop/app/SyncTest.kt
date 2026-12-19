package com.snaggingslop.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.snaggingslop.app.data.Op
import com.snaggingslop.app.data.OutboxEntity
import com.snaggingslop.app.data.PhotoKind
import com.snaggingslop.app.data.SnagForm
import com.snaggingslop.app.data.Status
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/** End-to-end: local database + outbox against a real server. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SyncTest {
    private lateinit var rig: TestRig

    @Before
    fun setUp() {
        rig = TestRig(ApplicationProvider.getApplicationContext())
    }

    private fun kitchenId() = runBlocking { rig.dao.roomsNow().first { it.name == "Kitchen" }.id }

    @Test
    fun snagLoggedOfflineUploadsWithPhotoWhenBackOnline() = runBlocking {
        rig.online()
        assertTrue("initial sync", rig.repo.sync())
        val kitchen = kitchenId()

        // Walk round the house with no signal
        rig.offline()
        val tag = UUID.randomUUID().toString().take(8)
        val uid = rig.repo.createSnag(
            SnagForm(kitchen, "Offline chip $tag", location = "By hob", priority = "high"),
            listOf(rig.photo("before-$tag")),
            PhotoKind.BEFORE,
        )
        rig.repo.updateSnag(uid, SnagForm(kitchen, "Offline chip $tag (edited)", location = "By hob", priority = "high"))
        rig.repo.setStatus(uid, Status.REPORTED)
        assertFalse("sync must fail offline", rig.repo.sync())
        assertTrue(rig.repo.syncState.value.offline)

        val local = rig.repo.snag(uid).first()!!
        assertNull("no server number yet", local.snag.serverId)
        assertTrue(local.snag.dirty)
        assertEquals(1, local.photos.size)
        val localFile = File(local.photos[0].localPath!!)
        assertTrue(localFile.exists())
        // Upright and downscaled: 3200x2400 landscape rotated 90 -> portrait, longest edge 2560
        val (w, h) = com.snaggingslop.app.data.PhotoImporter(rig.context).sizeOf(localFile)
        assertEquals(1920, w); assertEquals(2560, h)
        // The later edits merged into the pending create: create + photo upload only
        assertEquals(2, rig.dao.pendingNow())

        // Back in range of the NAS
        rig.online()
        assertTrue("sync after reconnect", rig.repo.sync())
        assertEquals(0, rig.dao.pendingNow())

        val synced = rig.repo.snag(uid).first()!!
        assertNotNull(synced.snag.serverId)
        assertFalse(synced.snag.dirty)
        assertEquals("reported", synced.snag.status)
        assertNotNull(synced.snag.reportedAt)
        assertEquals(1, synced.photos.size)
        assertNull("local copy released after upload", synced.photos[0].localPath)
        assertFalse(localFile.exists())

        val onServer = rig.api.sync().snags.single { it.uid == uid }
        assertEquals("Offline chip $tag (edited)", onServer.title)
        assertEquals("reported", onServer.status)
        assertEquals("high", onServer.priority)
        assertEquals("By hob", onServer.location)
        assertEquals(1, onServer.photos.size)
        assertEquals(synced.photos[0].id, onServer.photos[0].id)
    }

    @Test
    fun retriedUploadsDoNotDuplicate() = runBlocking {
        rig.online()
        rig.repo.sync()
        val uid = rig.repo.createSnag(SnagForm(kitchenId(), "Retry test"), listOf(rig.photo("retry", 800, 600, false)), PhotoKind.BEFORE)
        assertTrue(rig.repo.sync())
        val photoId = rig.repo.snag(uid).first()!!.photos.single().id

        // As if the phone lost the responses and sends both again
        rig.dao.enqueue(OutboxEntity(op = Op.CREATE, snagUid = uid))
        assertTrue(rig.repo.sync())

        val all = rig.api.sync().snags.filter { it.uid == uid }
        assertEquals(1, all.size)
        assertEquals(listOf(photoId), all[0].photos.map { it.id })
    }

    @Test
    fun offlineEditsAndDeletesReachServer() = runBlocking {
        rig.online()
        rig.repo.sync()
        val uid = rig.repo.createSnag(
            SnagForm(kitchenId(), "Edit me"),
            listOf(rig.photo("a", 800, 600, false), rig.photo("b", 800, 600, false)),
            PhotoKind.BEFORE,
        )
        assertTrue(rig.repo.sync())
        val photos = rig.repo.snag(uid).first()!!.sortedPhotos
        assertEquals(2, photos.size)

        rig.offline()
        rig.repo.setStatus(uid, Status.FIXED)
        rig.repo.setPhotoKind(photos[0].id, PhotoKind.AFTER)
        rig.repo.deletePhoto(photos[1].id)
        rig.repo.addPhotos(uid, listOf(rig.photo("c", 800, 600, false)), PhotoKind.AFTER)
        assertFalse(rig.repo.sync())
        assertEquals("fixed", rig.repo.snag(uid).first()!!.snag.status)

        rig.online()
        assertTrue(rig.repo.sync())
        val s = rig.api.sync().snags.single { it.uid == uid }
        assertEquals("fixed", s.status)
        assertNotNull(s.fixed_at)
        assertEquals(2, s.photos.size)
        assertTrue(s.photos.all { it.kind == "after" })
        assertFalse(s.photos.any { it.id == photos[1].id })

        // Delete while offline, then reconnect
        rig.offline()
        rig.repo.deleteSnag(uid)
        assertNull(rig.repo.snag(uid).first())
        rig.online()
        assertTrue(rig.repo.sync())
        assertTrue(rig.api.sync().snags.none { it.uid == uid })
    }

    @Test
    fun snagCreatedAndDeletedOfflineNeverReachesServer() = runBlocking {
        rig.online()
        rig.repo.sync()
        rig.offline()
        val uid = rig.repo.createSnag(SnagForm(kitchenId(), "Oops"), listOf(rig.photo("oops", 400, 300, false)), PhotoKind.BEFORE)
        rig.repo.deleteSnag(uid)
        assertEquals(0, rig.dao.pendingNow())
        rig.online()
        assertTrue(rig.repo.sync())
        assertTrue(rig.api.sync().snags.none { it.uid == uid })
    }

    @Test
    fun changesMadeOnTheWebArePulled() = runBlocking {
        rig.online()
        rig.repo.sync()
        val title = "From the web " + UUID.randomUUID().toString().take(6)
        val created = rig.api.createSnag(buildJsonObject { put("room_id", kitchenId()); put("title", title) })
        assertTrue(rig.repo.sync())
        val local = rig.repo.snags.first().single { it.snag.serverId == created.id }
        assertEquals(title, local.snag.title)

        rig.api.deleteSnag(created.id)
        assertTrue(rig.repo.sync())
        assertTrue(rig.repo.snags.first().none { it.snag.serverId == created.id })
    }

    @Test
    fun rejectedChangeIsReportedNotRetriedForever() = runBlocking {
        rig.online()
        rig.repo.sync()
        // Room 99999 doesn't exist: the server will refuse this one
        rig.repo.createSnag(SnagForm(99999, "Bad room"), emptyList(), PhotoKind.BEFORE)
        assertTrue(rig.repo.sync())
        assertEquals(0, rig.dao.pendingNow())
        assertTrue(rig.repo.syncState.value.problems.any { it.contains("Bad room") && it.contains("Unknown room") })
    }
}
