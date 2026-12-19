package com.snaggingslop.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.RoomEntity
import com.snaggingslop.app.data.Status
import com.snaggingslop.app.ui.CountBadge
import com.snaggingslop.app.ui.LocalSnackbar
import com.snaggingslop.app.ui.Routes
import com.snaggingslop.app.ui.SyncAction
import com.snaggingslop.app.ui.theme.color

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(repo: Repository, nav: NavController) {
    val rooms by repo.rooms.collectAsStateWithLifecycle(emptyList())
    val snags by repo.snags.collectAsStateWithLifecycle(emptyList())
    val settings by repo.settings.collectAsStateWithLifecycle(emptyMap())
    val sync by repo.syncState.collectAsStateWithLifecycle()
    val pending by repo.pendingCount.collectAsStateWithLifecycle(0)

    val byRoom = snags.groupBy { it.snag.roomId }
    val totals = Status.entries.associateWith { st -> snags.count { it.snag.status == st.key } }
    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        settings["propertyName"]?.takeIf { it.isNotBlank() } ?: "Snags",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = { SyncAction(repo) },
                scrollBehavior = scroll,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { nav.navigate(Routes.newSnag()) },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Snag") },
            )
        },
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
    ) { pad ->
        PullToRefreshBox(
            isRefreshing = sync.running,
            onRefresh = { repo.requestSync() },
            modifier = Modifier.padding(pad).fillMaxSize(),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (sync.offline || sync.lastError != null) item {
                    OfflineBanner(
                        if (sync.offline) "Offline. Snags you log are saved on this phone" +
                            (if (pending > 0) " ($pending change${if (pending == 1) "" else "s"} waiting)" else "") +
                            " and upload when the NAS is reachable."
                        else "Sync problem: ${sync.lastError}"
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Status.entries.forEach { st ->
                            StatCard(st, totals[st] ?: 0, Modifier.weight(1f)) {
                                nav.navigate(Routes.list(status = st.key))
                            }
                        }
                    }
                }
                if (rooms.isEmpty()) item {
                    Text(
                        if (sync.running) "Loading rooms…" else "No rooms yet. Pull down to sync with the NAS.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                }
                rooms.groupBy { it.floor.ifBlank { "Other" } }.forEach { (floor, floorRooms) ->
                    item(key = "h-$floor") {
                        Text(
                            floor.uppercase(),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, top = 10.dp),
                        )
                    }
                    item(key = "f-$floor") {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                            floorRooms.forEachIndexed { i, room ->
                                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                val counts = Status.entries.associateWith { st -> byRoom[room.id].orEmpty().count { it.snag.status == st.key } }
                                RoomRow(room, counts) { nav.navigate(Routes.list(room = room.id)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineBanner(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Text(text, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(14.dp))
    }
}

@Composable
private fun StatCard(status: Status, count: Int, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                count.toString(),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = status.color(),
            )
            Text(status.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RoomRow(room: RoomEntity, counts: Map<Status, Int>, onClick: () -> Unit) {
    val total = counts.values.sum()
    val summary = if (total == 0) "No snags yet"
    else Status.entries.filter { (counts[it] ?: 0) > 0 }.joinToString(" · ") { "${counts[it]} ${it.label.lowercase()}" }
    ListItem(
        headlineContent = { Text(room.name, fontWeight = FontWeight.SemiBold) },
        supportingContent = { Text(summary) },
        trailingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(Status.OPEN, Status.REPORTED, Status.FIXED).forEach { st ->
                    val n = counts[st] ?: 0
                    if (n > 0) CountBadge(n, st.color())
                }
                if (total > 0 && total == (counts[Status.CLOSED] ?: 0)) {
                    Icon(Icons.Default.CheckCircle, "All closed", tint = Status.CLOSED.color())
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}
