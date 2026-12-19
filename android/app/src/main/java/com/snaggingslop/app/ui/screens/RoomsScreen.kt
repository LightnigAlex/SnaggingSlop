package com.snaggingslop.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.RoomEntity
import com.snaggingslop.app.ui.LocalSnackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException

private data class RoomEdit(val room: RoomEntity?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomsScreen(repo: Repository, nav: NavController) {
    val rooms by repo.rooms.collectAsStateWithLifecycle(emptyList())
    val snags by repo.snags.collectAsStateWithLifecycle(emptyList())
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val local by repo.local.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<RoomEdit?>(null) }
    var deleting by remember { mutableStateOf<RoomEntity?>(null) }

    /** Room changes go straight to the server (they're rare, and the PDF/web need them too). */
    fun online(action: suspend () -> Unit) = scope.launch(Dispatchers.Main.immediate) {
        busy = true
        try {
            action()
        } catch (_: IOException) {
            snackbar.showSnackbar("Rooms can only be changed while connected to the NAS")
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "That didn't work")
        } finally {
            busy = false
        }
    }

    editing?.let { e ->
        var name by remember(e) { mutableStateOf(e.room?.name ?: "") }
        var floor by remember(e) { mutableStateOf(e.room?.floor ?: "") }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (e.room == null) "Add room" else "Edit room") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(floor, { floor = it }, label = { Text("Floor / area") }, placeholder = { Text("e.g. First floor") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    editing = null
                    online {
                        if (e.room == null) repo.addRoom(name.trim(), floor.trim())
                        else repo.updateRoom(e.room.id, name.trim(), floor.trim())
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${r.name}?") },
            confirmButton = {
                TextButton(onClick = { deleting = null; online { repo.deleteRoom(r.id) } }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Rooms") },
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { editing = RoomEdit(null) }) { Icon(Icons.Default.Add, "Add room") }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        rooms.forEachIndexed { i, r ->
                            val count = snags.count { it.snag.roomId == r.id }
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                headlineContent = { Text(r.name) },
                                supportingContent = { Text(listOf(r.floor.ifBlank { "No floor" }, "$count snag${if (count == 1) "" else "s"}").joinToString(" · ")) },
                                trailingContent = {
                                    Row {
                                        IconButton(enabled = i > 0 && !busy, onClick = { online { repo.moveRoom(r.id, -1) } }) {
                                            Icon(Icons.Default.KeyboardArrowUp, "Move up")
                                        }
                                        IconButton(enabled = i < rooms.size - 1 && !busy, onClick = { online { repo.moveRoom(r.id, 1) } }) {
                                            Icon(Icons.Default.KeyboardArrowDown, "Move down")
                                        }
                                        IconButton(onClick = { editing = RoomEdit(r) }) { Icon(Icons.Default.Edit, "Edit") }
                                        IconButton(enabled = count == 0, onClick = { deleting = r }) { Icon(Icons.Default.Delete, "Delete") }
                                    }
                                },
                            )
                        }
                    }
                }
                item {
                    Text(
                        "Rooms with snags can't be deleted." + if (local) "" else " Room changes need a connection to the NAS.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
}
