package com.snaggingslop.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.snaggingslop.app.data.ExportRequest
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.ui.LocalSnackbar
import com.snaggingslop.app.ui.SnagIcons
import com.snaggingslop.app.ui.rememberExporter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportScreen(repo: Repository) {
    val rooms by repo.rooms.collectAsStateWithLifecycle(emptyList())
    val snags by repo.snags.collectAsStateWithLifecycle(emptyList())
    val exporter = rememberExporter(repo)
    var statuses by rememberSaveable { mutableStateOf(listOf(Status.OPEN.key, Status.REPORTED.key)) }
    var excludedRooms by rememberSaveable { mutableStateOf(listOf<Int>()) }
    var withPhotos by rememberSaveable { mutableStateOf(true) }

    val selectedRooms = rooms.filter { it.id !in excludedRooms }
    val matching = snags.count { s -> s.snag.status in statuses && s.snag.roomId !in excludedRooms }
    val canExport = statuses.isNotEmpty() && selectedRooms.isNotEmpty() && !exporter.busy

    val local by repo.local.collectAsStateWithLifecycle()

    fun request(format: ExportRequest.Format) = ExportRequest(
        format,
        statuses = if (statuses.size < Status.entries.size) statuses.toSet() else emptySet(),
        roomIds = if (excludedRooms.isNotEmpty()) selectedRooms.map { it.id }.toSet() else emptySet(),
        includePhotos = withPhotos,
    )

    Scaffold(
        topBar = { TopAppBar(title = { Text("Export") }) },
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionLabel("Statuses")
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Status.entries.forEach { st ->
                    CheckRow(
                        checked = st.key in statuses,
                        title = st.label,
                        subtitle = st.help,
                    ) { on -> statuses = if (on) statuses + st.key else statuses - st.key }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Rooms")
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { excludedRooms = emptyList() }) { Text("All") }
                    TextButton(onClick = { excludedRooms = rooms.map { it.id } }) { Text("None") }
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                rooms.forEach { r ->
                    val n = snags.count { it.snag.roomId == r.id && it.snag.status in statuses }
                    CheckRow(checked = r.id !in excludedRooms, title = r.name, trailing = "$n") { on ->
                        excludedRooms = if (on) excludedRooms - r.id else excludedRooms + r.id
                    }
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Include photos", fontWeight = FontWeight.SemiBold)
                        Text("Turn off for a smaller, text-only PDF", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = withPhotos, onCheckedChange = { withPhotos = it })
                }
            }
            Text(
                "$matching snag${if (matching == 1) "" else "s"} selected. " +
                    if (local) "Reports are made on this phone." else "Reports are made by the NAS, so you need to be connected to it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { exporter.run(request(ExportRequest.Format.PDF)) },
                enabled = canExport,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                if (exporter.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else {
                    Icon(SnagIcons.Document, null); Text("  PDF report")
                }
            }
            OutlinedButton(
                onClick = { exporter.run(request(ExportRequest.Format.CSV)) },
                enabled = canExport,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Icon(SnagIcons.Table, null); Text("  Spreadsheet (CSV)") }
        }
    }
}

@Composable
private fun CheckRow(checked: Boolean, title: String, subtitle: String? = null, trailing: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = if (subtitle != null) FontWeight.SemiBold else FontWeight.Normal)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        trailing?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp)) }
    }
}
