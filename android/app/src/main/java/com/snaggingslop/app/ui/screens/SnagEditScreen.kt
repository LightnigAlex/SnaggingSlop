package com.snaggingslop.app.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.snaggingslop.app.data.PhotoKind
import com.snaggingslop.app.data.Priority
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.SnagForm
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.data.capitalised
import com.snaggingslop.app.ui.LocalSnackbar
import com.snaggingslop.app.ui.Routes
import com.snaggingslop.app.ui.SnagIcons
import com.snaggingslop.app.ui.rememberPhotoPickers
import com.snaggingslop.app.ui.theme.color
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Remembers the last room used, so a walk-round can log several snags without re-picking it. */
private object LastRoom {
    var id: Int? = null
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SnagEditScreen(repo: Repository, nav: NavController, uid: String?, initialRoom: Int?) {
    val rooms by repo.rooms.collectAsStateWithLifecycle(emptyList())
    val categories by repo.categories.collectAsStateWithLifecycle(Repository.DEFAULT_CATEGORIES)
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val creating = uid == null
    val local by repo.local.collectAsStateWithLifecycle()

    var loaded by rememberSaveable { mutableStateOf(creating) }
    var serverId by rememberSaveable { mutableStateOf<Int?>(null) }
    var roomId by rememberSaveable { mutableStateOf(initialRoom ?: LastRoom.id) }
    var title by rememberSaveable { mutableStateOf("") }
    var location by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("other") }
    var priority by rememberSaveable { mutableStateOf(Priority.MEDIUM.key) }
    var status by rememberSaveable { mutableStateOf(Status.OPEN.key) }
    var description by rememberSaveable { mutableStateOf("") }
    var builderRef by rememberSaveable { mutableStateOf("") }
    var titleError by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val photos = remember { mutableStateListOf<Uri>() }
    val titleFocus = remember { FocusRequester() }

    LaunchedEffect(uid) {
        if (uid != null && !loaded) {
            repo.snag(uid).first()?.snag?.let { s ->
                serverId = s.serverId
                roomId = s.roomId; title = s.title; location = s.location; category = s.category
                priority = s.priority; status = s.status; description = s.description; builderRef = s.builderRef
            }
            loaded = true
        }
    }
    LaunchedEffect(Unit) { if (creating) runCatching { titleFocus.requestFocus() } }

    val pickers = rememberPhotoPickers { photos.addAll(it) }

    fun save(another: Boolean) {
        val room = roomId
        if (room == null) {
            scope.launch(Dispatchers.Main.immediate) { snackbar.showSnackbar("Choose a room first") }
            return
        }
        if (title.isBlank()) {
            titleError = true
            runCatching { titleFocus.requestFocus() }
            return
        }
        val form = SnagForm(room, title, location, category, priority, status, description, builderRef)
        LastRoom.id = room
        saving = true
        scope.launch(Dispatchers.Main.immediate) {
            if (uid == null) {
                val kind = if (status == Status.FIXED.key || status == Status.CLOSED.key) PhotoKind.AFTER else PhotoKind.BEFORE
                val newUid = repo.createSnag(form, photos.toList(), kind)
                saving = false
                if (another) {
                    title = ""; location = ""; description = ""; builderRef = ""; photos.clear(); titleError = false
                    runCatching { titleFocus.requestFocus() }
                    snackbar.showSnackbar("Snag logged. Add the next one")
                } else {
                    nav.navigate(Routes.detail(newUid)) { popUpTo(Routes.EDIT) { inclusive = true } }
                }
            } else {
                repo.updateSnag(uid, form)
                saving = false
                nav.popBackStack()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (creating) "New snag" else "Edit snag" + (serverId?.let { " #$it" } ?: "")) },
                navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.Default.Close, "Cancel") } },
                actions = { TextButton(onClick = { save(false) }, enabled = !saving && loaded) { Text("Save") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Dropdown(
                label = "Room",
                value = rooms.firstOrNull { it.id == roomId }?.name ?: "Choose a room",
                options = rooms.map { it.id to (if (it.floor.isNotBlank()) "${it.name}  ·  ${it.floor}" else it.name) },
                onSelect = { roomId = it },
            )
            OutlinedTextField(
                value = title,
                onValueChange = { title = it; titleError = false },
                label = { Text("What's wrong?") },
                placeholder = { Text("e.g. Scuffed skirting by door") },
                isError = titleError,
                supportingText = if (titleError) {
                    { Text("Describe the snag") }
                } else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().focusRequester(titleFocus),
            )
            OutlinedTextField(
                value = location,
                onValueChange = { location = it },
                label = { Text("Where in the room (optional)") },
                placeholder = { Text("e.g. Left of window") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )

            if (creating) {
                SectionLabel("Photos")
                val tile = Modifier.size(96.dp).clip(RoundedCornerShape(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    photos.forEach { uri ->
                        Box(tile) {
                            AsyncImage(uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Box(
                                Modifier.align(Alignment.TopEnd).padding(4.dp).size(26.dp).clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.55f)).clickable { photos.remove(uri) },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Default.Close, "Remove", tint = Color.White, modifier = Modifier.size(15.dp)) }
                        }
                    }
                    AddPhotoTile(tile, SnagIcons.Camera, "Camera", pickers.takePhoto)
                    AddPhotoTile(tile, SnagIcons.Gallery, "Gallery", pickers.choosePhotos)
                }
            }

            SectionLabel("Priority")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Priority.entries.forEachIndexed { i, p ->
                    SegmentedButton(
                        selected = priority == p.key,
                        onClick = { priority = p.key },
                        shape = SegmentedButtonDefaults.itemShape(i, Priority.entries.size),
                        colors = SegmentedButtonDefaults.colors(activeContainerColor = p.color(), activeContentColor = Color.White),
                        icon = {},
                        label = { Text(p.label) },
                    )
                }
            }
            Dropdown(
                label = "Category",
                value = category.capitalised(),
                options = categories.map { it to it.capitalised() },
                onSelect = { category = it },
            )
            SectionLabel("Status")
            StatusSelector(Status.of(status)) { status = it.key }
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Details (optional)") },
                placeholder = { Text("Anything the builder needs to know") },
                minLines = 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = builderRef,
                onValueChange = { builderRef = it },
                label = { Text("Builder's reference (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { save(false) }, enabled = !saving && loaded, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                if (saving) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else Text(if (creating) "Save snag" else "Save changes")
            }
            if (creating) OutlinedButton(onClick = { save(true) }, enabled = !saving, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Save & add another")
            }
            Text(
                if (local) "Saved on this phone." else "Saved on this phone straight away, and uploaded to the NAS when it's reachable.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Dropdown(label: String, value: String, options: List<Pair<T, String>>, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (key, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(key); expanded = false })
            }
        }
    }
}
