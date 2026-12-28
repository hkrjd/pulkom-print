@file:OptIn(ExperimentalMaterial3Api::class)

package com.otgprint.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.otgprint.app.render.PrintDocument
import com.otgprint.app.render.SheetLayouts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Passport-size photos, or both sides of an ID card, laid out on one sheet at their real size. */
@Composable
internal fun LayoutScreen() {
    val context = LocalContext.current
    val paper = AppState.paper
    val working = AppState.loading

    /** Builds the sheet off the main thread and opens it for printing. */
    fun build(name: String, used: List<File>, make: (File) -> Unit) {
        AppState.loading = true
        AppState.loadError = null
        // This starts from the editor, when this screen is not showing, so it must not hang on the screen's own lifetime.
        appScope.launch {
            val sheet = workFile(context, "sheet")
            val ok = withContext(Dispatchers.IO) { runCatching { make(sheet) }.isSuccess }
            AppState.loading = false
            if (ok) {
                used.forEach { it.delete() }
                AppState.cardFront = null
                AppState.cardBack = null
                AppState.open(PrintDocument.of(listOf(PrintDocument.picture(name, sheet, realWidthMm = paper.widthMm))))
            } else {
                sheet.delete()
                AppState.loadError = "The sheet could not be made. Close other apps and try again."
            }
        }
    }

    val size = SheetLayouts.photoSizes[AppState.photoSize]
    val fits = SheetLayouts.capacity(size, paper)
    val counts = listOf(4, 6, 8, 12).filter { it < fits } + fits
    val count = counts.getOrElse(AppState.photoCount) { counts.last() }

    /** The picked or photographed face goes through the editor, cut to the passport photo's shape. */
    fun cropForPhotos(file: File) {
        AppState.editor = EditorSession(
            "Choose the face area", file, null, shape = (size.widthMm / size.heightMm).toFloat(),
            onCancel = { file.delete() },
            onDone = { cut, _ ->
                build("Passport photos", listOf(file, cut)) { SheetLayouts.photos(cut, size, count, paper, it) }
            },
        )
    }

    fun straightenCard(file: File, front: Boolean) {
        AppState.editor = EditorSession(
            if (front) "Front of the card" else "Back of the card", file, null, findPage = true,
            onCancel = { file.delete() },
            onDone = { cut, _ ->
                file.delete()
                if (front) { AppState.cardFront?.delete(); AppState.cardFront = cut }
                else { AppState.cardBack?.delete(); AppState.cardBack = cut }
            },
        )
    }

    val pickFace = rememberPicturePicker { file, _ -> cropForPhotos(file) }
    val shootFace = rememberCamera { cropForPhotos(it) }
    val pickFront = rememberPicturePicker { file, _ -> straightenCard(file, true) }
    val shootFront = rememberCamera { straightenCard(it, true) }
    val pickBack = rememberPicturePicker { file, _ -> straightenCard(file, false) }
    val shootBack = rememberCamera { straightenCard(it, false) }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { AppState.screen = Screen.HOME }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("ID and passport photos", style = MaterialTheme.typography.titleMedium) },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 8.dp) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppState.loadError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (working) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Making the sheet…")
                        }
                    } else if (AppState.layoutCard) {
                        val front = AppState.cardFront
                        Button(
                            enabled = front != null,
                            onClick = {
                                val back = AppState.cardBack
                                build("ID card", listOfNotNull(front, back)) { SheetLayouts.idCard(front!!, back, paper, it) }
                            },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                        ) { Text(if (front == null) "Add the front first" else "Make the sheet") }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = pickFace, modifier = Modifier.weight(1f).height(52.dp)) { Text("Choose photo") }
                            FilledTonalButton(onClick = shootFace, modifier = Modifier.weight(1f).height(52.dp)) { Text("Use camera") }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            TwoChips("Passport photos", "ID card", !AppState.layoutCard) { AppState.layoutCard = !it; AppState.loadError = null }
            if (!AppState.layoutCard) {
                LabeledBlock("Photo size") {
                    Chips(SheetLayouts.photoSizes.map { it.label }, AppState.photoSize) { AppState.photoSize = it }
                }
                LabeledBlock("How many on the sheet") {
                    Chips(counts.mapIndexed { i, n -> if (i == counts.lastIndex) "Full sheet ($n)" else "$n" }, counts.indexOf(count)) {
                        AppState.photoCount = it
                    }
                }
                Text(
                    "The photos print at exactly ${size.label} on ${paper.label} paper, with thin lines to cut along. " +
                        "Check the size your form asks for.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                CardSide("Front", AppState.cardFront != null, pickFront, shootFront)
                CardSide("Back (if it has one)", AppState.cardBack != null, pickBack, shootBack)
                Text(
                    "Both sides print on one sheet of ${paper.label} paper at the real size of a card (85.6 × 54 mm). " +
                        "For a sharp copy, photograph the card flat on a dark table in good light.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CardSide(title: String, added: Boolean, onPick: () -> Unit, onShoot: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_id), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (added) "Added. Choose again to replace it." else "Not added yet",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (added) Icon(Icons.Filled.Check, contentDescription = "Added", tint = Color(0xFF2E9E5B))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onPick, modifier = Modifier.weight(1f)) { Text("Choose photo") }
                OutlinedButton(onClick = onShoot, modifier = Modifier.weight(1f)) { Text("Use camera") }
            }
        }
    }
}
