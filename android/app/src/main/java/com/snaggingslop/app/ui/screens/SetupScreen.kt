package com.snaggingslop.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.snaggingslop.app.R
import com.snaggingslop.app.data.ApiException
import com.snaggingslop.app.data.Prefs
import com.snaggingslop.app.data.Repository
import com.snaggingslop.app.data.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException

@Composable
fun SetupScreen(repo: Repository, editing: Boolean, onDone: () -> Unit, onCancel: () -> Unit) {
    val current by repo.server.collectAsStateWithLifecycle()
    var url by rememberSaveable { mutableStateOf(current?.url ?: "") }
    var user by rememberSaveable { mutableStateOf(current?.username ?: "") }
    var pass by rememberSaveable { mutableStateOf(current?.password ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    var canSaveAnyway by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmWipe by remember { mutableStateOf<ServerConfig?>(null) }
    val pending by repo.pendingCount.collectAsStateWithLifecycle(0)
    val local by repo.local.collectAsStateWithLifecycle()
    val snagCount = repo.snags.collectAsStateWithLifecycle(emptyList()).value.size
    var confirmLocal by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save(cfg: ServerConfig) = scope.launch(Dispatchers.Main.immediate) {
        busy = true
        try {
            repo.connect(cfg)
            onDone()
        } catch (e: Exception) {
            error = "Couldn't move your snags to the NAS: ${e.message}. Nothing was changed on this phone."
            canSaveAnyway = false
        } finally {
            busy = false
        }
    }

    fun goLocal() = scope.launch(Dispatchers.Main.immediate) {
        busy = true
        repo.useLocally()
        busy = false
        onDone()
    }

    fun saveChecked(cfg: ServerConfig) {
        val cur = current
        if (cur != null && cur.url != cfg.url && pending > 0) confirmWipe = cfg else save(cfg)
    }

    fun connect() {
        val clean = Prefs.normalise(url)
        if (clean == null) {
            error = "That doesn't look like an address. Try something like 192.168.1.50:3080"
            canSaveAnyway = false
            return
        }
        url = clean
        error = null
        busy = true
        scope.launch(Dispatchers.Main.immediate) {
            val cfg = ServerConfig(clean, user.trim().ifEmpty { null }, pass.ifEmpty { null })
            try {
                repo.checkServer(cfg.url, cfg.username, cfg.password)
                busy = false
                saveChecked(cfg)
            } catch (e: ApiException) {
                busy = false
                error = e.message
                canSaveAnyway = e.code != 401
            } catch (e: IOException) {
                busy = false
                error = "Couldn't connect to $clean (${e.message}). Check the address and port, and that " +
                    "the phone is on the same network as the NAS."
                canSaveAnyway = true
            }
        }
    }

    if (confirmLocal) AlertDialog(
        onDismissRequest = { confirmLocal = false },
        title = { Text("Use on this phone only?") },
        text = {
            Text(
                "Your snags stay on the NAS, but this phone will start a fresh list of its own." +
                    if (pending > 0) " $pending change(s) not yet uploaded will be lost." else ""
            )
        },
        confirmButton = { TextButton(onClick = { confirmLocal = false; goLocal() }) { Text("Switch") } },
        dismissButton = { TextButton(onClick = { confirmLocal = false }) { Text("Cancel") } },
    )

    confirmWipe?.let { cfg ->
        AlertDialog(
            onDismissRequest = { confirmWipe = null },
            title = { Text("Switch server?") },
            text = { Text("$pending change(s) haven't been uploaded to the current server yet and will be lost.") },
            confirmButton = { TextButton(onClick = { confirmWipe = null; save(cfg) }) { Text("Switch anyway") } },
            dismissButton = { TextButton(onClick = { confirmWipe = null }) { Text("Cancel") } },
        )
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF1D4ED8))) {
                Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.fillMaxSize())
            }
            Text(
                when {
                    local -> "Connect a NAS"
                    editing -> "Server address"
                    else -> "Connect to your NAS"
                },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                if (local) "Enter the address of the Snagging app on your NAS, e.g. 192.168.1.50:3080. " +
                    (if (snagCount == 1) "Your snag and its photos" else "Your $snagCount snags and their photos") + " will be uploaded to it, " +
                    "and rooms are matched by name (any missing ones are added). From then on the app syncs with the NAS."
                else "Enter the address of the Snagging app on your TrueNAS: the one you'd type into a browser, " +
                    "e.g. 192.168.1.50:3080. Once connected, the app keeps working offline and catches up when it can reach the NAS again.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = url,
                onValueChange = { url = it; error = null },
                label = { Text("Server address") },
                placeholder = { Text("192.168.1.50:3080") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text("Username (only if you set one)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { connect() }),
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = { connect() }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text("Connect")
            }
            if (error != null && canSaveAnyway) {
                TextButton(onClick = {
                    Prefs.normalise(url)?.let { saveChecked(ServerConfig(it, user.trim().ifEmpty { null }, pass.ifEmpty { null })) }
                }, modifier = Modifier.fillMaxWidth()) { Text("Save this address anyway") }
            }
            if (!local) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text(if (editing) "Stop using the NAS?" else "No NAS?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "Keep everything on this phone instead. Reports are made on the phone too, and you can connect a NAS later. " +
                        "Your snags move across when you do.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { if (editing) confirmLocal = true else goLocal() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Use on this phone only") }
            }
            if (editing) TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
            Spacer(Modifier.height(8.dp))
        }
    }
}
