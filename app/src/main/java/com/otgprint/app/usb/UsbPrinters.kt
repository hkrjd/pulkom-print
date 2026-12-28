package com.otgprint.app.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.otgprint.app.core.DeviceInfo
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream

/** A plugged-in USB device that has a printer interface we can write to. */
class PrinterCandidate(
    val device: UsbDevice,
    val iface: UsbInterface,
    val epOut: UsbEndpoint,
    val epIn: UsbEndpoint?,
) {
    val label: String
        get() {
            val maker = runCatching { device.manufacturerName }.getOrNull().orEmpty().trim()
            val product = runCatching { device.productName }.getOrNull().orEmpty().trim()
            val name = if (product.startsWith(maker, ignoreCase = true)) product else "$maker $product".trim()
            return name.ifEmpty { "USB printer %04x:%04x".format(device.vendorId, device.productId) }
        }
}

object UsbPrinters {
    fun find(manager: UsbManager): List<PrinterCandidate> {
        val found = ArrayList<PrinterCandidate>()
        for (device in manager.deviceList.values) {
            var best: PrinterCandidate? = null
            var bestRank = -1
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass != UsbConstants.USB_CLASS_PRINTER) continue
                var out: UsbEndpoint? = null
                var inn: UsbEndpoint? = null
                for (e in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(e)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                    if (ep.direction == UsbConstants.USB_DIR_OUT) out = out ?: ep else inn = inn ?: ep
                }
                if (out == null) continue
                // Protocol 2 is the ordinary two-way printer protocol, 1 is one-way, 3 is IEEE 1284.4.
                val rank = when (iface.interfaceProtocol) { 2 -> 3; 1 -> 2; else -> 1 }
                if (rank > bestRank) {
                    bestRank = rank
                    best = PrinterCandidate(device, iface, out, inn)
                }
            }
            best?.let(found::add)
        }
        return found
    }

    @Throws(IOException::class)
    fun open(
        manager: UsbManager, candidate: PrinterCandidate, listen: Boolean, onReply: ((ByteArray) -> Unit)? = null,
    ): PrinterPort {
        val conn = manager.openDevice(candidate.device)
            ?: throw IOException("Could not open the printer. Unplug the cable and plug it in again.")
        if (!conn.claimInterface(candidate.iface, true)) {
            conn.close()
            throw IOException("The printer is being used by another app.")
        }
        conn.setInterface(candidate.iface)
        return PrinterPort(conn, candidate, listen, onReply)
    }
}

/** An open connection to the printer. */
class PrinterPort(
    private val conn: UsbDeviceConnection,
    private val candidate: PrinterCandidate,
    listen: Boolean,
    private val onReply: ((ByteArray) -> Unit)? = null,
) : Closeable {
    @Volatile
    private var closed = false

    @Volatile
    var bytesSent = 0L
        private set

    private val listener: Thread? = candidate.epIn?.takeIf { listen }?.let { ep ->
        // Printers talk back (status reports). The text must be taken away even if nobody reads it,
        // or some printers stop accepting data once their reply buffer is full.
        Thread({
            val buf = ByteArray(ep.maxPacketSize.coerceAtLeast(64))
            while (!closed) {
                val n = conn.bulkTransfer(ep, buf, buf.size, 500)
                if (n > 0) onReply?.invoke(buf.copyOf(n))
                if (n <= 0) try { Thread.sleep(200) } catch (_: InterruptedException) { return@Thread }
            }
        }, "printer-replies").apply { isDaemon = true; start() }
    }

    /** The IEEE 1284 device ID: who made the printer, the model, and which languages it speaks. */
    fun readDeviceInfo(): DeviceInfo {
        val buf = ByteArray(1024)
        val index = (candidate.iface.id shl 8) or candidate.iface.alternateSetting
        val n = conn.controlTransfer(0xA1, 0, 0, index, buf, buf.size, 2000)
        val id = if (n > 2) {
            val declared = ((buf[0].toInt() and 0xFF) shl 8) or (buf[1].toInt() and 0xFF)
            val end = minOf(n, declared).coerceAtLeast(2)
            String(buf, 2, end - 2, Charsets.ISO_8859_1)
        } else ""
        return DeviceInfo(candidate.device.vendorId, candidate.device.productId, id)
    }

    /** The printer-class status byte: 0x20 = out of paper, 0x08 clear = error. Null if unreadable. */
    fun readPortStatus(): Int? {
        val buf = ByteArray(1)
        val n = conn.controlTransfer(0xA1, 1, 0, candidate.iface.id, buf, 1, 1000)
        return if (n == 1) buf[0].toInt() and 0xFF else null
    }

    /**
     * Sends bytes to the printer. A write waits as long as the printer needs (warming up, out of
     * paper, ...); closing the port from another thread is what breaks a wait that never ends.
     */
    val output: OutputStream = object : OutputStream() {
        private val one = ByteArray(1)

        override fun write(b: Int) {
            one[0] = b.toByte()
            write(one, 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var pos = off
            val end = off + len
            while (pos < end) {
                if (closed) throw IOException("Printer connection closed")
                val n = conn.bulkTransfer(candidate.epOut, b, pos, minOf(CHUNK, end - pos), 0)
                if (n < 0) {
                    throw IOException(
                        if (closed) "Printer connection closed"
                        else "The printer stopped responding. Check the cable and that the printer is on."
                    )
                }
                pos += n
                bytesSent += n
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        listener?.interrupt()
        runCatching { conn.releaseInterface(candidate.iface) }
        runCatching { conn.close() }
    }

    private companion object {
        const val CHUNK = 16384
    }
}

/** The scanner half of a printer that has one we can talk to. */
class ScannerCandidate(val device: UsbDevice, val iface: UsbInterface, val epOut: UsbEndpoint, val epIn: UsbEndpoint)

object UsbScanners {
    /** Looks on [device] for the scanner: the first interface that is not the printer and can be both written and read. */
    fun find(device: UsbDevice): ScannerCandidate? {
        if (!com.otgprint.app.core.HpM1005Scanner.speaks(device.vendorId, device.productId)) return null
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass == UsbConstants.USB_CLASS_PRINTER) continue
            var out: UsbEndpoint? = null
            var inn: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_OUT) out = out ?: ep else inn = inn ?: ep
            }
            if (out != null && inn != null) return ScannerCandidate(device, iface, out, inn)
        }
        return null
    }

    @Throws(IOException::class)
    fun open(manager: UsbManager, candidate: ScannerCandidate): ScannerPort {
        val conn = manager.openDevice(candidate.device)
            ?: throw IOException("Could not open the scanner. Unplug the cable and plug it in again.")
        if (!conn.claimInterface(candidate.iface, true)) {
            conn.close()
            throw IOException("The scanner is being used by another app.")
        }
        return ScannerPort(conn, candidate)
    }
}

class ScannerPort(private val conn: UsbDeviceConnection, private val candidate: ScannerCandidate) :
    com.otgprint.app.core.ScanLink, Closeable {
    override fun write(data: ByteArray) {
        if (conn.bulkTransfer(candidate.epOut, data, data.size, 5000) != data.size) {
            throw IOException("The scanner stopped answering. Check the cable and that the printer is on.")
        }
    }

    // A long wait: the scanner is silent while its lamp warms up and while the head travels.
    override fun read(into: ByteArray, offset: Int, max: Int): Int =
        conn.bulkTransfer(candidate.epIn, into, offset, max, 10_000).coerceAtLeast(0)

    override fun close() {
        runCatching { conn.releaseInterface(candidate.iface) }
        runCatching { conn.close() }
    }
}
