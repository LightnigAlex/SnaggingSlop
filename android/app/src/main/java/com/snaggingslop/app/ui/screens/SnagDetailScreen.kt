package com.snaggingslop.app.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.snaggingslop.app.data.ExportRequest
import com.snaggingslop.app.data.PhotoEntity
import com.snaggingslop.app.data.PhotoKind
import com.snaggingslop.app.data.Priority
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.SnagWithPhotos
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.data.capitalised
import com.snaggingslop.app.data.formatDate
import com.snaggingslop.app.ui.LocalSnackbar
import com.snaggingslop.app.ui.Photo
import com.snaggingslop.app.ui.PhotoSize
import com.snaggingslop.app.ui.PriorityDot
import com.snaggingslop.app.ui.Routes
import com.snaggingslop.app.ui.SnagIcons
import com.snaggingslop.app.ui.StatusPill
import com.snaggingslop.app.ui.rememberExporter
import com.snaggingslop.app.ui.rememberPhotoPickers
import com.snaggingslop.app.ui.shareText
import com.snaggingslop.app.ui.snagAsText
import com.snaggingslop.app.ui.theme.color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnagDetailScreen(repo: Repository, nav: NavController, uid: String) {
    val item by repo.snag(uid).collectAsStateWithLifecycle(null)
    val rooms by repo.rooms.collectAsStateWithLifecycle(emptyList())
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(item) {
        if (item != null) seen = true
        else if (seen) nav.popBackStack() // deleted (here or by a sync)
    }
    val s = item
    if (s == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val snag = s.snag
    val roomName = rooms.firstOrNull { it.id == snag.roomId }?.name ?: "Unknown room"
    val photos = s.sortedPhotos
    val status = Status.of(snag.status)

    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    val exporter = rememberExporter(repo)
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var photoToDelete by remember { mutableStateOf<PhotoEntity?>(null) }
    var newKind by rememberSaveable(snag.status) {
        mutableStateOf(if (status == Status.FIXED || status == Status.CLOSED) PhotoKind.AFTER else PhotoKind.BEFORE)
    }
    val pickers = rememberPhotoPickers { uris ->
        scope.launch(Dispatchers.Main.immediate) {
            val n = repo.addPhotos(uid, uris, newKind)
            snackbar.showSnackbar(if (n == uris.size) "${n} photo${if (n == 1) "" else "s"} added" else "Added $n of ${uris.size} photos")
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete this snag?") },
        text = { Text("“${snag.title}” and its ${photos.size} photo(s) will be deleted. This can't be undone.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                scope.launch(Dispatchers.Main.immediate) { repo.deleteSnag(uid) }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
    photoToDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { photoToDelete = null },
            title = { Text("Delete this photo?") },
            confirmButton = {
                TextButton(onClick = {
                    photoToDelete = null
                    scope.launch(Dispatchers.Main.immediate) { repo.deletePhoto(p.id) }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { photoToDelete = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(snag.serverId?.let { "Snag #$it" } ?: "New snag") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    IconButton(onClick = { nav.navigate(Routes.edit(uid)) }) { Icon(Icons.Default.Edit, "Edit") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Share as text") },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    menu = false
                                    shareText(context, snag.serverId?.let { "Snag #$it" } ?: "Snag", snagAsText(snag, roomName))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("PDF of this snag") },
                                leadingIcon = { Icon(SnagIcons.Document, null) },
                                onClick = {
                                    menu = false
                                    snag.serverId?.let { exporter.run(ExportRequest(ExportRequest.Format.PDF, numbers = setOf(it))) }
                                },
                                enabled = snag.serverId != null,
                            )
                            DropdownMenuItem(
                                text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                onClick = { menu = false; confirmDelete = true },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (photos.isNotEmpty()) PhotoPager(photos) { i -> nav.navigate(Routes.photos(uid, i)) }

            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusPill(status)
                            if (snag.dirty) Text("Waiting to upload", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                        }
                        Text(snag.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            roomName + (snag.location.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { nav.navigate(Routes.list(room = snag.roomId)) },
                        )
                        if (snag.description.isNotBlank()) Text(snag.description, modifier = Modifier.padding(top = 6.dp))
                        Spacer(Modifier.height(6.dp))
                        Info("Priority") {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PriorityDot(Priority.of(snag.priority)); Text(Priority.of(snag.priority).label)
                            }
                        }
                        Info("Category") { Text(snag.category.capitalised()) }
                        if (snag.builderRef.isNotBlank()) Info("Builder ref") { Text(snag.builderRef) }
                        Info("Raised") { Text(formatDate(snag.createdAt)) }
                        snag.reportedAt?.let { Info("Reported") { Text(formatDate(it)) } }
                        snag.fixedAt?.let { Info("Fixed") { Text(formatDate(it)) } }
                        snag.closedAt?.let { Info("Closed") { Text(formatDate(it)) } }
                    }
                }

                SectionLabel("Status")
                StatusSelector(status) { scope.launch(Dispatchers.Main.immediate) { repo.setStatus(uid, it) } }
                Text(status.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                SectionLabel("Photos (${photos.size})")
                PhotoGrid(
                    photos = photos,
                    onOpen = { i -> nav.navigate(Routes.photos(uid, i)) },
                    onToggleKind = { p -> scope.launch(Dispatchers.Main.immediate) { repo.setPhotoKind(p.id, if (p.kind == "after") PhotoKind.BEFORE else PhotoKind.AFTER) } },
                    onDelete = { photoToDelete = it },
                    onCamera = pickers.takePhoto,
                    onGallery = pickers.choosePhotos,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("New photos are", style = MaterialTheme.typography.bodyMedium)
                    PhotoKind.entries.forEach { k ->
                        FilterChip(selected = newKind == k, onClick = { newKind = k }, label = { Text(k.label) })
                    }
                }
            }
        }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Info(label: String, value: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp).fillMaxWidth(0.32f))
        value()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusSelector(selected: Status, onSelect: (Status) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Status.entries.forEachIndexed { i, st ->
            SegmentedButton(
                selected = st == selected,
                onClick = { onSelect(st) },
                shape = SegmentedButtonDefaults.itemShape(i, Status.entries.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = st.color(),
                    activeContentColor = Color.White,
                ),
                icon = {},
                label = { Text(st.label, maxLines = 1, overflow = TextOverflow.Visible, fontSize = 13.sp) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoPager(photos: List<PhotoEntity>, onOpen: (Int) -> Unit) {
    val pager = rememberPagerState { photos.size }
    Box {
        HorizontalPager(pager, Modifier.fillMaxWidth().height(300.dp)) { page ->
            Photo(photos[page], PhotoSize.MEDIUM, Modifier.fillMaxSize().clickable { onOpen(page) })
        }
        Text(
            PhotoKind.of(photos[pager.currentPage].kind).label,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 3.dp),
        )
        if (photos.size > 1) Row(
            Modifier.align(Alignment.BottomCenter).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(photos.size) { i ->
                Box(
                    Modifier.size(if (i == pager.currentPage) 9.dp else 7.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = if (i == pager.currentPage) 1f else 0.55f))
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoGrid(
    photos: List<PhotoEntity>,
    onOpen: (Int) -> Unit,
    onToggleKind: (PhotoEntity) -> Unit,
    onDelete: (PhotoEntity) -> Unit,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
) {
    val tile = Modifier.size(104.dp).clip(RoundedCornerShape(14.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        photos.forEachIndexed { i, p ->
            Box(tile) {
                Photo(p, PhotoSize.THUMB, Modifier.fillMaxSize().clickable { onOpen(i) })
                Text(
                    p.kind.uppercase(),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).clip(RoundedCornerShape(6.dp))
                        .background(if (p.kind == "after") Status.CLOSED.color() else Color.Black.copy(alpha = 0.6f))
                        .clickable { onToggleKind(p) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                if (p.localPath != null) Icon(
                    SnagIcons.CloudUpload, "Waiting to upload", tint = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(4.dp).size(18.dp),
                )
                Box(
                    Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp).clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)).clickable { onDelete(p) },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Close, "Delete photo", tint = Color.White, modifier = Modifier.size(16.dp)) }
            }
        }
        AddPhotoTile(tile, SnagIcons.Camera, "Camera", onCamera)
        AddPhotoTile(tile, SnagIcons.Gallery, "Gallery", onGallery)
    }
}

@Composable
fun AddPhotoTile(modifier: Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, modifier = modifier) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}
