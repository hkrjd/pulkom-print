@file:OptIn(ExperimentalMaterial3Api::class)

package com.otgprint.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.otgprint.app.core.CareAction

/** Maintenance the printer can run on itself: test pattern, head cleaning. */
@Composable
internal fun CareScreen() {
    val context = LocalContext.current
    val printer = AppState.printer
    val ready = printer?.allowed == true
    val care = AppState.care
    val busy = care?.running == true
    var asking by remember { mutableStateOf<CareAction?>(null) }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { AppState.screen = Screen.HOME }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Printer care", style = MaterialTheme.typography.titleMedium) },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Lines or pale stripes across your prints? Print a nozzle check first. Clean the head only if the pattern has gaps, " +
                    "then check again. If three cleanings in a row do not fix it, leave the printer for a few hours before trying once more.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!ready) Text("Connect the printer and allow access first.", color = MaterialTheme.colorScheme.error)
            AppState.driver.careActions.forEach { action ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(action.title, style = MaterialTheme.typography.titleMedium)
                        Text(action.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FilledTonalButton(
                            enabled = ready && !busy,
                            onClick = { if (action.confirm != null) asking = action else PrintController.runCare(context, action) },
                        ) { Text(action.button) }
                        if (care != null && care.title == action.title) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (care.running) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(10.dp))
                                }
                                Text(care.message, color = if (care.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        }
    }

    asking?.let { action ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(action.title + "?") },
            text = { Text(action.confirm.orEmpty()) },
            confirmButton = { TextButton(onClick = { asking = null; PrintController.runCare(context, action) }) { Text(action.button) } },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Not now") } },
        )
    }
}
