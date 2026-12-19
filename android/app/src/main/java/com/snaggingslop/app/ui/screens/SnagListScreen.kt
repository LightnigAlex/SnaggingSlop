package com.snaggingslop.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.snaggingslop.app.data.Priority
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.RoomEntity
import com.snaggingslop.app.data.SnagWithPhotos
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.ui.LocalSnackbar
import com.snaggingslop.app.ui.Photo
import com.snaggingslop.app.ui.PhotoSize
import com.snaggingslop.app.ui.PriorityDot
import com.snaggingslop.app.ui.Routes
import com.snaggingslop.app.ui.SnagIcons
import com.snaggingslop.app.ui.StatusPill
import com.snaggingslop.app.ui.SyncAction
import com.snaggingslop.app.ui.rememberExporter
import com.snaggingslop.app.ui.theme.color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private data class Filter(val key: String, val label: String, val statuses: Set<Status>)

private val FILTERS = listOf(
    Filter("outstanding", "Outstanding", setOf(Status.OPEN, Status.REPORTED)),
    Filter("open", "Open", setOf(Status.OPEN)),
    Filter("reported", "Reported", setOf(Status.REPORTED)),
    Filter("fixed", "To check", setOf(Status.FIXED)),
    Filter("closed", "Closed", setOf(Status.CLOSED)),
    Filter("all", "All", emptySet()),
)

/** Same order as the server/PDF: room, then status, then priority, then number. */
fun sortSnags(snags: List<SnagWithPhotos>, rooms: List<RoomEntity>): List<SnagWithPhotos> {
    val roomOrder = rooms.withIndex().associate { (i, r) -> r.id to i }
    return snags.sortedWith(
        compareBy<SnagWithPhotos>(
            { roomOrder[it.snag.roomId] ?: Int.MAX_VALUE },
            { Status.of(it.snag.status).ordinal },
            { 2 - Priority.of(it.snag.priority).ordinal },
            { it.snag.serverId ?: Int.MAX_VALUE },
            { it.snag.createdAt },
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnagListScreen(repo: Repository, nav: NavController, roomId: Int?, initialStatus: String) {
    // null until loaded: rendering before rooms arrive would sort differently and leave the list scrolled.
    val roomsOrNull by repo.rooms.collectAsStateWithLifecycle(null)
    val allOrNull by repo.snags.collectAsStateWithLifecycle(null)
    val rooms = roomsOrNull.orEmpty()
    val all = allOrNull.orEmpty()
    val loading = roomsOrNull == null || allOrNull == null
    val room = rooms.firstOrNull { it.id == roomId }
    val roomNames = rooms.associate { it.id to it.name }

    var filterKey by rememberSaveable {
        mutableStateOf(initialStatus.takeIf { k -> FILTERS.any { it.key == k } } ?: if (roomId != null) "all" else "outstanding")
    }
    var query by rememberSaveable { mutableStateOf("") }
    val filter = FILTERS.first { it.key == filterKey }
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val exporter = rememberExporter(repo)

    val shown = sortSnags(all, rooms).filter { s ->
        (roomId == null || s.snag.roomId == roomId) &&
            (filter.statuses.isEmpty() || Status.of(s.snag.status) in filter.statuses) &&
            (query.isBlank() || listOf(s.snag.title, s.snag.description, s.snag.location, s.snag.builderRef, s.snag.category)
                .any { it.contains(query.trim(), ignoreCase = true) })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(room?.name ?: "All snags") },
                navigationIcon = {
                    if (roomId != null) IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                actions = {
                    IconButton(enabled = !exporter.busy, onClick = {
                        val params = buildList {
                            roomId?.let { add("room=$it") }
                            if (filter.statuses.isNotEmpty()) add("status=" + filter.statuses.joinToString(",") { it.key })
                        }
                        exporter.run("/api/export/pdf?" + params.joinToString("&"))
                    }) {
                        if (exporter.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(SnagIcons.Document, "PDF of this list")
                    }
                    SyncAction(repo)
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { nav.navigate(Routes.newSnag(roomId)) }) { Icon(Icons.Default.Add, "Add snag") }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search snags") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "Clear") }
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(FILTERS, key = { it.key }) { f ->
                    FilterChip(
                        selected = f.key == filterKey,
                        onClick = { filterKey = f.key },
                        label = { Text(f.label) },
                        leadingIcon = if (f.key == filterKey) {
                            { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }
                        } else null,
                    )
                }
            }
            if (loading) return@Scaffold
            if (shown.isEmpty()) {
                Text(
                    if (query.isNotBlank() || filter.statuses.isNotEmpty()) "Nothing matches this filter."
                    else "No snags here yet.\nTap + to log one.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                )
            }
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(shown, key = { it.snag.uid }) { s ->
                    SwipeableSnagRow(
                        s,
                        roomName = if (roomId == null) roomNames[s.snag.roomId] else null,
                        onClick = { nav.navigate(Routes.detail(s.snag.uid)) },
                        onAdvance = { next ->
                            val previous = Status.of(s.snag.status)
                            scope.launch(Dispatchers.Main.immediate) {
                                repo.setStatus(s.snag.uid, next)
                                val result = snackbar.showSnackbar(
                                    "“${s.snag.title}” marked ${next.label.lowercase()}",
                                    actionLabel = "Undo",
                                    withDismissAction = true,
                                )
                                if (result == SnackbarResult.ActionPerformed) repo.setStatus(s.snag.uid, previous)
                            }
                        },
                    )
                }
                if (shown.isNotEmpty()) item {
                    Text(
                        "${shown.size} snag${if (shown.size == 1) "" else "s"} · swipe right to move a snag on to the next status",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(4.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableSnagRow(s: SnagWithPhotos, roomName: String?, onClick: () -> Unit, onAdvance: (Status) -> Unit) {
    val next = Status.of(s.snag.status).next
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.StartToEnd && next != null) onAdvance(next)
            false // always spring back; the row updates in place
        },
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = next != null,
        enableDismissFromEndToStart = false,
        backgroundContent = {
            if (next != null) Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(next.color()).padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text("Mark ${next.label.lowercase()}", color = Color.White, fontWeight = FontWeight.Bold)
            }
        },
    ) {
        SnagRow(s, roomName, onClick)
    }
}

@Composable
fun SnagRow(s: SnagWithPhotos, roomName: String?, onClick: () -> Unit) {
    val snag = s.snag
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Photo(s.sortedPhotos.firstOrNull(), PhotoSize.THUMB, Modifier.size(60.dp).clip(RoundedCornerShape(12.dp)))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PriorityDot(Priority.of(snag.priority))
                Text(snag.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val sub = listOfNotNull(
                snag.serverId?.let { "#$it" },
                roomName,
                snag.location.takeIf { it.isNotBlank() },
                s.photos.size.takeIf { it > 0 }?.let { "$it photo${if (it == 1) "" else "s"}" },
            ).joinToString(" · ")
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (snag.dirty) Text("Waiting to upload", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        }
        Column(horizontalAlignment = Alignment.End) {
            StatusPill(Status.of(snag.status))
        }
    }
}
