package com.otgprint.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.otgprint.app.core.CareAction
import com.otgprint.app.core.DeviceInfo
import com.otgprint.app.core.Drivers
import com.otgprint.app.core.JobControl
import com.otgprint.app.core.PrintCancelledException
import com.otgprint.app.core.PrintOptions
import com.otgprint.app.core.PrinterDriver
import com.otgprint.app.core.StatusReader
import com.otgprint.app.core.Trouble
import com.otgprint.app.render.Fit
import com.otgprint.app.render.PrintDocument
import com.otgprint.app.render.Side
import com.otgprint.app.usb.ScannerCandidate
import com.otgprint.app.usb.UsbScanners
import com.otgprint.app.usb.PrinterCandidate
import com.otgprint.app.usb.PrinterPort
import com.otgprint.app.usb.UsbPrinters
import java.io.BufferedOutputStream

/** What the screen knows about the printer on the cable. */
data class PrinterState(
    val candidate: PrinterCandidate,
    val label: String,
    val allowed: Boolean,
    /** Read from the printer once access is allowed. */
    val info: DeviceInfo?,
    val detected: PrinterDriver?,
    /** The printer's flatbed scanner, if it has one this app can use. */
    val scanner: ScannerCandidate? = null,
) {
    /** Everything the printer says about itself, as text someone can send to get a new model supported. */
    fun details(): String = buildString {
        val d = candidate.device
        appendLine("Printer: $label")
        appendLine("USB id: %04x:%04x".format(d.vendorId, d.productId))
        appendLine("Maker: ${info?.maker?.ifEmpty { "-" } ?: "-"}")
        appendLine("Model: ${info?.model?.ifEmpty { "-" } ?: "-"}")
        appendLine("Languages: ${info?.commands?.ifEmpty { "not stated" } ?: "not read yet"}")
        appendLine("Recognised as: ${detected?.name ?: "not recognised"}")
        append("Scanner: ${if (scanner != null) "yes" else "no"}")
    }
}

sealed interface JobState {
    /** [notice] is something the printer wants from the user while the job waits, such as paper. */
    data class Running(
        val sheet: Int, val sheets: Int, val fraction: Float, val cancelling: Boolean, val notice: String? = null,
    ) : JobState
    data class Finished(val sheets: Int, val notice: String? = null) : JobState
    data class Failed(val message: String) : JobState
    data object Cancelled : JobState
}

/** Everything the user has chosen. Lives for as long as the app process does. */
object AppState {
    var document by mutableStateOf<PrintDocument?>(null)
    var loading by mutableStateOf(false)
    var loadError by mutableStateOf<String?>(null)

    var printer by mutableStateOf<PrinterState?>(null)
    var driverOverride by mutableStateOf<String?>(null)

    var paperId by mutableStateOf("a4")
    var copies by mutableIntStateOf(1)
    var pagesText by mutableStateOf("")
    var color by mutableStateOf(true)
    var photo by mutableStateOf(false)
    var fill by mutableStateOf(false)
    /** Which side of the job the preview shows. */
    var previewPage by mutableIntStateOf(0)

    var perSheet by mutableIntStateOf(1)
    var twoSided by mutableStateOf(false)
    /** Second-side order picked by hand; null leaves it to the printer type. */
    var flipReverse by mutableStateOf<Boolean?>(null)
    var flipTurn by mutableStateOf(false)
    var tonerSave by mutableStateOf(false)
    var density by mutableIntStateOf(3)

    /** The backs of a two-sided job, waiting for the user to turn the sheets over. */
    var pendingSecond by mutableStateOf<SecondPass?>(null)

    var job by mutableStateOf<JobState?>(null)

    /** Which step of the app is showing. Printing takes over the screen whenever a job exists. */
    var screen by mutableStateOf(Screen.HOME)
    var moreOptions by mutableStateOf(false)

    /** True while the app's screen is showing; results are only announced by notification when it is not. */
    @Volatile
    var visible = false

    var intro by mutableStateOf(Intro.UNSET)

    /** A maintenance action in progress or just finished, for the printer care screen. */
    var care by mutableStateOf<CareState?>(null)

    /** The picture editor, when it is open. It covers whatever screen started it. */
    var editor by mutableStateOf<EditorSession?>(null)

    // The ID and passport photo screen.
    var layoutCard by mutableStateOf(false)
    var photoSize by mutableIntStateOf(0)
    var photoCount by mutableIntStateOf(1)
    var cardFront by mutableStateOf<java.io.File?>(null)
    var cardBack by mutableStateOf<java.io.File?>(null)

    val paper: com.otgprint.app.core.Paper
        get() = driver.papers.firstOrNull { it.id == paperId } ?: driver.papers.first()

    /** Shows [doc], made of files no other document uses, in place of whatever was open. */
    fun open(doc: PrintDocument) {
        val old = document
        pagesText = ""
        previewPage = 0
        perSheet = 1
        twoSided = false
        moreOptions = false
        document = doc
        screen = Screen.PREVIEW
        old?.close()
    }

    /** Adds [sources] to the open document, or opens them as a new one. */
    fun add(sources: List<com.otgprint.app.render.Source>, append: Boolean) {
        val old = document
        if (append && old != null) {
            pagesText = ""
            document = old.plus(sources)
            screen = Screen.PREVIEW
        } else open(PrintDocument.of(sources))
    }

    /** The driver that will be used: the user's pick, else what the printer reported, else the first. */
    val driver: PrinterDriver
        get() = driverOverride?.let(Drivers::byId) ?: printer?.detected ?: Drivers.all.first()

    val fit: Fit get() = if (fill) Fit.FILL else Fit.FIT
}

/** For work that must finish whichever screen is showing. */
val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

/** What the app shows before its own screens: the first-time guide, or the short opening screen. */
enum class Intro { UNSET, GUIDE, SPLASH, DONE }

enum class Screen { HOME, PREVIEW, LAYOUT, CARE, SCAN }

class CareState(val title: String, val running: Boolean, val message: String, val failed: Boolean = false)

/**
 * One visit to the picture editor. [shape] (width / height) locks the crop to that shape;
 * [findPage] starts with the corners on the sheet of paper in the photo.
 */
class EditorSession(
    val title: String,
    val original: java.io.File,
    val start: com.otgprint.app.render.PhotoEdit?,
    val shape: Float? = null,
    val findPage: Boolean = false,
    val photocopyLook: Boolean = false,
    val onCancel: () -> Unit = {},
    val onDone: (java.io.File, com.otgprint.app.render.PhotoEdit) -> Unit,
)

class SecondPass(
    val document: PrintDocument, val sides: List<Side>, val perSheet: Int,
    val driver: PrinterDriver, val options: PrintOptions, val fit: Fit,
)

/**
 * Remembers the choices that belong to a printer (paper, colour, ...), so plugging the same
 * printer in again brings them back. "last" holds the most recent choices for any printer.
 */
object SavedSettings {
    const val LAST = "last"

    fun keyFor(printer: PrinterState?): String? =
        printer?.let { "usb-%04x-%04x".format(it.candidate.device.vendorId, it.candidate.device.productId) }

    /** One-off facts, such as "already asked about notifications". */
    fun flag(context: Context, name: String) = prefs(context).getBoolean("flag.$name", false)
    fun setFlag(context: Context, name: String) = prefs(context).edit().putBoolean("flag.$name", true).apply()

    private fun prefs(context: Context) = context.getSharedPreferences("print_settings", Context.MODE_PRIVATE)

    /** Puts the saved choices for [key] into [AppState]. Returns false if nothing was saved. */
    fun load(context: Context, key: String): Boolean {
        val p = prefs(context)
        if (!p.contains("$key.paper")) return false
        AppState.paperId = p.getString("$key.paper", "a4") ?: "a4"
        AppState.color = p.getBoolean("$key.color", true)
        AppState.photo = p.getBoolean("$key.photo", false)
        AppState.fill = p.getBoolean("$key.fill", false)
        AppState.driverOverride = p.getString("$key.driver", null)
        AppState.tonerSave = p.getBoolean("$key.tonerSave", false)
        AppState.density = p.getInt("$key.density", 3)
        AppState.flipReverse = when (p.getInt("$key.flipReverse", -1)) { 0 -> false; 1 -> true; else -> null }
        AppState.flipTurn = p.getBoolean("$key.flipTurn", false)
        return true
    }

    fun save(context: Context, key: String) {
        prefs(context).edit()
            .putString("$key.paper", AppState.paperId)
            .putBoolean("$key.color", AppState.color)
            .putBoolean("$key.photo", AppState.photo)
            .putBoolean("$key.fill", AppState.fill)
            .putString("$key.driver", AppState.driverOverride)
            .putBoolean("$key.tonerSave", AppState.tonerSave)
            .putInt("$key.density", AppState.density)
            .putInt("$key.flipReverse", when (AppState.flipReverse) { null -> -1; false -> 0; true -> 1 })
            .putBoolean("$key.flipTurn", AppState.flipTurn)
            .apply()
    }
}

object PrintController {
    const val ACTION_USB_PERMISSION = "com.otgprint.app.USB_PERMISSION"

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var activePort: PrinterPort? = null
    private var worker: Thread? = null

    /** Looks at what is plugged in. Cheap; call whenever something may have changed. */
    fun refreshPrinter(context: Context) {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val candidate = UsbPrinters.find(manager).firstOrNull()
        if (candidate == null) {
            AppState.printer = null
            return
        }
        val allowed = manager.hasPermission(candidate.device)
        val previous = AppState.printer
        if (previous != null && previous.candidate.device == candidate.device && previous.allowed == allowed &&
            (previous.info != null || !allowed)
        ) return
        var info: DeviceInfo? = null
        if (allowed && AppState.job !is JobState.Running) {
            info = runCatching {
                UsbPrinters.open(manager, candidate, listen = false).use { it.readDeviceInfo() }
            }.getOrNull() ?: DeviceInfo(candidate.device.vendorId, candidate.device.productId, "")
        }
        val label = info?.let { i ->
            val maker = i.maker.trim()
            val model = i.model.trim()
            when {
                model.isEmpty() -> null
                model.startsWith(maker, ignoreCase = true) || maker.isEmpty() -> model
                else -> "$maker $model"
            }
        } ?: candidate.label
        val state = PrinterState(candidate, label, allowed, info, info?.let(Drivers::detect), UsbScanners.find(candidate.device))
        // Bring back this printer's own choices before the screen learns about the printer,
        // so they are never overwritten by whatever was on screen a moment ago.
        if (SavedSettings.keyFor(previous) != SavedSettings.keyFor(state)) {
            // A printer type picked by hand belongs to the printer it was picked for.
            val found = SavedSettings.keyFor(state)?.let { SavedSettings.load(context, it) } ?: false
            if (!found) {
                AppState.driverOverride = null
                AppState.flipReverse = null
                AppState.flipTurn = false
            }
        }
        AppState.printer = state
    }

    fun requestPermission(context: Context) {
        val state = AppState.printer ?: return
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        manager.requestPermission(state.candidate.device, PendingIntent.getBroadcast(context, 0, intent, flags))
    }

    /** The port of a job whose data is all sent, kept a while to hear if the printer then runs into trouble. */
    @Volatile
    private var lingering: PrinterPort? = null
    private var lingerThread: Thread? = null

    private fun stopLingering() {
        lingering?.close()
        lingering = null
        lingerThread?.let { it.interrupt(); it.join(2000) }
        lingerThread = null
    }

    /** Collects what the printer sends back; only the newest few kilobytes matter. */
    private class Replies {
        private var data = ByteArray(0)
        @Synchronized fun add(chunk: ByteArray) { data = (data + chunk).takeLast(4096).toByteArray() }
        @Synchronized fun snapshot(): ByteArray = data
    }

    private fun trouble(port: PrinterPort, replies: Replies, atStart: Int?): Trouble? =
        StatusReader.fromReplies(replies.snapshot()) ?: StatusReader.fromPortStatus(runCatching { port.readPortStatus() }.getOrNull(), atStart)

    /**
     * Runs the job. [debugFile] is for testing without a printer: the bytes that would go down
     * the cable are written to that file instead.
     */
    fun start(
        context: Context, document: PrintDocument, sides: List<Side>, perSheet: Int, driver: PrinterDriver,
        options: PrintOptions, fit: Fit, debugFile: java.io.File? = null,
    ) {
        val state = AppState.printer
        if (state == null && debugFile == null) return
        if (AppState.job is JobState.Running) return
        val app = context.applicationContext
        val sheets = if (driver.supportsColor) sides.size * options.copies else sides.size
        cancelRequested = false
        AppState.job = JobState.Running(0, sheets, 0f, false)
        // The service keeps the job alive, with a notification, when the user leaves the app.
        PrintService.start(app)
        worker = Thread({
            val manager = app.getSystemService(Context.USB_SERVICE) as UsbManager
            var port: PrinterPort? = null
            var watcher: Thread? = null
            var keepPort = false
            try {
                stopLingering()
                val replies = Replies()
                var notice: String? = null
                var atStart: Int? = null
                if (debugFile == null) {
                    val opened = UsbPrinters.open(manager, state!!.candidate, listen = true, onReply = replies::add)
                    port = opened
                    activePort = opened
                    atStart = runCatching { opened.readPortStatus() }.getOrNull()
                    // Watches the printer while the job runs: trouble it reports, or data it has stopped taking.
                    watcher = Thread({
                        var sent = -1L
                        var moved = System.currentTimeMillis()
                        try {
                            while (true) {
                                Thread.sleep(1500)
                                val found = trouble(opened, replies, atStart)
                                val now = System.currentTimeMillis()
                                if (opened.bytesSent != sent) { sent = opened.bytesSent; moved = now }
                                notice = when {
                                    found != null && found != Trouble.OK -> found.message
                                    now - moved > 20_000 -> "Waiting for the printer. It may be warming up or cleaning itself."
                                    else -> null
                                }
                                (AppState.job as? JobState.Running)?.let { if (it.notice != notice) AppState.job = it.copy(notice = notice) }
                            }
                        } catch (_: InterruptedException) {
                        }
                    }, "print-watch").apply { isDaemon = true; start() }
                }
                val control = object : JobControl {
                    override fun progress(page: Int, pageCount: Int, fraction: Float) {
                        AppState.job = JobState.Running(page, pageCount, fraction.coerceIn(0f, 1f), cancelRequested, notice)
                    }

                    override val cancelled: Boolean get() = cancelRequested
                }
                val started = System.currentTimeMillis()
                val out = if (port != null) NoClose(port.output) else debugFile!!.outputStream()
                BufferedOutputStream(out, 64 * 1024).use { driver.print(document.provider(sides, perSheet, fit), options, it, control) }
                android.util.Log.i("OtgPrint", "job done: ${sides.size} sides in ${System.currentTimeMillis() - started} ms")
                watcher?.interrupt()
                val done = JobState.Finished(sides.size * options.copies, port?.let { trouble(it, replies, atStart) }?.takeIf { it != Trouble.OK }?.message)
                AppState.job = done
                if (port != null) {
                    keepPort = true
                    linger(app, port, replies, atStart, done)
                }
            } catch (e: PrintCancelledException) {
                AppState.job = JobState.Cancelled
            } catch (e: Throwable) {
                AppState.job = if (cancelRequested) JobState.Cancelled
                else JobState.Failed(friendly(e, port, manager, state))
            } finally {
                watcher?.interrupt()
                activePort = null
                if (!keepPort) port?.close()
            }
        }, "print-job").apply { start() }
    }

    /**
     * A laser printer takes the whole page before it tries to feed paper, so "out of paper" shows
     * up only after the job has been sent. Keep listening for a while and add it to the result.
     */
    private fun linger(app: Context, port: PrinterPort, replies: Replies, atStart: Int?, done: JobState.Finished) {
        lingering = port
        lingerThread = Thread({
            try {
                var told = done.notice
                repeat(30) {
                    Thread.sleep(1500)
                    val message = trouble(port, replies, atStart)?.takeIf { it != Trouble.OK }?.message
                    if (message != told) {
                        told = message
                        if (AppState.job === done || (AppState.job as? JobState.Finished)?.sheets == done.sheets) {
                            (AppState.job as? JobState.Finished)?.let { AppState.job = it.copy(notice = message) }
                        }
                        if (message != null && !AppState.visible) Notifier.result(app, "The printer needs you", message)
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                if (lingering === port) lingering = null
                port.close()
            }
        }, "print-linger").apply { isDaemon = true; start() }
    }

    /** Sends one maintenance command to the printer. */
    fun runCare(context: Context, action: CareAction) {
        val state = AppState.printer ?: return
        if (AppState.job is JobState.Running || AppState.care?.running == true) return
        val app = context.applicationContext
        AppState.care = CareState(action.title, true, "Sending to the printer…")
        Thread({
            val manager = app.getSystemService(Context.USB_SERVICE) as UsbManager
            try {
                stopLingering()
                UsbPrinters.open(manager, state.candidate, listen = true).use { port ->
                    port.output.write(action.bytes)
                    // Give the printer a moment to take the command before the cable is let go.
                    Thread.sleep(1500)
                }
                AppState.care = CareState(action.title, false, "Sent. The printer should start within a few seconds.")
            } catch (e: Throwable) {
                AppState.care = CareState(action.title, false, e.message ?: "The printer did not take the command.", failed = true)
            }
        }, "printer-care").start()
    }

    /** Closing the buffered stream must not close the port: it is still needed to listen. */
    private class NoClose(private val inner: java.io.OutputStream) : java.io.OutputStream() {
        override fun write(b: Int) = inner.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = inner.write(b, off, len)
        override fun flush() = inner.flush()
    }

    /** Asks the job to stop. If the printer is not taking data at all, the cable is let go after a moment. */
    fun cancel() {
        val running = AppState.job as? JobState.Running ?: return
        cancelRequested = true
        AppState.job = running.copy(cancelling = true)
        val w = worker
        Thread({
            w?.join(5000)
            if (w?.isAlive == true) activePort?.close()
        }, "print-cancel").start()
    }

    private fun friendly(e: Throwable, port: PrinterPort?, manager: UsbManager, state: PrinterState?): String {
        if (e is OutOfMemoryError) return "The phone ran out of memory for this page. Close other apps and try again."
        if (state != null && manager.deviceList.values.none { it == state.candidate.device }) {
            return "The cable was unplugged or the printer was switched off. Pages already sent may still come out."
        }
        val status = runCatching { port?.readPortStatus() }.getOrNull()
        if (status != null && (status and 0x20) != 0) return Trouble.PAPER_OUT.message
        return e.message ?: "Printing failed."
    }
}
