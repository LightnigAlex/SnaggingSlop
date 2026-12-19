package com.snaggingslop.app.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Status(val key: String, val label: String, val help: String) {
    OPEN("open", "Open", "Found, not yet reported to the builder"),
    REPORTED("reported", "Reported", "Reported to the builder, awaiting fix"),
    FIXED("fixed", "Fixed", "Builder says fixed — needs checking"),
    CLOSED("closed", "Closed", "Checked and signed off");

    val next: Status? get() = entries.getOrNull(ordinal + 1)

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: OPEN
    }
}

enum class Priority(val key: String, val label: String) {
    LOW("low", "Low"), MEDIUM("medium", "Medium"), HIGH("high", "High");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: MEDIUM
    }
}

enum class PhotoKind(val key: String, val label: String) {
    BEFORE("before", "Before"), AFTER("after", "After");

    companion object {
        fun of(key: String) = if (key == "after") AFTER else BEFORE
    }
}

/** Editable fields of a snag, as used by the create/edit form. */
data class SnagForm(
    val roomId: Int,
    val title: String,
    val location: String = "",
    val category: String = "other",
    val priority: String = "medium",
    val status: String = "open",
    val description: String = "",
    val builderRef: String = "",
)

fun SnagEntity.toForm() = SnagForm(roomId, title, location, category, priority, status, description, builderRef)

private val dateFmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

fun formatDate(iso: String?): String =
    iso?.let { runCatching { dateFmt.format(Instant.parse(it).atZone(ZoneId.systemDefault())) }.getOrNull() } ?: "—"

fun String.capitalised() = replaceFirstChar { it.titlecase(Locale.UK) }
