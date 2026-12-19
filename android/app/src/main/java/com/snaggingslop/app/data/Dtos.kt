@file:Suppress("PropertyName")

package com.snaggingslop.app.data

import kotlinx.serialization.Serializable

/** Shapes of the server's JSON (snake_case, matching src/server/api.ts). */

@Serializable
data class SyncDto(
    val server_time: String,
    val meta: MetaDto,
    val settings: Map<String, String> = emptyMap(),
    val rooms: List<RoomDto>,
    val snags: List<SnagDto>,
)

@Serializable
data class MetaDto(
    val statuses: List<String> = Status.entries.map { it.key },
    val priorities: List<String> = listOf("low", "medium", "high"),
    val categories: List<String> = listOf("other"),
)

@Serializable
data class RoomDto(val id: Int, val name: String, val floor: String = "", val sort_order: Int = 0)

@Serializable
data class SnagDto(
    val id: Int,
    val uid: String,
    val room_id: Int,
    val title: String,
    val description: String = "",
    val location: String = "",
    val category: String = "other",
    val priority: String = "medium",
    val status: String = "open",
    val builder_ref: String = "",
    val created_at: String,
    val updated_at: String,
    val reported_at: String? = null,
    val fixed_at: String? = null,
    val closed_at: String? = null,
    val photos: List<PhotoDto> = emptyList(),
)

@Serializable
data class PhotoDto(
    val id: String,
    val snag_id: Int,
    val kind: String = "before",
    val caption: String = "",
    val created_at: String,
    val url: String,
    val thumb_url: String,
    val medium_url: String? = null,
)

@Serializable
data class ErrorDto(val error: String = "")

fun SnagDto.toEntity() = SnagEntity(
    uid = uid,
    serverId = id,
    roomId = room_id,
    title = title,
    description = description,
    location = location,
    category = category,
    priority = priority,
    status = status,
    builderRef = builder_ref,
    createdAt = created_at,
    updatedAt = updated_at,
    reportedAt = reported_at,
    fixedAt = fixed_at,
    closedAt = closed_at,
)

fun PhotoDto.toEntity(snagUid: String) = PhotoEntity(
    id = id,
    snagUid = snagUid,
    kind = kind,
    caption = caption,
    createdAt = created_at,
    url = url,
    thumbUrl = thumb_url,
    mediumUrl = medium_url,
    localPath = null,
)

fun RoomDto.toEntity() = RoomEntity(id = id, name = name, floor = floor, sortOrder = sort_order)
