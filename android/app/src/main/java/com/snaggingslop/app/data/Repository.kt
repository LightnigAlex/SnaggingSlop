package com.snaggingslop.app.data

import android.net.Uri
import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

data class SyncState(
    val running: Boolean = false,
    /** Last attempt couldn't reach the server. */
    val offline: Boolean = false,
    val lastError: String? = null,
    /** Changes the server rejected outright (dropped from the queue). */
    val problems: List<String> = emptyList(),
)

/**
 * Single source of truth for the UI. Reads always come from the local
 * database; writes go to the local database immediately plus an outbox entry,
 * and [sync] pushes the outbox to the server, then pulls a fresh copy.
 */
class Repository(
    private val db: SnagDb,
    private val api: Api,
    private val prefs: Prefs,
    private val photos: PhotoImporter,
    private val scope: CoroutineScope,
    /** Called when a sync fails and should be retried later (WorkManager in the app). */
    private val scheduleRetry: () -> Unit = {},
    /** Called after a pull with the photo URLs, so thumbnails can be cached for offline use. */
    private val prefetch: (List<String>) -> Unit = {},
) {
    private val dao = db.dao()
    private val mutex = Mutex()
    private val _sync = MutableStateFlow(SyncState())
    val syncState: StateFlow<SyncState> = _sync

    val server get() = prefs.server
    val local get() = prefs.local
    private val isLocal get() = prefs.local.value
    val rooms: Flow<List<RoomEntity>> = dao.rooms()
    val snags: Flow<List<SnagWithPhotos>> = dao.snags()
    val pendingCount: Flow<Int> = dao.pendingCount()
    val lastSync: Flow<String?> = dao.kv(KEY_LAST_SYNC)
    val settings: Flow<Map<String, String>> = dao.kv(KEY_SETTINGS).map { s ->
        s?.let { runCatching { api.json.decodeFromString(stringMap, it) }.getOrNull() } ?: emptyMap()
    }
    val categories: Flow<List<String>> = dao.kv(KEY_CATEGORIES).map { s ->
        s?.let { runCatching { api.json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull() }
            ?: DEFAULT_CATEGORIES
    }

    fun snag(uid: String): Flow<SnagWithPhotos?> = dao.snag(uid)

    // ---------------------------------------------------------------- local edits

    suspend fun createSnag(form: SnagForm, photoUris: List<Uri>, kind: PhotoKind): String {
        val uid = UUID.randomUUID().toString()
        val now = Instant.now().toString()
        val status = Status.of(form.status)
        val snag = SnagEntity(
            uid = uid, serverId = null, roomId = form.roomId, title = form.title.trim(),
            description = form.description.trim(), location = form.location.trim(), category = form.category,
            priority = form.priority, status = status.key, builderRef = form.builderRef.trim(),
            createdAt = now, updatedAt = now,
            reportedAt = if (status == Status.REPORTED) now else null,
            fixedAt = if (status == Status.FIXED || status == Status.CLOSED) now else null,
            closedAt = if (status == Status.CLOSED) now else null,
            dirty = !isLocal,
        )
        db.withTransaction {
            if (isLocal) {
                // No server to hand out numbers: count up on the phone.
                dao.upsertSnag(snag.copy(serverId = (dao.maxNumber() ?: 0) + 1))
            } else {
                dao.upsertSnag(snag)
                dao.enqueue(OutboxEntity(op = Op.CREATE, snagUid = uid))
            }
        }
        if (photoUris.isNotEmpty()) addPhotos(uid, photoUris, kind, requestSync = false)
        requestSync()
        return uid
    }

    suspend fun updateSnag(uid: String, form: SnagForm) {
        val cur = dao.getSnag(uid) ?: return
        val changed = buildList {
            if (form.roomId != cur.roomId) add("room_id")
            if (form.title.trim() != cur.title) add("title")
            if (form.description.trim() != cur.description) add("description")
            if (form.location.trim() != cur.location) add("location")
            if (form.category != cur.category) add("category")
            if (form.priority != cur.priority) add("priority")
            if (form.status != cur.status) add("status")
            if (form.builderRef.trim() != cur.builderRef) add("builder_ref")
        }
        if (changed.isEmpty()) return
        val updated = stamp(
            cur.copy(
                roomId = form.roomId, title = form.title.trim(), description = form.description.trim(),
                location = form.location.trim(), category = form.category, priority = form.priority,
                builderRef = form.builderRef.trim(),
            ),
            Status.of(form.status),
        )
        saveLocalChange(updated, changed)
    }

    suspend fun setStatus(uid: String, status: Status) {
        val cur = dao.getSnag(uid) ?: return
        if (cur.status == status.key) return
        saveLocalChange(stamp(cur, status), listOf("status"))
    }

    /** Mirrors the server: first time a snag reaches a status, that date is recorded. */
    private fun stamp(s: SnagEntity, status: Status): SnagEntity {
        val now = Instant.now().toString()
        return s.copy(
            status = status.key,
            updatedAt = now,
            reportedAt = if (status == Status.REPORTED) s.reportedAt ?: now else s.reportedAt,
            fixedAt = if (status == Status.FIXED || status == Status.CLOSED) s.fixedAt ?: now else s.fixedAt,
            closedAt = if (status == Status.CLOSED) s.closedAt ?: now else s.closedAt,
            dirty = true,
        )
    }

    private suspend fun saveLocalChange(updated: SnagEntity, fields: List<String>) {
        if (isLocal) {
            dao.upsertSnag(updated.copy(dirty = false))
            return
        }
        db.withTransaction {
            dao.upsertSnag(updated.copy(dirty = true))
            val ops = dao.opsFor(updated.uid)
            // Not on the server yet: the pending create will send the latest values anyway.
            if (ops.none { it.op == Op.CREATE }) {
                val pendingUpdate = ops.lastOrNull { it.op == Op.UPDATE }
                if (pendingUpdate != null) {
                    val merged = (pendingUpdate.fields.split(',').filter { it.isNotEmpty() } + fields).distinct()
                    dao.updateOp(pendingUpdate.copy(fields = merged.joinToString(",")))
                } else {
                    dao.enqueue(OutboxEntity(op = Op.UPDATE, snagUid = updated.uid, fields = fields.joinToString(",")))
                }
            }
        }
        requestSync()
    }

    suspend fun deleteSnag(uid: String) {
        val files = mutableListOf<String>()
        db.withTransaction {
            val s = dao.getSnag(uid) ?: return@withTransaction
            dao.photosFor(uid).mapNotNullTo(files) { it.localPath }
            dao.deleteOpsFor(uid)
            if (s.serverId != null && !isLocal) dao.enqueue(OutboxEntity(op = Op.DELETE, snagUid = uid, serverId = s.serverId))
            dao.deletePhotosFor(uid)
            dao.deleteSnag(uid)
        }
        files.forEach { File(it).delete() }
        requestSync()
    }

    suspend fun addPhotos(uid: String, uris: List<Uri>, kind: PhotoKind, requestSync: Boolean = true): Int {
        var added = 0
        for (uri in uris) {
            val id = UUID.randomUUID().toString()
            val file = try {
                photos.import(uri, id)
            } catch (e: IOException) {
                Log.w(TAG, "photo import failed", e)
                continue
            }
            db.withTransaction {
                val s = dao.getSnag(uid)
                if (s == null) {
                    file.delete()
                    return@withTransaction
                }
                dao.upsertPhoto(
                    PhotoEntity(
                        id = id, snagUid = uid, kind = kind.key, caption = "", createdAt = Instant.now().toString(),
                        url = null, thumbUrl = null, mediumUrl = null, localPath = file.path,
                    )
                )
                if (!isLocal) {
                    dao.enqueue(OutboxEntity(op = Op.PHOTO_UPLOAD, snagUid = uid, photoId = id))
                    dao.upsertSnag(s.copy(dirty = true))
                }
                added++
            }
        }
        if (requestSync) requestSync()
        return added
    }

    suspend fun setPhotoKind(photoId: String, kind: PhotoKind) {
        db.withTransaction {
            val p = dao.getPhoto(photoId) ?: return@withTransaction
            dao.upsertPhoto(p.copy(kind = kind.key))
            // A photo still waiting to upload will go up with its current kind.
            val ops = dao.opsForPhoto(photoId)
            if (!isLocal && ops.none { it.op == Op.PHOTO_UPLOAD || it.op == Op.PHOTO_UPDATE }) {
                dao.enqueue(OutboxEntity(op = Op.PHOTO_UPDATE, snagUid = p.snagUid, photoId = photoId))
            }
        }
        requestSync()
    }

    suspend fun deletePhoto(photoId: String) {
        var localFile: String? = null
        db.withTransaction {
            val p = dao.getPhoto(photoId) ?: return@withTransaction
            val uploaded = !isLocal && dao.opsForPhoto(photoId).none { it.op == Op.PHOTO_UPLOAD }
            dao.deleteOpsForPhoto(photoId)
            if (uploaded) dao.enqueue(OutboxEntity(op = Op.PHOTO_DELETE, snagUid = p.snagUid, photoId = photoId))
            localFile = p.localPath
            dao.deletePhoto(photoId)
        }
        localFile?.let { File(it).delete() }
        requestSync()
    }

    // ---------------------------------------------------------------- online-only actions

    suspend fun addRoom(name: String, floor: String) {
        if (!isLocal) return online { api.addRoom(name, floor) }
        db.withTransaction {
            if (dao.roomsNow().any { it.name.equals(name, ignoreCase = true) }) {
                throw ApiException(409, "A room called \"$name\" already exists")
            }
            val sort = (dao.roomsNow().maxOfOrNull { it.sortOrder } ?: 0) + 10
            dao.upsertRooms(listOf(RoomEntity((dao.maxRoomId() ?: 0) + 1, name, floor, sort)))
        }
    }

    suspend fun updateRoom(id: Int, name: String, floor: String) {
        if (!isLocal) return online { api.patchRoom(id, buildJsonObject { put("name", name); put("floor", floor) }) }
        db.withTransaction {
            if (dao.roomsNow().any { it.id != id && it.name.equals(name, ignoreCase = true) }) {
                throw ApiException(409, "A room called \"$name\" already exists")
            }
            dao.roomsNow().firstOrNull { it.id == id }?.let { dao.upsertRooms(listOf(it.copy(name = name, floor = floor))) }
        }
    }

    suspend fun deleteRoom(id: Int) {
        if (!isLocal) return online { api.deleteRoom(id) }
        db.withTransaction {
            val n = dao.countInRoom(id)
            if (n > 0) throw ApiException(409, "This room still has $n snag(s). Move or delete them first.")
            dao.deleteRoom(id)
        }
    }

    suspend fun moveRoom(id: Int, delta: Int) {
        val rooms = dao.roomsNow()
        val order = rooms.map { it.id }.toMutableList()
        val i = order.indexOf(id)
        val j = i + delta
        if (i < 0 || j !in order.indices) return
        order[i] = order[j].also { order[j] = order[i] }
        if (isLocal) {
            dao.upsertRooms(order.mapIndexed { k, rid -> rooms.first { it.id == rid }.copy(sortOrder = (k + 1) * 10) })
        } else online {
            order.forEachIndexed { k, rid -> api.patchRoom(rid, buildJsonObject { put("sort_order", (k + 1) * 10) }) }
        }
    }

    suspend fun saveSettings(values: Map<String, String>) {
        if (!isLocal) return online { api.saveSettings(values) }
        val current = settings.first()
        dao.putKv(KvEntity(KEY_SETTINGS, api.json.encodeToString(stringMap, current + values)))
    }

    /**
     * Makes a PDF or CSV report. With a NAS, the server makes it (after offline
     * changes are pushed, so they're included); in local mode the phone does.
     */
    suspend fun export(request: ExportRequest, dir: File): File {
        if (isLocal) {
            val all = snags.first()
            val rooms = dao.roomsNow()
            val chosen = sortedForReport(all, rooms).filter { request.matches(it.snag) }
            return LocalReports(photos.context).write(request, chosen, rooms, settings.first(), dir)
        }
        sync()
        return api.download(request.serverPath(), dir)
    }

    /** Runs a server-only change, then refreshes the local copy. */
    private suspend fun online(block: suspend () -> Unit) {
        block()
        sync()
    }

    // ---------------------------------------------------------------- server switching

    suspend fun checkServer(url: String, username: String?, password: String?) = api.health(url, username, password)

    /** Points the app at a (possibly different) server. Local data is wiped if the address changes. */
    suspend fun connect(config: ServerConfig) {
        if (isLocal) {
            moveToServer(config)
            sync()
            return
        }
        val old = prefs.server.value
        if (old != null && old.url != config.url) wipe()
        prefs.save(config)
        sync()
    }

    /** Phone-only mode: no server; rooms start from the default list. Any server copy on the phone is dropped. */
    suspend fun useLocally() {
        if (isLocal) return
        wipe()
        prefs.setLocal()
        db.withTransaction {
            dao.upsertRooms(DEFAULT_ROOMS.mapIndexed { i, (name, floor) -> RoomEntity(i + 1, name, floor, (i + 1) * 10) })
            dao.putKv(KvEntity(KEY_SETTINGS, api.json.encodeToString(stringMap, mapOf("propertyName" to "My New Build"))))
        }
    }

    /**
     * From local mode to a NAS, keeping everything: rooms are matched by name
     * (missing ones are created on the server), then every snag and photo is
     * queued for upload exactly like changes made offline.
     */
    private suspend fun moveToServer(config: ServerConfig) = mutex.withLock {
        prefs.save(config)
        try {
            val localRooms = dao.roomsNow()
            var serverRooms = api.sync().rooms
            val missing = localRooms.filter { lr -> serverRooms.none { it.name.equals(lr.name, ignoreCase = true) } }
            for (r in missing) api.addRoom(r.name, r.floor)
            val data = api.sync()
            serverRooms = data.rooms
            val roomMap = localRooms.associate { lr -> lr.id to serverRooms.first { it.name.equals(lr.name, ignoreCase = true) }.id }

            val localSettings = settings.first()
            if (data.settings["propertyName"].isNullOrBlank() || data.settings["propertyName"] == "My New Build") {
                api.saveSettings(localSettings.filterValues { it.isNotBlank() })
            }

            db.withTransaction {
                for (s in dao.allSnags().sortedBy { it.serverId ?: Int.MAX_VALUE }) {
                    dao.upsertSnag(s.copy(roomId = roomMap[s.roomId] ?: s.roomId, serverId = null, dirty = true))
                    dao.enqueue(OutboxEntity(op = Op.CREATE, snagUid = s.uid))
                    for (p in dao.photosFor(s.uid).sortedBy { it.createdAt }) {
                        if (p.localPath != null) dao.enqueue(OutboxEntity(op = Op.PHOTO_UPLOAD, snagUid = s.uid, photoId = p.id))
                    }
                }
                dao.clearRooms()
                dao.upsertRooms(serverRooms.map { it.toEntity() })
            }
        } catch (e: Exception) {
            prefs.setLocal() // nothing local was changed; stay on the phone
            throw e
        }
    }

    private suspend fun wipe() = mutex.withLock {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        photos.pendingDir.listFiles()?.forEach { it.delete() }
        _sync.value = SyncState()
    }

    // ---------------------------------------------------------------- sync

    fun requestSync() {
        if (!isLocal) scope.launch { sync() }
    }

    /** Push queued changes, then pull everything. Returns true if fully in sync. */
    suspend fun sync(): Boolean = mutex.withLock {
        if (isLocal) return true // nothing to sync with
        if (prefs.server.value == null) return false
        _sync.update { it.copy(running = true) }
        try {
            val problems = pushOutbox()
            pull()
            _sync.update {
                it.copy(running = false, offline = false, lastError = null, problems = (it.problems + problems).takeLast(10))
            }
            true
        } catch (e: IOException) {
            Log.i(TAG, "sync: offline (${e.message})")
            _sync.update { it.copy(running = false, offline = true, lastError = "Can't reach the server") }
            scheduleRetry()
            false
        } catch (e: ApiException) {
            Log.w(TAG, "sync: server error", e)
            _sync.update { it.copy(running = false, offline = false, lastError = e.message) }
            scheduleRetry()
            false
        } catch (e: Exception) {
            Log.e(TAG, "sync failed", e)
            _sync.update { it.copy(running = false, lastError = e.message ?: e.javaClass.simpleName) }
            scheduleRetry()
            false
        }
    }

    fun clearProblems() = _sync.update { it.copy(problems = emptyList()) }

    /** Sends queued changes in order. Stops (throws) on network/server trouble; drops changes the server rejects. */
    private suspend fun pushOutbox(): List<String> {
        val problems = mutableListOf<String>()
        while (true) {
            val op = dao.nextOp() ?: return problems
            try {
                send(op)
            } catch (e: ApiException) {
                if (e.retryable) throw e
                Log.w(TAG, "server rejected ${op.op} for ${op.snagUid}: ${e.message}")
                problems += "${describe(op)}: ${e.message}"
            }
            dao.deleteOp(op.id)
        }
    }

    private suspend fun describe(op: OutboxEntity): String {
        val title = dao.getSnag(op.snagUid)?.title?.let { "“$it”" } ?: "a snag"
        return when (op.op) {
            Op.CREATE -> "Couldn't add $title"
            Op.UPDATE -> "Couldn't update $title"
            Op.DELETE -> "Couldn't delete a snag"
            Op.PHOTO_UPLOAD -> "Couldn't upload a photo for $title"
            else -> "Couldn't change a photo on $title"
        }
    }

    private fun body(s: SnagEntity, fields: Collection<String>): JsonObject = buildJsonObject {
        for (f in fields) when (f) {
            "room_id" -> put(f, s.roomId)
            "title" -> put(f, s.title)
            "description" -> put(f, s.description)
            "location" -> put(f, s.location)
            "category" -> put(f, s.category)
            "priority" -> put(f, s.priority)
            "status" -> put(f, s.status)
            "builder_ref" -> put(f, s.builderRef)
            "uid" -> put(f, s.uid)
            "created_at" -> put(f, s.createdAt)
        }
    }

    private suspend fun send(op: OutboxEntity) {
        when (op.op) {
            Op.CREATE -> {
                val s = dao.getSnag(op.snagUid) ?: return
                val dto = api.createSnag(body(s, ALL_FIELDS + listOf("uid", "created_at")))
                dao.setServerId(s.uid, dto.id)
            }
            Op.UPDATE -> {
                val s = dao.getSnag(op.snagUid) ?: return
                val id = s.serverId ?: return // its create was rejected; nothing to update
                api.patchSnag(id, body(s, op.fields.split(',').filter { it.isNotEmpty() }))
            }
            Op.DELETE -> op.serverId?.let {
                try {
                    api.deleteSnag(it)
                } catch (e: ApiException) {
                    if (e.code != 404) throw e // already gone is fine
                }
            }
            Op.PHOTO_UPLOAD -> {
                val p = dao.getPhoto(op.photoId ?: return) ?: return
                val path = p.localPath ?: return
                val s = dao.getSnag(p.snagUid) ?: return
                val sid = s.serverId ?: return
                val file = File(path)
                if (!file.exists()) {
                    dao.deletePhoto(p.id)
                    return
                }
                val dto = api.uploadPhoto(sid, p.id, p.kind, p.createdAt, file)
                val uploaded = dto.photos.firstOrNull { it.id == p.id }
                if (uploaded != null) {
                    // Keep showing the local file until the next pull has cached the server copy.
                    dao.upsertPhoto(uploaded.toEntity(p.snagUid).copy(kind = p.kind, localPath = p.localPath))
                }
            }
            Op.PHOTO_UPDATE -> {
                val p = dao.getPhoto(op.photoId ?: return) ?: return
                api.patchPhoto(p.id, p.kind)
            }
            Op.PHOTO_DELETE -> {
                try {
                    api.deletePhoto(op.photoId ?: return)
                } catch (e: ApiException) {
                    if (e.code != 404) throw e
                }
            }
        }
    }

    /** Replaces the local copy with the server's, unless new local changes arrived meanwhile. */
    private suspend fun pull() {
        val data = api.sync()
        val oldLocalFiles = mutableListOf<String>()
        val applied = db.withTransaction {
            if (dao.pendingNow() > 0) return@withTransaction false
            dao.clearRooms()
            dao.upsertRooms(data.rooms.map { it.toEntity() })

            val serverUids = data.snags.mapTo(HashSet()) { it.uid }
            for (s in dao.allSnags()) if (s.uid !in serverUids) {
                dao.deletePhotosFor(s.uid)
                dao.deleteSnag(s.uid)
            }
            dao.upsertSnags(data.snags.map { it.toEntity() })

            val serverPhotos = data.snags.flatMap { s -> s.photos.map { it.toEntity(s.uid) } }
            val serverPhotoIds = serverPhotos.mapTo(HashSet()) { it.id }
            for (p in dao.allPhotos()) {
                if (p.id !in serverPhotoIds) dao.deletePhoto(p.id)
                p.localPath?.let { oldLocalFiles += it }
            }
            dao.upsertPhotos(serverPhotos)

            dao.putKv(KvEntity(KEY_SETTINGS, api.json.encodeToString(stringMap, data.settings)))
            dao.putKv(KvEntity(KEY_CATEGORIES, api.json.encodeToString(ListSerializer(String.serializer()), data.meta.categories)))
            dao.putKv(KvEntity(KEY_LAST_SYNC, Instant.now().toString()))
            true
        }
        if (applied) {
            // Uploaded photos are now served by the NAS; free the local copies.
            oldLocalFiles.forEach { File(it).delete() }
            prefetch(data.snags.flatMap { s -> s.photos.map { api.absolute(it.thumb_url) } })
        }
    }

    companion object {
        private const val TAG = "SnagsRepo"
        private const val KEY_SETTINGS = "settings"
        private const val KEY_CATEGORIES = "categories"
        private const val KEY_LAST_SYNC = "last_sync"
        private val stringMap = MapSerializer(String.serializer(), String.serializer())
        private val ALL_FIELDS = listOf("room_id", "title", "description", "location", "category", "priority", "status", "builder_ref")
        /** Same starting rooms as the server (src/server/db.ts). */
        val DEFAULT_ROOMS = listOf(
            "Living Room" to "Ground floor", "Family Room" to "Ground floor", "Dining Room" to "Ground floor",
            "Kitchen" to "Ground floor", "Utility" to "Ground floor", "Downstairs WC" to "Ground floor",
            "Under Stairs Cupboard" to "Ground floor", "Garage" to "Ground floor",
            "Bedroom 1" to "First floor", "Dressing Room" to "First floor", "En-suite 1" to "First floor",
            "Bedroom 2" to "First floor", "En-suite 2" to "First floor", "Bedroom 3" to "First floor",
            "Bedroom 4" to "First floor", "Bedroom 5" to "First floor", "Bathroom" to "First floor",
            "Landing" to "First floor", "Landing Cupboard" to "First floor", "External" to "Outside",
        )

        val DEFAULT_CATEGORIES = listOf(
            "paint", "plaster", "joinery", "doors & windows", "flooring", "tiling", "plumbing",
            "electrical", "heating", "kitchen", "sealant", "brickwork", "roofing", "cleaning", "other",
        )
    }
}
