package com.snaggingslop.app.ui.screens

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.snaggingslop.app.BuildConfig
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.ui.LocalSnackbar
import com.snaggingslop.app.ui.Routes
import com.snaggingslop.app.ui.SnagIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(repo: Repository, nav: NavController) {
    val server by repo.server.collectAsStateWithLifecycle()
    val local by repo.local.collectAsStateWithLifecycle()
    val sync by repo.syncState.collectAsStateWithLifecycle()
    val pending by repo.pendingCount.collectAsStateWithLifecycle(0)
    val lastSync by repo.lastSync.collectAsStateWithLifecycle(null)
    val settings by repo.settings.collectAsStateWithLifecycle(emptyMap())
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()

    var loaded by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    var builder by rememberSaveable { mutableStateOf("") }
    var preparedBy by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(settings) {
        if (!loaded && settings.isNotEmpty()) {
            name = settings["propertyName"].orEmpty(); address = settings["address"].orEmpty()
            builder = settings["builder"].orEmpty(); preparedBy = settings["preparedBy"].orEmpty()
            loaded = true
        }
    }
    val cardColors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    val itemColors = ListItemDefaults.colors(containerColor = Color.Transparent)

    Scaffold(
        topBar = { TopAppBar(title = { Text("Settings") }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (local) {
                SectionLabel("Storage")
                Card(colors = cardColors) {
                    ListItem(
                        colors = itemColors,
                        leadingContent = { Icon(Icons.Default.Home, null) },
                        headlineContent = { Text("On this phone only") },
                        supportingContent = {
                            Text(
                                "Snags and photos are stored on this phone. Uninstalling the app deletes them, " +
                                    "so export a PDF now and then as a backup."
                            )
                        },
                    )
                    ListItem(
                        colors = itemColors,
                        leadingContent = { Icon(SnagIcons.CloudUpload, null) },
                        headlineContent = { Text("Connect a NAS") },
                        supportingContent = { Text("Move your snags to a Snagging server and sync from then on") },
                        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                        modifier = Modifier.clickable { nav.navigate(Routes.SERVER) },
                    )
                }
            }

            if (!local) SectionLabel("Sync")
            if (!local) Card(colors = cardColors) {
                ListItem(
                    colors = itemColors,
                    leadingContent = {
                        Icon(
                            when {
                                sync.offline || sync.lastError != null -> SnagIcons.CloudOff
                                pending > 0 -> SnagIcons.CloudUpload
                                else -> SnagIcons.CloudDone
                            },
                            null,
                        )
                    },
                    headlineContent = {
                        Text(
                            when {
                                sync.running -> "Syncing…"
                                sync.offline -> "Can't reach the NAS"
                                sync.lastError != null -> "Sync problem"
                                pending > 0 -> "$pending change${if (pending == 1) "" else "s"} waiting to upload"
                                else -> "Up to date"
                            }
                        )
                    },
                    supportingContent = {
                        Text(
                            sync.lastError?.takeIf { !sync.offline }
                                ?: lastSync?.let {
                                    "Last synced " + DateUtils.getRelativeTimeSpanString(Instant.parse(it).toEpochMilli())
                                }
                                ?: "Never synced"
                        )
                    },
                )
                Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    OutlinedButton(onClick = { repo.requestSync() }, enabled = !sync.running) { Text("Sync now") }
                }
                sync.problems.forEach { p ->
                    ListItem(
                        colors = itemColors,
                        leadingContent = { Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error) },
                        headlineContent = { Text(p, style = MaterialTheme.typography.bodyMedium) },
                    )
                }
                if (sync.problems.isNotEmpty()) TextButton(onClick = { repo.clearProblems() }, modifier = Modifier.padding(start = 8.dp)) {
                    Text("Dismiss")
                }
            }

            if (!local) SectionLabel("Server")
            if (!local) Card(colors = cardColors) {
                ListItem(
                    colors = itemColors,
                    headlineContent = { Text(server?.url ?: "Not set") },
                    supportingContent = { Text(server?.username?.takeIf { it.isNotEmpty() }?.let { "Logged in as $it" } ?: "No login") },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                    modifier = Modifier.clickable { nav.navigate(Routes.SERVER) },
                )
            }

            SectionLabel("Rooms")
            Card(colors = cardColors) {
                ListItem(
                    colors = itemColors,
                    leadingContent = { Icon(Icons.Default.Home, null) },
                    headlineContent = { Text("Manage rooms") },
                    supportingContent = { Text("Add, rename, reorder or move rooms between floors") },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                    modifier = Modifier.clickable { nav.navigate(Routes.ROOMS) },
                )
            }

            SectionLabel("Property (shown on PDF reports)")
            Card(colors = cardColors) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val caps = KeyboardOptions(capitalization = KeyboardCapitalization.Words)
                    OutlinedTextField(name, { name = it }, label = { Text("Property name") }, singleLine = true, keyboardOptions = caps, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(address, { address = it }, label = { Text("Address") }, keyboardOptions = caps, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(builder, { builder = it }, label = { Text("Builder / developer") }, singleLine = true, keyboardOptions = caps, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(preparedBy, { preparedBy = it }, label = { Text("Prepared by") }, singleLine = true, keyboardOptions = caps, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        scope.launch(Dispatchers.Main.immediate) {
                            val msg = try {
                                repo.saveSettings(mapOf("propertyName" to name, "address" to address, "builder" to builder, "preparedBy" to preparedBy))
                                "Saved"
                            } catch (e: Exception) {
                                if (local) "Couldn't save: ${e.message}" else "Couldn't save. Are you connected to the NAS? (${e.message})"
                            }
                            snackbar.showSnackbar(msg)
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
                }
            }
            Text(
                "Snags version ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(4.dp),
            )
        }
    }
}
