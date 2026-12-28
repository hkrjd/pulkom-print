@file:OptIn(ExperimentalMaterial3Api::class)

package com.otgprint.app

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.otgprint.app.render.PhotoEdit
import com.otgprint.app.render.PhotoEditor
import com.otgprint.app.render.Tone
import com.otgprint.app.render.centredQuad
import com.otgprint.app.render.moveCorner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A new empty file in the folder the app keeps its working copies in. */
internal fun workFile(context: android.content.Context, kind: String): File =
    File(File(context.cacheDir, "print").apply { mkdirs() }, "${kind}_${System.nanoTime()}.jpg")

/** Opens the phone's camera app. [onShot] gets the photo it took. */
@Composable
internal fun rememberCamera(onShot: (File) -> Unit): () -> Unit {
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = pending?.let(::File)
        pending = null
        if (saved && file != null && file.length() > 0) onShot(file) else file?.delete()
    }
    return {
        val file = workFile(context, "cam")
        pending = file.path
        try {
            launcher.launch(FileProvider.getUriForFile(context, context.packageName + ".files", file))
        } catch (e: ActivityNotFoundException) {
            pending = null
            AppState.loadError = "No camera app was found on this phone."
        }
    }
}

/** Lets the user pick one picture. [onPicked] gets the app's own copy of it and its name. */
@Composable
internal fun rememberPicturePicker(onPicked: (File, String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val copy = withContext(Dispatchers.IO) {
                runCatching {
                    val file = workFile(context, "pick")
                    context.contentResolver.openInputStream(uri)!!.use { src -> file.outputStream().use { src.copyTo(it) } }
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Photo"
                    file to name
                }.getOrNull()
            }
            if (copy == null) AppState.loadError = "That picture could not be opened." else onPicked(copy.first, copy.second)
        }
    }
    return { launcher.launch(arrayOf("image/*")) }
}

/** Crop, straighten, turn and brighten one picture. */
@Composable
internal fun EditorScreen(session: EditorSession) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var edit by remember(session) {
        mutableStateOf(session.start ?: PhotoEdit(free = session.findPage, document = session.photocopyLook))
    }
    var base by remember(session) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(session) { mutableStateOf<String?>(null) }
    var saving by remember(session) { mutableStateOf(false) }
    val shown = remember(base, edit.rotation) { base?.let { PhotoEditor.turned(it, edit.rotation) } }

    /** Where the corners start for the picture as it is turned now. */
    fun startQuad(bmp: Bitmap, free: Boolean): List<Float> = when {
        session.shape != null -> centredQuad(session.shape * bmp.height / bmp.width)
        free && session.findPage -> PhotoEditor.detectPage(bmp)
        else -> PhotoEdit.FULL
    }

    LaunchedEffect(session) {
        val loaded = withContext(Dispatchers.IO) { runCatching { PhotoEditor.load(session.original, 2_000_000) }.getOrNull() }
        if (loaded == null) failed = "This picture could not be opened." else {
            if (session.start == null) {
                val quad = withContext(Dispatchers.Default) { startQuad(loaded, edit.free) }
                edit = edit.copy(quad = quad)
            }
            base = loaded
        }
    }

    fun cancel() {
        AppState.editor = null
        session.onCancel()
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = ::cancel, enabled = !saving) { Icon(Icons.Filled.Close, contentDescription = "Cancel") } },
                title = { Text(session.title, style = MaterialTheme.typography.titleMedium) },
                actions = {
                    if (saving) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(22.dp), strokeWidth = 2.dp)
                    else TextButton(
                        enabled = shown != null,
                        onClick = {
                            saving = true
                            scope.launch {
                                val out = workFile(context, "edit")
                                val ok = withContext(Dispatchers.IO) { runCatching { PhotoEditor.render(session.original, edit, out) }.isSuccess }
                                saving = false
                                if (ok) {
                                    AppState.editor = null
                                    session.onDone(out, edit)
                                } else {
                                    out.delete()
                                    failed = "The picture could not be saved. Close other apps and try again."
                                }
                            }
                        },
                    ) { Text("Done") }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    failed?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            enabled = shown != null && !saving,
                            onClick = {
                                val bmp = shown ?: return@OutlinedButton
                                val next = PhotoEditor.turned(bmp, 1)
                                edit = edit.copy(rotation = (edit.rotation + 1) % 4, quad = startQuad(next, edit.free))
                            },
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Turn")
                        }
                        Spacer(Modifier.width(12.dp))
                        if (session.shape == null) {
                            TwoChips("Crop", "Move corners", !edit.free) { rect ->
                                val bmp = shown ?: return@TwoChips
                                if (edit.free == !rect) return@TwoChips
                                edit = edit.copy(free = !rect, quad = startQuad(bmp, !rect))
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Brightness", modifier = Modifier.width(92.dp))
                        Slider(
                            value = edit.brightness, onValueChange = { edit = edit.copy(brightness = it) },
                            valueRange = -1f..1f, modifier = Modifier.weight(1f),
                        )
                    }
                    if (session.shape == null) {
                        TwoChips("Colour", "Clean black & white", !edit.document) { colour -> edit = edit.copy(document = !colour) }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Text(
                when {
                    session.shape != null -> "Drag a corner to choose the part to keep. The shape is fixed."
                    edit.free -> "Drag each corner onto a corner of the page."
                    else -> "Drag a corner to choose the part to keep."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                val bmp = shown
                if (bmp == null) {
                    if (failed == null) CircularProgressIndicator()
                } else {
                    val density = LocalDensity.current
                    val scale = minOf(constraints.maxWidth.toFloat() / bmp.width, constraints.maxHeight.toFloat() / bmp.height)
                    val w = with(density) { (bmp.width * scale).toDp() }
                    val h = with(density) { (bmp.height * scale).toDp() }
                    val levels = remember(bmp, edit.document) { if (edit.document) PhotoEditor.levels(bmp, edit.quad) else null }
                    val accent = MaterialTheme.colorScheme.primary
                    var active by remember { mutableIntStateOf(0) }
                    Box(Modifier.size(w, h)) {
                        Image(
                            bmp.asImageBitmap(), contentDescription = "The picture being edited",
                            contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize(),
                            colorFilter = ColorFilter.colorMatrix(ColorMatrix(Tone.matrix(edit.brightness, levels))),
                        )
                        Canvas(
                            Modifier.fillMaxSize().pointerInput(bmp) {
                                detectDragGestures(
                                    onDragStart = { at ->
                                        // Whichever corner is nearest takes the drag, so a finger need not land on it exactly.
                                        active = (0 until 4).minByOrNull { i ->
                                            val dx = edit.quad[2 * i] * size.width - at.x
                                            val dy = edit.quad[2 * i + 1] * size.height - at.y
                                            dx * dx + dy * dy
                                        } ?: 0
                                    },
                                    onDrag = { change, drag ->
                                        change.consume()
                                        val shape = session.shape?.let { it * bmp.height / bmp.width }
                                        edit = edit.copy(quad = moveCorner(edit.quad, active, drag.x / size.width, drag.y / size.height, edit.free, shape))
                                    },
                                )
                            }
                        ) {
                            val pts = (0 until 4).map { Offset(edit.quad[2 * it] * size.width, edit.quad[2 * it + 1] * size.height) }
                            val shade = Path().apply {
                                fillType = PathFillType.EvenOdd
                                addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                                moveTo(pts[0].x, pts[0].y)
                                for (i in 1 until 4) lineTo(pts[i].x, pts[i].y)
                                close()
                            }
                            drawPath(shade, Color.Black.copy(alpha = 0.55f))
                            for (i in 0 until 4) drawLine(Color.White, pts[i], pts[(i + 1) % 4], strokeWidth = 2.dp.toPx())
                            for (p in pts) {
                                drawCircle(Color.White, 11.dp.toPx(), p)
                                drawCircle(accent, 11.dp.toPx(), p, style = Stroke(3.dp.toPx()))
                            }
                        }
                    }
                }
            }
        }
    }
}
