@file:OptIn(ExperimentalMaterial3Api::class)

package com.otgprint.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbManager
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.otgprint.app.core.HpM1005Scanner
import com.otgprint.app.core.ScanCancelledException
import com.otgprint.app.core.ScanControl
import com.otgprint.app.core.ScanImage
import com.otgprint.app.render.PrintDocument
import com.otgprint.app.usb.UsbScanners
import java.io.File

/** Scanning with the printer's own flatbed. */
object Scanning {
    var color by mutableStateOf(true)
    var sharp by mutableStateOf(false)

    /** 0 to 1 while a scan runs, null otherwise. */
    var progress by mutableStateOf<Float?>(null)
    var stopping by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    /** The last scan, and a small copy of it to show. */
    var result by mutableStateOf<File?>(null)
    var thumbnail by mutableStateOf<Bitmap?>(null)
    var saved by mutableStateOf<String?>(null)

    val running: Boolean get() = progress != null

    fun start(context: Context) {
        val scanner = AppState.printer?.scanner ?: return
        if (running || AppState.job is JobState.Running) return
        val app = context.applicationContext
        val dpi = if (sharp) 300 else 150
        val inColor = color
        progress = 0f
        stopping = false
        error = null
        saved = null
        Thread({
            try {
                val manager = app.getSystemService(Context.USB_SERVICE) as UsbManager
                val image = UsbScanners.open(manager, scanner).use { port ->
                    HpM1005Scanner.scan(port, dpi, inColor, object : ScanControl {
                        override fun progress(fraction: Float) { progress = fraction }
                        override val cancelled: Boolean get() = stopping
                    })
                }
                val file = workFile(app, "scan")
                save(image, file)
                val small = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = if (dpi > 150) 4 else 2 })
                result?.let { old -> if (AppState.document?.sources?.none { it.original == old } != false) old.delete() }
                result = file
                thumbnail = small
            } catch (_: ScanCancelledException) {
            } catch (e: OutOfMemoryError) {
                error = "The phone ran out of memory for this scan. Try Quick quality."
            } catch (e: Throwable) {
                error = e.message ?: "Scanning failed."
            } finally {
                progress = null
                stopping = false
            }
        }, "scan").start()
    }

    /** Writes the scan as a JPEG, a strip at a time so the phone never holds two full copies. */
    private fun save(image: ScanImage, file: File) {
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(image.width)
            val r = image.planes[0]
            val g = if (image.color) image.planes[1] else r
            val b = if (image.color) image.planes[2] else r
            for (y in 0 until image.height) {
                val at = y * image.width
                for (x in 0 until image.width) {
                    row[x] = (0xFF shl 24) or ((r[at + x].toInt() and 0xFF) shl 16) or ((g[at + x].toInt() and 0xFF) shl 8) or (b[at + x].toInt() and 0xFF)
                }
                bitmap.setPixels(row, 0, image.width, 0, y, image.width, 1)
            }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        } finally {
            bitmap.recycle()
        }
    }

    /** Puts the scan with the phone's pictures, where the gallery shows it. */
    fun saveToPhone(context: Context) {
        val file = result ?: return
        val name = "Scan ${java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date())}.jpg"
        saved = try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PulKom Print")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("no place to save")
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            "Saved in your gallery, in the album \"PulKom Print\"."
        } catch (e: Exception) {
            "Could not save it. Use Share instead."
        }
    }

    fun share(context: Context) {
        val file = result ?: return
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(send, "Share scan")) }
    }

    /** Opens the scan as a page to print: a photocopy. */
    fun print(context: Context) {
        val file = result ?: return
        // The print job owns its file and deletes it when done, so it gets its own copy.
        val copy = workFile(context, "scancopy")
        file.copyTo(copy, overwrite = true)
        AppState.add(listOf(PrintDocument.picture("Scan", copy)), append = false)
    }
}

@Composable
internal fun ScanScreen() {
    val context = LocalContext.current
    val ready = AppState.printer?.let { it.allowed && it.scanner != null } == true
    val progress = Scanning.progress
    val thumbnail = Scanning.thumbnail
    KeepScreenOn(progress != null)

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(enabled = progress == null, onClick = { AppState.screen = Screen.HOME }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Scan", style = MaterialTheme.typography.titleMedium) },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Lift the lid, put the paper face down on the glass against the corner mark, and close the lid.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!ready) Text("Connect the HP printer and allow access first.", color = MaterialTheme.colorScheme.error)

            if (progress == null) {
                SettingRow("Scan in") { TwoChips("Colour", "Grey", Scanning.color) { Scanning.color = it } }
                SettingRow("Quality") { TwoChips("Quick", "Sharp", !Scanning.sharp) { Scanning.sharp = !it } }
                Button(
                    enabled = ready && AppState.job !is JobState.Running,
                    onClick = { Scanning.start(context) }, modifier = Modifier.fillMaxWidth(),
                ) { Text(if (thumbnail == null) "Scan" else "Scan another page") }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (Scanning.stopping) "Stopping. The scanner has to finish its pass first…"
                        else if (progress <= 0f) "Starting the scanner…" else "Scanning: ${(progress * 100).toInt()}%",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Do not open the lid or unplug the cable.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(enabled = !Scanning.stopping, onClick = { Scanning.stopping = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Stop")
                    }
                }
            }
            Scanning.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (thumbnail != null && progress == null) {
                Image(
                    thumbnail.asImageBitmap(), contentDescription = "The scanned page", contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(12.dp)),
                )
                Button(onClick = { Scanning.print(context) }, modifier = Modifier.fillMaxWidth()) { Text("Print a copy") }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (Build.VERSION.SDK_INT >= 29) {
                        OutlinedButton(onClick = { Scanning.saveToPhone(context) }, modifier = Modifier.weight(1f)) { Text("Save to phone") }
                    }
                    OutlinedButton(onClick = { Scanning.share(context) }, modifier = Modifier.weight(1f)) { Text("Share") }
                }
                Scanning.saved?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}
