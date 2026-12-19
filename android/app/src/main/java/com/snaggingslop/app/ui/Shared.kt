package com.snaggingslop.app.ui

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.snaggingslop.app.data.ApiException
import com.snaggingslop.app.data.ExportRequest
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.SnagEntity
import com.snaggingslop.app.data.Priority
import com.snaggingslop.app.data.capitalised
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.UUID

/** Cloud icon in the top bar: synced / uploading / offline, with the number of queued changes. */
@Composable
fun SyncAction(repo: Repository) {
    val local by repo.local.collectAsStateWithLifecycle()
    if (local) return // everything lives on the phone; nothing to sync
    val state by repo.syncState.collectAsStateWithLifecycle()
    val pending by repo.pendingCount.collectAsStateWithLifecycle(0)
    IconButton(onClick = { repo.requestSync() }) {
        when {
            state.running -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else -> BadgedBox(badge = { if (pending > 0) Badge { Text("$pending") } }) {
                val problem = state.offline || state.lastError != null
                Icon(
                    when {
                        problem -> SnagIcons.CloudOff
                        pending > 0 -> SnagIcons.CloudUpload
                        else -> SnagIcons.CloudDone
                    },
                    contentDescription = when {
                        problem -> "Offline"
                        pending > 0 -> "$pending changes waiting to upload"
                        else -> "Synced"
                    },
                    tint = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

class PhotoPickers(val takePhoto: () -> Unit, val choosePhotos: () -> Unit)

/** Camera (via the phone's camera app) and the system photo picker. Neither needs a permission. */
@Composable
fun rememberPhotoPickers(onPhotos: (List<Uri>) -> Unit): PhotoPickers {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var pendingCamera by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingCamera
        pendingCamera = null
        if (ok && uri != null) onPhotos(listOf(uri))
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) onPhotos(uris)
    }
    return remember(camera, picker) {
        PhotoPickers(
            takePhoto = {
                val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "${UUID.randomUUID()}.jpg"))
                pendingCamera = uri
                try {
                    camera.launch(uri)
                } catch (_: ActivityNotFoundException) {
                    scope.launch(Dispatchers.Main.immediate) { snackbar.showSnackbar("No camera app found") }
                }
            },
            choosePhotos = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        )
    }
}

fun shareText(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, title)
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title))
}

fun snagAsText(s: SnagEntity, roomName: String): String = listOfNotNull(
    "Snag ${s.serverId?.let { "#$it" } ?: ""}: ${s.title}".replace("Snag : ", "Snag: "),
    "Room: $roomName${if (s.location.isNotBlank()) " (${s.location})" else ""}",
    "Priority: ${Priority.of(s.priority).label} · Category: ${s.category.capitalised()} · Status: ${com.snaggingslop.app.data.Status.of(s.status).label}",
    s.builderRef.takeIf { it.isNotBlank() }?.let { "Builder ref: $it" },
    s.description.takeIf { it.isNotBlank() },
).joinToString("\n")

class Exporter(val busy: Boolean, val run: (ExportRequest) -> Unit)

/**
 * Makes a PDF/CSV (on the NAS, or on the phone in local mode), then offers
 * Open / Share / Save to Downloads.
 */
@Composable
fun rememberExporter(repo: Repository): Exporter {
    val context = LocalContext.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<File?>(null) }

    file?.let { f ->
        val mime = if (f.name.endsWith(".pdf")) "application/pdf" else "text/csv"
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        val itemColors = ListItemDefaults.colors(containerColor = Color.Transparent)
        AlertDialog(
            onDismissRequest = { file = null },
            title = { Text(f.name) },
            text = {
                Column {
                    ListItem(
                        headlineContent = { Text("Open") },
                        leadingContent = { Icon(SnagIcons.Document, null) },
                        colors = itemColors,
                        modifier = Modifier.clickableRow {
                            file = null
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            } catch (_: ActivityNotFoundException) {
                                scope.launch(Dispatchers.Main.immediate) { snackbar.showSnackbar("No app installed that can open this") }
                            }
                        },
                    )
                    ListItem(
                        headlineContent = { Text("Share") },
                        supportingContent = { Text("Email it to the builder, WhatsApp, Drive…") },
                        leadingContent = { Icon(Icons.Default.Share, null) },
                        colors = itemColors,
                        modifier = Modifier.clickableRow {
                            file = null
                            val send = Intent(Intent.ACTION_SEND).setType(mime)
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .putExtra(Intent.EXTRA_SUBJECT, f.nameWithoutExtension.replace('-', ' '))
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(send, "Share ${f.name}"))
                        },
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ListItem(
                        headlineContent = { Text("Save to Downloads") },
                        leadingContent = { Icon(SnagIcons.Download, null) },
                        colors = itemColors,
                        modifier = Modifier.clickableRow {
                            file = null
                            val msg = saveToDownloads(context, f, mime)
                            scope.launch(Dispatchers.Main.immediate) { snackbar.showSnackbar(msg) }
                        },
                    )
                }
            },
            confirmButton = { TextButton(onClick = { file = null }) { Text("Close") } },
        )
    }

    return Exporter(busy) { request ->
        if (busy) return@Exporter
        scope.launch(Dispatchers.Main.immediate) {
            busy = true
            try {
                file = repo.export(request, File(context.cacheDir, "exports"))
            } catch (e: IOException) {
                snackbar.showSnackbar(
                    if (repo.local.value) "Couldn't save the report: ${e.message}"
                    else "Exports are made by the server: connect to it and try again"
                )
            } catch (e: ApiException) {
                snackbar.showSnackbar(e.message ?: "Export failed")
            } catch (e: Exception) {
                snackbar.showSnackbar("Couldn't make the report: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy = false
            }
        }
    }
}

private fun saveToDownloads(context: Context, file: File, mime: String): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "Not supported on this Android version"
    return try {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val target = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("couldn't create file")
        context.contentResolver.openOutputStream(target)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        "Saved to Downloads"
    } catch (e: Exception) {
        "Couldn't save: ${e.message}"
    }
}

fun Modifier.clickableRow(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)
