package com.snaggingslop.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * Local copy of everything on the server, so the app works with no signal.
 * Changes are applied here first and recorded in the outbox, which the
 * Repository replays against the server when it can reach it.
 */

@Entity(tableName = "rooms")
data class RoomEntity(
    @PrimaryKey val id: Int,
    val name: String,
    val floor: String,
    val sortOrder: Int,
)

@Entity(tableName = "snags", indices = [Index("roomId")])
data class SnagEntity(
    /** Client-generated id; the server stores it too, so it survives offline creation. */
    @PrimaryKey val uid: String,
    /** The snag's #number: the server's id, or (in local mode) assigned on the phone. Null until uploaded. */
    val serverId: Int?,
    val roomId: Int,
    val title: String,
    val description: String,
    val location: String,
    val category: String,
    val priority: String,
    val status: String,
    val builderRef: String,
    val createdAt: String,
    val updatedAt: String,
    val reportedAt: String?,
    val fixedAt: String?,
    val closedAt: String?,
    /** Has local changes not yet on the server. */
    val dirty: Boolean = false,
)

@Entity(tableName = "photos", indices = [Index("snagUid")])
data class PhotoEntity(
    @PrimaryKey val id: String,
    val snagUid: String,
    val kind: String,
    val caption: String,
    val createdAt: String,
    val url: String?,
    val thumbUrl: String?,
    val mediumUrl: String?,
    /** Set while the photo only exists on the phone: waiting to upload, or for good in local mode. */
    val localPath: String?,
)

object Op {
    const val CREATE = "create"
    const val UPDATE = "update"
    const val DELETE = "delete"
    const val PHOTO_UPLOAD = "photo_upload"
    const val PHOTO_UPDATE = "photo_update"
    const val PHOTO_DELETE = "photo_delete"
}

@Entity(tableName = "outbox", indices = [Index("snagUid"), Index("photoId")])
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val op: String,
    val snagUid: String,
    val photoId: String? = null,
    /** For deletes, where the local row is already gone. */
    val serverId: Int? = null,
    /** For updates: comma-separated field names; values are read from the local row when sent. */
    val fields: String = "",
)

@Entity(tableName = "kv")
data class KvEntity(@PrimaryKey val key: String, val value: String)

data class SnagWithPhotos(
    @Embedded val snag: SnagEntity,
    @Relation(parentColumn = "uid", entityColumn = "snagUid") val photos: List<PhotoEntity>,
) {
    /** Before photos first, then after; oldest first within each. */
    val sortedPhotos: List<PhotoEntity> get() = photos.sortedWith(compareBy({ it.kind == "after" }, { it.createdAt }))
}

@Dao
interface SnagDao {
    // rooms
    @Query("SELECT * FROM rooms ORDER BY sortOrder, name")
    fun rooms(): Flow<List<RoomEntity>>

    @Query("SELECT * FROM rooms ORDER BY sortOrder, name")
    suspend fun roomsNow(): List<RoomEntity>

    @Upsert
    suspend fun upsertRooms(rooms: List<RoomEntity>)

    @Query("DELETE FROM rooms")
    suspend fun clearRooms()

    // snags
    @Transaction
    @Query("SELECT * FROM snags")
    fun snags(): Flow<List<SnagWithPhotos>>

    @Transaction
    @Query("SELECT * FROM snags WHERE uid = :uid")
    fun snag(uid: String): Flow<SnagWithPhotos?>

    @Query("SELECT * FROM snags WHERE uid = :uid")
    suspend fun getSnag(uid: String): SnagEntity?

    @Query("SELECT * FROM snags")
    suspend fun allSnags(): List<SnagEntity>

    @Upsert
    suspend fun upsertSnag(snag: SnagEntity)

    @Upsert
    suspend fun upsertSnags(snags: List<SnagEntity>)

    @Query("SELECT MAX(serverId) FROM snags")
    suspend fun maxNumber(): Int?

    @Query("SELECT MAX(id) FROM rooms")
    suspend fun maxRoomId(): Int?

    @Query("DELETE FROM rooms WHERE id = :id")
    suspend fun deleteRoom(id: Int)

    @Query("SELECT COUNT(*) FROM snags WHERE roomId = :roomId")
    suspend fun countInRoom(roomId: Int): Int

    @Query("UPDATE snags SET serverId = :serverId WHERE uid = :uid")
    suspend fun setServerId(uid: String, serverId: Int)

    @Query("DELETE FROM snags WHERE uid = :uid")
    suspend fun deleteSnag(uid: String)

    // photos
    @Query("SELECT * FROM photos WHERE id = :id")
    suspend fun getPhoto(id: String): PhotoEntity?

    @Query("SELECT * FROM photos WHERE snagUid = :uid")
    suspend fun photosFor(uid: String): List<PhotoEntity>

    @Query("SELECT * FROM photos")
    suspend fun allPhotos(): List<PhotoEntity>

    @Upsert
    suspend fun upsertPhoto(photo: PhotoEntity)

    @Upsert
    suspend fun upsertPhotos(photos: List<PhotoEntity>)

    @Query("DELETE FROM photos WHERE id = :id")
    suspend fun deletePhoto(id: String)

    @Query("DELETE FROM photos WHERE snagUid = :uid")
    suspend fun deletePhotosFor(uid: String)

    // outbox
    @Insert
    suspend fun enqueue(op: OutboxEntity): Long

    @Update
    suspend fun updateOp(op: OutboxEntity)

    @Query("SELECT * FROM outbox ORDER BY id LIMIT 1")
    suspend fun nextOp(): OutboxEntity?

    @Query("SELECT * FROM outbox WHERE snagUid = :uid ORDER BY id")
    suspend fun opsFor(uid: String): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE photoId = :photoId ORDER BY id")
    suspend fun opsForPhoto(photoId: String): List<OutboxEntity>

    @Query("DELETE FROM outbox WHERE id = :id")
    suspend fun deleteOp(id: Long)

    @Query("DELETE FROM outbox WHERE snagUid = :uid")
    suspend fun deleteOpsFor(uid: String)

    @Query("DELETE FROM outbox WHERE photoId = :photoId")
    suspend fun deleteOpsForPhoto(photoId: String)

    @Query("SELECT COUNT(*) FROM outbox")
    fun pendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox")
    suspend fun pendingNow(): Int

    // key/value (settings, categories, last sync time)
    @Query("SELECT value FROM kv WHERE `key` = :key")
    fun kv(key: String): Flow<String?>

    @Query("SELECT value FROM kv WHERE `key` = :key")
    suspend fun kvNow(key: String): String?

    @Upsert
    suspend fun putKv(kv: KvEntity)
}

@Database(
    entities = [RoomEntity::class, SnagEntity::class, PhotoEntity::class, OutboxEntity::class, KvEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class SnagDb : RoomDatabase() {
    abstract fun dao(): SnagDao

    companion object {
        fun create(context: Context, inMemory: Boolean = false): SnagDb =
            (if (inMemory) Room.inMemoryDatabaseBuilder(context, SnagDb::class.java)
            else Room.databaseBuilder(context, SnagDb::class.java, "snags.db"))
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
