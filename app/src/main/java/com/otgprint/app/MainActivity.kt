@file:OptIn(ExperimentalMaterial3Api::class)

package com.otgprint.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.otgprint.app.core.Drivers
import com.otgprint.app.core.PrintOptions
import com.otgprint.app.render.PhotoEdit
import com.otgprint.app.render.PrintDocument
import com.otgprint.app.render.Side
import com.otgprint.app.render.Source
import com.otgprint.app.render.parsePages
import com.otgprint.app.render.planJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val background = Executors.newSingleThreadExecutor()

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshPrinter()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            // Start from the choices used last time; a printer's own choices replace them once it is plugged in.
            if (AppState.printer == null && AppState.document == null) {
                SavedSettings.load(applicationContext, SavedSettings.LAST)
                AppState.driverOverride = null
            }
            if (AppState.document == null) background.execute { PrintDocument.clearCache(applicationContext) }
            Updater.check(applicationContext, byUser = false)
            handleIntent(intent)
        }
        setContent { AppTheme { App(onOpen = ::openDocument) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AppState.visible = true
        Notifier.clearResult(this)
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(PrintController.ACTION_USB_PERMISSION)
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        refreshPrinter()
    }

    override fun onStop() {
        super.onStop()
        AppState.visible = false
        unregisterReceiver(usbReceiver)
    }

    private fun refreshPrinter() {
        background.execute { runCatching { PrintController.refreshPrinter(applicationContext) } }
    }

    /** Picks up a file that another app shared with us or asked us to open. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val testBuild = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        when (if (testBuild) intent.getStringExtra("show") else null) {
            // Test builds: look at these screens without the printer on the cable.
            "care" -> { AppState.driverOverride = "epson-escpr"; AppState.screen = Screen.CARE; return }
            "scan" -> { AppState.screen = Screen.SCAN; return }
            "guide" -> { AppState.intro = Intro.GUIDE; return }
            "splash" -> { AppState.intro = Intro.SPLASH; return }
        }
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(extraStream(intent))
            Intent.ACTION_SEND_MULTIPLE -> extraStreams(intent)
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val dump = if (debuggable) intent.getStringExtra("dump") else null
        if (dump == null) {
            if (debuggable && intent.getBooleanExtra("scan", false)) {
                // Test builds: treat the picture as a camera shot of a page.
                background.execute {
                    runCatching {
                        val file = workFile(applicationContext, "cam")
                        contentResolver.openInputStream(uris.first())!!.use { src -> file.outputStream().use { src.copyTo(it) } }
                        AppState.editor = scanSession(file, append = false)
                    }
                }
                return
            }
            // "append" is for test builds: it adds to the open document, like the Add files button.
            openDocument(uris, intent.type, debuggable && intent.getBooleanExtra("append", false))
        } else {
            // Test builds only: write the print job for the named driver to a file, no printer needed.
            openDocument(uris, intent.type, false) { doc ->
                val driver = Drivers.byId(dump) ?: return@openDocument
                val options = PrintOptions(
                    driver.papers.first(), photo = intent.getBooleanExtra("photo", false),
                    tonerSave = intent.getBooleanExtra("toner", false), density = intent.getIntExtra("density", 3),
                )
                val perSheet = intent.getIntExtra("nup", 1)
                val twoSided = intent.getBooleanExtra("duplex", false)
                val plan = planJob((0 until doc.pageCount).toList(), perSheet, twoSided, driver.secondSideReversed, false)
                AppState.pendingSecond = plan.second?.let { SecondPass(doc, it, perSheet, driver, options, AppState.fit) }
                PrintController.start(
                    applicationContext, doc, plan.first, perSheet, driver, options, AppState.fit,
                    debugFile = java.io.File(filesDir, "dump_$dump.prn"),
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extraStream(intent: Intent): Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun extraStreams(intent: Intent): List<Uri> =
        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()

    /** Opens the files as a new document, or with [append] adds them to the one that is open. */
    private fun openDocument(uris: List<Uri>, mime: String?, append: Boolean, then: (PrintDocument) -> Unit = {}) {
        if (AppState.job != null) return
        AppState.loading = true
        AppState.loadError = null
        background.execute {
            try {
                val old = AppState.document
                val adding = append && old != null
                val doc = if (adding) old!!.plus(PrintDocument.openSources(applicationContext, uris, mime))
                else PrintDocument.open(applicationContext, uris, mime)
                // Page numbers mean something else once the files change.
                AppState.pagesText = ""
                if (!adding) {
                    AppState.previewPage = 0
                    AppState.perSheet = 1
                    AppState.twoSided = false
                    AppState.moreOptions = false
                }
                AppState.document = doc
                AppState.screen = Screen.PREVIEW
                if (!adding) old?.close()
                then(doc)
            } catch (e: Throwable) {
                AppState.loadError = e.message ?: "The file could not be opened."
            } finally {
                AppState.loading = false
            }
        }
    }
}

private val Ready = Color(0xFF2E9E5B)
private val Waiting = Color(0xFFE0A100)

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val activity = LocalContext.current as? ComponentActivity
    DisposableEffect(dark) {
        val clear = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        activity?.enableEdgeToEdge(style, style)
        onDispose {}
    }
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFF8AB4F0), onPrimary = Color(0xFF0B2545),
        primaryContainer = Color(0xFF253A57), onPrimaryContainer = Color(0xFFD6E4F8),
        secondaryContainer = Color(0xFF253A57), onSecondaryContainer = Color(0xFFD6E4F8),
        background = Color(0xFF0F1318), onBackground = Color(0xFFE6EAF0),
        surface = Color(0xFF0F1318), onSurface = Color(0xFFE6EAF0),
        surfaceVariant = Color(0xFF1B2129), onSurfaceVariant = Color(0xFFA6B0BF),
        surfaceContainerLowest = Color(0xFF0B0E12), surfaceContainerLow = Color(0xFF151A21),
        surfaceContainer = Color(0xFF1B2129), surfaceContainerHigh = Color(0xFF232A34),
        surfaceContainerHighest = Color(0xFF2C3440),
        outline = Color(0xFF6B7686), outlineVariant = Color(0xFF2E3742),
    ) else lightColorScheme(
        primary = Color(0xFF1E5AA8), onPrimary = Color.White,
        primaryContainer = Color(0xFFD9E6F7), onPrimaryContainer = Color(0xFF0F2F5C),
        secondaryContainer = Color(0xFFD9E6F7), onSecondaryContainer = Color(0xFF0F2F5C),
        background = Color(0xFFF6F7FB), onBackground = Color(0xFF161B22),
        surface = Color(0xFFF6F7FB), onSurface = Color(0xFF161B22),
        surfaceVariant = Color(0xFFE9EDF4), onSurfaceVariant = Color(0xFF55606F),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F2F7),
        surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFE9EDF4),
        surfaceContainerHighest = Color(0xFFE1E6EE),
        outline = Color(0xFF8E98A8), outlineVariant = Color(0xFFD5DBE4),
    )
    MaterialTheme(colorScheme = colors, content = content)
}

private enum class Stage { HOME, PREVIEW, LAYOUT, CARE, SCAN, EDIT, JOB }

/** The editor for a photo of a paper page: corners on the page, photocopy look, then into the job. */
internal fun scanSession(file: java.io.File, append: Boolean) = EditorSession(
    "Straighten the page", file, null, findPage = true, photocopyLook = true,
    onCancel = { file.delete() },
    onDone = { result, edit -> AppState.add(listOf(PrintDocument.picture("Camera copy", result, file, edit)), append) },
)

/** The editor for a picture that is already in the job. */
private fun editSession(document: PrintDocument, source: Source) = EditorSession(
    "Edit photo", source.original, source.edit,
    // A camera copy keeps its page tools; an ordinary photo starts as a plain crop.
    findPage = source.edit?.free == true, photocopyLook = source.edit?.document == true,
    onDone = { result, edit: PhotoEdit ->
        val current = AppState.document
        if (current != null && current.sources.any { it === source }) {
            AppState.document = current.replaced(source, PrintDocument.picture(source.name, result, source.original, edit))
        } else result.delete()
    },
)

/** The three steps of the app: pick something, check it and its settings, watch it print. */
@Composable
private fun App(onOpen: (List<Uri>, String?, Boolean) -> Unit) {
    val context = LocalContext.current
    val stage = when {
        AppState.job != null -> Stage.JOB
        AppState.editor != null -> Stage.EDIT
        AppState.screen == Screen.LAYOUT -> Stage.LAYOUT
        AppState.screen == Screen.CARE -> Stage.CARE
        AppState.screen == Screen.SCAN -> Stage.SCAN
        AppState.screen == Screen.PREVIEW && AppState.document != null -> Stage.PREVIEW
        else -> Stage.HOME
    }

    // Remember the choices as they are made, for this printer and as the starting point next time.
    val printerKey = SavedSettings.keyFor(AppState.printer)
    LaunchedEffect(
        AppState.paperId, AppState.color, AppState.photo, AppState.fill, AppState.driverOverride, printerKey,
        AppState.tonerSave, AppState.density, AppState.flipReverse, AppState.flipTurn,
    ) {
        SavedSettings.save(context, SavedSettings.LAST)
        printerKey?.let { SavedSettings.save(context, it) }
    }

    val turningOver = AppState.job is JobState.Finished && AppState.pendingSecond != null
    KeepScreenOn(AppState.job is JobState.Running || turningOver)
    BackHandler(enabled = stage != Stage.HOME) {
        when {
            // These two need a deliberate choice on screen, not a stray Back.
            AppState.job is JobState.Running || turningOver -> {}
            AppState.job != null -> closeJob(home = false)
            AppState.editor != null -> AppState.editor?.let { AppState.editor = null; it.onCancel() }
            // A scan cannot be left half way; it has its own Stop button.
            AppState.screen == Screen.SCAN && Scanning.running -> {}
            else -> AppState.screen = Screen.HOME
        }
    }

    // First ever start: the guide. Every later start: the short opening screen. Never in front of a running job.
    if (AppState.intro == Intro.UNSET) {
        AppState.intro = when {
            AppState.job != null -> Intro.DONE
            SavedSettings.flag(context, "guideSeen") -> Intro.SPLASH
            else -> Intro.GUIDE
        }
    }
    if (AppState.intro != Intro.DONE && AppState.job == null) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (AppState.intro == Intro.GUIDE) GuideScreen(onDone = {
                SavedSettings.setFlag(context, "guideSeen")
                AppState.intro = Intro.DONE
            }) else SplashScreen(onDone = { AppState.intro = Intro.DONE })
        }
        return
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Crossfade(stage, label = "stage") { shown ->
            when (shown) {
                Stage.HOME -> HomeScreen(onOpen)
                Stage.PREVIEW -> PreviewScreen(onOpen)
                Stage.LAYOUT -> LayoutScreen()
                Stage.CARE -> CareScreen()
                Stage.SCAN -> ScanScreen()
                Stage.EDIT -> AppState.editor?.let { EditorScreen(it) }
                Stage.JOB -> JobScreen()
            }
        }
    }
}

/** Leaves the printing step, forgetting any second side that was still waiting. */
private fun closeJob(home: Boolean) {
    AppState.pendingSecond = null
    if (home) AppState.screen = Screen.HOME
    AppState.job = null
}

@Composable
internal fun KeepScreenOn(on: Boolean) {
    val activity = LocalContext.current as? ComponentActivity ?: return
    DisposableEffect(on) {
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

// ---------------------------------------------------------------- Step 1: home

@Composable
private fun HomeScreen(onOpen: (List<Uri>, String?, Boolean) -> Unit) {
    val context = LocalContext.current
    val document = AppState.document
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onOpen(listOf(uri), "application/pdf", false)
    }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onOpen(uris, "image/*", false)
    }

    val shootPage = rememberCamera { AppState.editor = scanSession(it, append = false) }

    Scaffold(containerColor = Color.Transparent) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LogoMark(Modifier.size(36.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("PulKom Print", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                }
                Text(
                    "Mobile Printing Made Simple",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            UpdateCard()

            PrinterCard(AppState.printer, onAllow = { PrintController.requestPermission(context) })

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("What do you want to print?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PickTile(R.drawable.ic_document, "PDF file", "From your files", !AppState.loading, Modifier.weight(1f)) {
                        pickPdf.launch(arrayOf("application/pdf"))
                    }
                    PickTile(R.drawable.ic_photo, "Photos", "One or many", !AppState.loading, Modifier.weight(1f)) {
                        pickPhotos.launch(arrayOf("image/*"))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PickTile(R.drawable.ic_camera, "Camera copy", "Photograph a paper", !AppState.loading, Modifier.weight(1f)) {
                        AppState.loadError = null
                        shootPage()
                    }
                    PickTile(R.drawable.ic_id, "ID and passport", "Real-size photos", !AppState.loading, Modifier.weight(1f)) {
                        AppState.loadError = null
                        AppState.screen = Screen.LAYOUT
                    }
                }
                if (AppState.printer?.scanner != null) {
                    PickTile(R.drawable.ic_scan, "Scan with the printer", "Use its glass to scan or photocopy", !AppState.loading, Modifier.fillMaxWidth()) {
                        AppState.loadError = null
                        AppState.screen = Screen.SCAN
                    }
                }
                if (AppState.loading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Opening…")
                    }
                }
                AppState.loadError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }

            if (document != null && !AppState.loading) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Already open", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Card(
                        onClick = { AppState.screen = Screen.PREVIEW },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(document.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    pageCountText(document.pageCount) + "  ·  Tap to continue",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                        }
                    }
                }
            }

            Text(
                "Tip: in any other app, tap Share and pick PulKom Print.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            VersionLine()
        }
    }
}

private fun pageCountText(count: Int) = "$count ${if (count == 1) "page" else "pages"}"

@Composable
private fun PrinterCard(printer: PrinterState?, onAllow: () -> Unit) {
    val context = LocalContext.current
    var showDetails by remember { mutableStateOf(false) }
    val ready = printer?.allowed == true
    val unknown = ready && printer?.detected == null && AppState.driverOverride == null
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerLowest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_printer), contentDescription = null,
                        tint = if (printer == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        printer?.label ?: "No printer connected",
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (printer != null) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(if (ready && !unknown) Ready else Waiting))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            when {
                                printer == null -> "Switch it on and plug it into the phone with the OTG cable."
                                !printer.allowed -> "Connected. It needs your permission."
                                unknown -> "Model not recognised. Pick a printer type to try it."
                                else -> "Ready to print"
                            },
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (printer != null && !printer.allowed) {
                Button(onClick = onAllow, modifier = Modifier.fillMaxWidth()) { Text("Allow access") }
            }
            if (printer != null) {
                SettingRow("Printer type") { PrinterTypeChoice(printer) }
            }
            if (ready) {
                TextButton(onClick = { showDetails = true }, modifier = Modifier.align(Alignment.End)) { Text("Printer details") }
            }
            if (ready && AppState.driver.careActions.isNotEmpty()) {
                OutlinedButton(onClick = { AppState.care = null; AppState.screen = Screen.CARE }, modifier = Modifier.fillMaxWidth()) {
                    Text("Printer care: nozzle check and cleaning")
                }
            }
        }
    }
    if (showDetails && printer != null) PrinterDetails(printer) { showDetails = false }
}

/** What the printer says about itself, with a way to send it on: this is what is needed to add a new model. */
@Composable
private fun PrinterDetails(printer: PrinterState, onClose: () -> Unit) {
    val context = LocalContext.current
    val text = printer.details()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Printer details") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (printer.detected != null) "This printer is supported."
                    else "This model is not supported yet. Send these details to whoever built the app for you, so it can be added.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                runCatching { context.startActivity(Intent.createChooser(send, "Send printer details")) }
            }) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun PrinterTypeChoice(printer: PrinterState?) {
    val auto = printer?.detected
    Choice(
        current = AppState.driverOverride?.let { Drivers.byId(it)?.name }
            ?: if (auto != null) "Auto: ${auto.name}" else AppState.driver.name,
        options = listOf("Auto-detect") + Drivers.all.map { it.name },
        onPick = { i ->
            AppState.driverOverride = if (i == 0) null else Drivers.all[i - 1].id
            if (AppState.driver.papers.none { it.id == AppState.paperId }) AppState.paperId = AppState.driver.papers.first().id
        },
    )
}

@Composable
private fun PickTile(icon: Int, title: String, subtitle: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick, enabled = enabled, modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary) }
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- Step 2: preview and settings

@Composable
private fun PreviewScreen(onOpen: (List<Uri>, String?, Boolean) -> Unit) {
    val context = LocalContext.current
    val document = AppState.document ?: return
    val printer = AppState.printer
    val driver = AppState.driver
    val paper = driver.papers.firstOrNull { it.id == AppState.paperId } ?: driver.papers.first()
    val pages = parsePages(AppState.pagesText, document.pageCount)
    val plan = pages?.let {
        planJob(it, AppState.perSheet, AppState.twoSided, AppState.flipReverse ?: driver.secondSideReversed, AppState.flipTurn)
    }
    val canPrint = plan != null && printer?.allowed == true && !AppState.loading
    val addFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onOpen(uris, null, true)
    }
    val shootPage = rememberCamera { AppState.editor = scanSession(it, append = true) }

    fun print() {
        val ready = plan ?: return
        val options = PrintOptions(paper, AppState.copies, AppState.color, AppState.photo, AppState.tonerSave, AppState.density)
        AppState.pendingSecond = ready.second?.let { SecondPass(document, it, AppState.perSheet, driver, options, AppState.fit) }
        PrintController.start(context, document, ready.first, AppState.perSheet, driver, options, AppState.fit)
    }
    // Printing goes ahead whatever the answer: notifications only matter once the user leaves the app.
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { print() }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { AppState.screen = Screen.HOME }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(document.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            pageCountText(document.pageCount),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 8.dp) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(8.dp).clip(CircleShape).background(
                                if (printer?.allowed == true) Ready else if (printer != null) Waiting else MaterialTheme.colorScheme.outline
                            )
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                printer == null -> "No printer connected. Plug it in with the OTG cable."
                                !printer.allowed -> "${printer.label} needs your permission."
                                pages == null -> "Check the page numbers."
                                else -> printer.label
                            },
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (printer != null && !printer.allowed) {
                        Button(onClick = { PrintController.requestPermission(context) }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                            Text("Allow printer access")
                        }
                    } else {
                        Button(
                            onClick = {
                                val permission = android.Manifest.permission.POST_NOTIFICATIONS
                                if (android.os.Build.VERSION.SDK_INT >= 33 && !SavedSettings.flag(context, "askedNotify") &&
                                    ContextCompat.checkSelfPermission(context, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                ) {
                                    SavedSettings.setFlag(context, "askedNotify")
                                    askToNotify.launch(permission)
                                } else print()
                            },
                            enabled = canPrint,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                        ) {
                            val sheets = (plan?.sheets ?: 0) * AppState.copies
                            Icon(painterResource(R.drawable.ic_printer), contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (!canPrint) "Print"
                                else "Print $sheets ${if (sheets == 1) "sheet" else "sheets"}" + if (plan?.second != null) ", both sides" else ""
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Preview(document)
            FilesCard(document, onAdd = { addFiles.launch(arrayOf("application/pdf", "image/*")) }, onCamera = shootPage)
            SettingsCard(document)
        }
    }
}

@Composable
private fun Preview(document: PrintDocument) {
    val driver = AppState.driver
    val paper = driver.papers.firstOrNull { it.id == AppState.paperId } ?: driver.papers.first()
    // Every side of the job in reading order, whichever way round the printer gets them.
    val chosen = parsePages(AppState.pagesText, document.pageCount) ?: (0 until document.pageCount).toList()
    val perSheet = AppState.perSheet
    val sides = chosen.chunked(perSheet)
    val page = AppState.previewPage.coerceIn(0, sides.size - 1)
    val side = Side(sides[page])
    val fit = AppState.fit
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(document, side, perSheet, driver.id, paper.id, fit) {
        failed = false
        val result = withContext(Dispatchers.Default) {
            runCatching { document.preview(side, perSheet, driver.rasterSpec(paper), fit, 720) }.getOrNull()
        }
        if (result == null) failed = true else bitmap = result
    }

    val grey = !driver.supportsColor || !AppState.color
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // The sheet stays white in dark mode too: it shows the paper.
        Box(
            Modifier.fillMaxWidth(0.72f).aspectRatio((paper.widthMm / paper.heightMm).toFloat())
                .background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant),
            contentAlignment = Alignment.Center,
        ) {
            val b = bitmap
            when {
                failed -> Text("This page could not be shown.", color = Color(0xFFB3261E), textAlign = TextAlign.Center)
                b == null -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                else -> Image(
                    b.asImageBitmap(), contentDescription = "Preview ${page + 1} of ${sides.size}",
                    contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                    colorFilter = if (grey) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null,
                )
            }
        }
        if (sides.size > 1) {
            val unit = if (AppState.twoSided) "Side" else if (perSheet > 1) "Sheet" else "Page"
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { AppState.previewPage = page - 1 }, enabled = page > 0) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page")
                }
                Text("$unit ${page + 1} of ${sides.size}", style = MaterialTheme.typography.bodyMedium)
                IconButton(onClick = { AppState.previewPage = page + 1 }, enabled = page < sides.size - 1) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page")
                }
            }
        }
    }
}

/** The files in the job: add more, change their order, take one out. */
@Composable
private fun FilesCard(document: PrintDocument, onAdd: () -> Unit, onCamera: () -> Unit) {
    fun show(next: PrintDocument?) {
        AppState.pagesText = ""
        AppState.previewPage = 0
        AppState.document = next
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (document.sources.size == 1) "1 file" else "${document.sources.size} files, printed in this order",
                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onCamera, enabled = !AppState.loading) {
                    Icon(painterResource(R.drawable.ic_camera), contentDescription = "Add a camera copy", tint = MaterialTheme.colorScheme.primary)
                }
                TextButton(onClick = onAdd, enabled = !AppState.loading) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add files")
                }
            }
            if (document.sources.size > 1) {
                document.sources.forEachIndexed { i, source ->
                    FileRow(
                        i + 1, source,
                        onEdit = if (source.editable) ({ AppState.editor = editSession(document, source) }) else null,
                        onUp = if (i > 0) ({ show(document.moved(i, i - 1)) }) else null,
                        onDown = if (i < document.sources.size - 1) ({ show(document.moved(i, i + 1)) }) else null,
                        onRemove = { show(document.without(source)) },
                    )
                }
            } else {
                val only = document.sources[0]
                if (only.editable) {
                    OutlinedButton(onClick = { AppState.editor = editSession(document, only) }) {
                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Crop, turn or brighten")
                    }
                }
                Text(
                    "Add more PDFs or photos to print them together.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            if (AppState.loading) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Adding…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            AppState.loadError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = 8.dp)) }
        }
    }
}

@Composable
private fun FileRow(
    number: Int, source: Source, onEdit: (() -> Unit)?, onUp: (() -> Unit)?, onDown: (() -> Unit)?, onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$number", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(source.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (source.isPdf) pageCountText(source.pageCount) else if (source.editable) "Photo" else "Ready-made sheet",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onEdit != null) IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "Edit ${source.name}") }
        IconButton(onClick = { onUp?.invoke() }, enabled = onUp != null) {
            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move ${source.name} up")
        }
        IconButton(onClick = { onDown?.invoke() }, enabled = onDown != null) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move ${source.name} down")
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = "Remove ${source.name}") }
    }
}

@Composable
private fun SettingsCard(document: PrintDocument) {
    val driver = AppState.driver
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingRow("Copies") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { AppState.copies-- }, enabled = AppState.copies > 1) {
                        Text("−", style = MaterialTheme.typography.titleLarge)
                    }
                    Text(
                        "${AppState.copies}", Modifier.width(44.dp),
                        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    )
                    FilledTonalIconButton(onClick = { AppState.copies++ }, enabled = AppState.copies < 99) {
                        Text("+", style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
            SettingRow("Paper") {
                val paper = driver.papers.firstOrNull { it.id == AppState.paperId } ?: driver.papers.first()
                Choice(paper.label, driver.papers.map { it.label }) { AppState.paperId = driver.papers[it].id }
            }
            if (driver.supportsColor) {
                LabeledBlock("Colour") {
                    TwoChips("Colour", "Black & white", AppState.color) { AppState.color = it }
                }
            } else {
                LabeledBlock("Best for") {
                    TwoChips("Text", "Photos", !AppState.photo) { AppState.photo = !it }
                }
            }
            LabeledBlock("Pages on one sheet") {
                val counts = listOf(1, 2, 4)
                Chips(counts.map { "$it" }, counts.indexOf(AppState.perSheet)) {
                    AppState.perSheet = counts[it]
                    AppState.previewPage = 0
                }
            }
            Column {
                SettingRow("Print on both sides") {
                    Switch(checked = AppState.twoSided, onCheckedChange = { AppState.twoSided = it })
                }
                if (AppState.twoSided) {
                    Text(
                        "One side prints first. Then the app shows you how to put the sheets back for the other side.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            TextButton(
                onClick = { AppState.moreOptions = !AppState.moreOptions },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (AppState.moreOptions) "Fewer options" else "More options")
                Spacer(Modifier.width(4.dp))
                Icon(
                    if (AppState.moreOptions) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                )
            }
            AnimatedVisibility(AppState.moreOptions) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (document.pageCount > 1) {
                        val bad = parsePages(AppState.pagesText, document.pageCount) == null
                        OutlinedTextField(
                            value = AppState.pagesText,
                            onValueChange = { text -> AppState.pagesText = text.filter { it.isDigit() || it == '-' || it == ',' || it == ' ' } },
                            label = { Text("Pages") },
                            placeholder = { Text("All pages") },
                            supportingText = {
                                Text(if (bad) "Use numbers from 1 to ${document.pageCount}, like 1-3, 5" else "Leave empty for all, or type like 1-3, 5")
                            },
                            isError = bad,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    LabeledBlock("Size on paper") {
                        TwoChips("Fit whole page", "Fill the paper", !AppState.fill) { AppState.fill = !it }
                    }
                    if (driver.hasTonerOptions) {
                        SettingRow("Save toner") {
                            Switch(checked = AppState.tonerSave, onCheckedChange = { AppState.tonerSave = it })
                        }
                        LabeledBlock("Darkness (1 lightest, 5 darkest)") {
                            Chips((1..5).map { "$it" }, AppState.density - 1) { AppState.density = it + 1 }
                        }
                    }
                    if (AppState.twoSided) {
                        LabeledBlock("If the second side comes out wrong") {
                            val reversed = AppState.flipReverse ?: driver.secondSideReversed
                            Text(
                                "Backs on the wrong sheets? Change the order.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TwoChips("Last sheet first", "First sheet first", reversed) { AppState.flipReverse = it }
                        }
                        SettingRow("Backs upside down? Turn them") {
                            Switch(checked = AppState.flipTurn, onCheckedChange = { AppState.flipTurn = it })
                        }
                    }
                    SettingRow("Printer type") { PrinterTypeChoice(AppState.printer) }
                }
            }
        }
    }
}

/** A setting on one line: its name on the left, its control on the right. */
@Composable
internal fun SettingRow(label: String, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        content()
    }
}

/** A setting whose control needs the full width: its name above, its control below. */
@Composable
internal fun LabeledBlock(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        content()
    }
}

@Composable
internal fun TwoChips(first: String, second: String, firstSelected: Boolean, onPick: (Boolean) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = firstSelected, onClick = { onPick(true) }, label = { Text(first) })
        FilterChip(selected = !firstSelected, onClick = { onPick(false) }, label = { Text(second) })
    }
}

@Composable
internal fun Chips(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, label ->
            FilterChip(selected = i == selected, onClick = { onPick(i) }, label = { Text(label) })
        }
    }
}

@Composable
private fun Choice(current: String, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { open = false; onPick(i) })
            }
        }
    }
}

// ---------------------------------------------------------------- Step 3: printing and its result

@Composable
private fun JobScreen() {
    val job = AppState.job ?: return
    val second = AppState.pendingSecond
    if (job is JobState.Finished && second != null) {
        TurnOverScreen(second)
        return
    }
    Scaffold(containerColor = Color.Transparent) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            when (job) {
                is JobState.Running -> {
                    val progress = ((job.sheet + job.fraction) / job.sheets.coerceAtLeast(1)).coerceIn(0f, 1f)
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            progress = { progress }, modifier = Modifier.size(148.dp), strokeWidth = 10.dp,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        )
                        Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(28.dp))
                    JobText(
                        if (job.cancelling) "Cancelling…" else "Printing",
                        "Sheet ${(job.sheet + 1).coerceAtMost(job.sheets)} of ${job.sheets}\nYou can use other apps meanwhile. Keep the cable connected.",
                    )
                    job.notice?.let { NoticeCard(it) }
                }
                is JobState.Finished -> {
                    Badge(Icons.Filled.Check, Ready)
                    JobText(
                        "Sent to printer",
                        "${job.sheets} ${if (job.sheets == 1) "sheet has" else "sheets have"} been sent. " +
                            "The printer may need a little while to finish. Keep the cable connected until it stops.",
                    )
                    job.notice?.let { NoticeCard(it) }
                }
                is JobState.Failed -> {
                    Badge(Icons.Filled.Warning, MaterialTheme.colorScheme.error)
                    JobText("Printing failed", job.message)
                }
                JobState.Cancelled -> {
                    Badge(Icons.Filled.Close, MaterialTheme.colorScheme.onSurfaceVariant)
                    JobText("Printing cancelled", "Pages already sent to the printer may still come out.")
                }
            }
            Spacer(Modifier.weight(1f))
            when (job) {
                is JobState.Running -> OutlinedButton(
                    onClick = { PrintController.cancel() }, enabled = !job.cancelling,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Cancel printing") }
                is JobState.Finished -> {
                    Button(
                        onClick = { closeJob(home = true) },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) { Text("Print something else") }
                    TextButton(onClick = { closeJob(home = false) }, modifier = Modifier.fillMaxWidth()) { Text("Print this again") }
                }
                else -> {
                    Button(onClick = { closeJob(home = false) }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Back to preview") }
                    TextButton(onClick = { closeJob(home = true) }, modifier = Modifier.fillMaxWidth()) { Text("Start over") }
                }
            }
        }
    }
}

/** Between the two sides of a two-sided job: how to put the sheets back, then go on. */
@Composable
private fun TurnOverScreen(second: SecondPass) {
    val context = LocalContext.current
    val printerReady = AppState.printer?.allowed == true
    Scaffold(containerColor = Color.Transparent) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("First side done", style = MaterialTheme.typography.titleMedium, color = Ready)
                Text("Now turn the sheets over", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                second.driver.flipSteps.forEachIndexed { i, step ->
                    Row {
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) { Text("${i + 1}", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                        Spacer(Modifier.width(14.dp))
                        Text(step, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    }
                }
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Text(
                        "First time? Try a 4-page file before a long one. If the backs land on the wrong sheets or " +
                            "upside down, fix it under More options and it stays fixed for this printer.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
            if (!printerReady) {
                Text(
                    "The printer is not connected. Plug it in to go on.",
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            Button(
                onClick = {
                    AppState.pendingSecond = null
                    PrintController.start(context, second.document, second.sides, second.perSheet, second.driver, second.options, second.fit)
                },
                enabled = printerReady,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Sheets are back in. Print the other side") }
            TextButton(onClick = { closeJob(home = false) }, modifier = Modifier.fillMaxWidth()) { Text("Stop here, leave the backs blank") }
        }
    }
}

/** Something the printer wants from the user, shown where it cannot be missed. */
@Composable
private fun NoticeCard(text: String) {
    Spacer(Modifier.height(20.dp))
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

@Composable
private fun Badge(icon: ImageVector, color: Color) {
    Box(
        Modifier.size(96.dp).clip(CircleShape).background(color.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(48.dp)) }
    Spacer(Modifier.height(28.dp))
}

@Composable
private fun JobText(title: String, message: String) {
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    Spacer(Modifier.height(8.dp))
    Text(
        message, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}
