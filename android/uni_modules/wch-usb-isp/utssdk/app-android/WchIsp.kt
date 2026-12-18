package com.wch.isp

import android.app.PendingIntent
import android.content.*
import android.content.pm.ApplicationInfo
import android.hardware.usb.*
import android.net.Uri
import android.os.*
import android.util.Base64
import org.json.JSONObject
import wch.AndroidUsb
import wch.Isp571
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private typealias Sink = (String) -> Unit

/** All connection ownership and protocol operations are confined to the worker. */
object WchIsp {
    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean()
    private val generation = AtomicLong()
    private var thread: HandlerThread? = null
    private lateinit var worker: Handler
    private lateinit var context: Context
    private lateinit var manager: UsbManager
    private var events: Sink? = null
    private var debug = false
    private var registered = false
    private var permission: PendingIntent? = null
    private var pending: Sink? = null
    private var permissionAction = ""
    private var resultReceiver: BroadcastReceiver? = null
    private var timer: Runnable? = null
    private var target: UsbDevice? = null
    private var epoch = 0L
    private var usb: AndroidUsb? = null
    private var uid: ByteArray? = null
    private var phase = "idle"

    private fun send(to: Sink?, json: JSONObject) {
        if (to == null) return
        val text = json.toString()
        main.post { to(text) }
    }
    private fun event(type: String) = JSONObject().put("type", type)
    private fun state(value: String) {
        phase = value
        send(events, event("state").put("state", value))
    }
    private fun log(message: String) {
        if (debug) send(events, event("log").put("message", message))
    }
    private fun error(code: String, message: String) =
        JSONObject().put("ok", false).put("code", code).put("message", message)
    private fun finish(cb: Sink, result: JSONObject = JSONObject().put("ok", true)) {
        busy.set(false)
        send(cb, result)
    }
    private fun fail(cb: Sink, code: String, detail: String = code) {
        log("$phase $code $detail")
        release()
        state("error")
        finish(cb, error(code, detail))
    }
    private fun guarded(cb: Sink, block: () -> Unit) {
        try { block() } catch (e: Exception) {
            val code = when {
                epoch != generation.get() && target != null -> "DISCONNECTED"
                e.message == "UID invalid or changed" -> "UID_MISMATCH"
                e is HashMismatch -> "HASH_MISMATCH"
                phase == "reading" -> "INVALID_FIRMWARE"
                phase == "verifying" -> "VERIFY_FAILED"
                phase == "writing" -> "WRITE_FAILED"
                phase == "erasing" -> "ERASE_FAILED"
                else -> "USB_ERROR"
            }
            fail(cb, code, e.message ?: e.javaClass.simpleName)
        }
    }
    @Synchronized private fun submit(cb: Sink, initializing: Boolean = false, block: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return send(cb, error("BUSY", "USB ISP busy"))
        if (thread == null) {
            if (!initializing) return finish(cb, error("NOT_INITIALIZED", "Call init first"))
            val t = HandlerThread("WchIsp").apply { start() }
            thread = t
            worker = Handler(t.looper)
        }
        worker.post { guarded(cb, block) }
    }
    private fun clearPermission() {
        timer?.let { worker.removeCallbacks(it) }
        timer = null
        resultReceiver?.let { context.unregisterReceiver(it) }
        resultReceiver = null
        pending = null
        permission?.cancel()
        permission = null
        permissionAction = ""
    }
    private fun release() {
        clearPermission()
        target = null
        uid = null
        try { usb?.close() } catch (e: Exception) { log("close: $e") }
        usb = null
    }
    private fun matches(device: UsbDevice) = device.vendorId == 0x4348 && device.productId == 0x55e0
    private fun devices() = manager.deviceList.values.filter(::matches)
    private fun checkConnection() {
        if (epoch != generation.get() || devices().singleOrNull() != target)
            throw IOException("USB target changed")
    }

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action == UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                if (!matches(device)) return
                generation.incrementAndGet()
                val attached = action == UsbManager.ACTION_USB_DEVICE_ATTACHED
                worker.post {
                    val cb = pending
                    if (cb != null) fail(cb, "DISCONNECTED")
                    else if (target != null) {
                        release()
                        state("disconnected")
                    }
                    send(events, event(if (attached) "attached" else "detached"))
                }
            } else worker.post {
                val cb = pending ?: return@post
                if (action == permissionAction) guarded(cb) {
                    clearPermission()
                    val device = target ?: throw IOException("No device")
                    checkConnection()
                    if (manager.hasPermission(device)) open(device, cb)
                    else fail(cb, "PERMISSION_DENIED")
                }
            }
        }
    }

    @Suppress("UnspecifiedRegisterReceiverFlag")
    private fun register(filter: IntentFilter, listener: BroadcastReceiver = receiver) {
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(listener, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(listener, filter)
        registered = true
    }

    @JvmStatic fun init(context: Context, debug: Boolean, events: Sink, callback: Sink) =
        submit(callback, true) {
            this.context = context.applicationContext
            this.debug = debug && (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            this.events = events
            manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            if (!registered) register(IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            })
            val count = devices().size
            if (count > 0) send(events, event("attached"))
            finish(callback, JSONObject().put("ok", true).put("attached", count > 0))
        }

    @JvmStatic fun connect(callback: Sink) = submit(callback) {
        if (!registered) return@submit finish(callback, error("NOT_INITIALIZED", "Call init first"))
        release()
        epoch = generation.get()
        val found = devices()
        if (found.size != 1) return@submit fail(callback, if (found.isEmpty()) "NO_DEVICE" else "MULTIPLE_DEVICES")
        val device = found.single()
        target = device
        if (manager.hasPermission(device)) return@submit open(device, callback)
        state("authorizing")
        // Immutable PendingIntent: trust only UsbManager.hasPermission, never broadcast extras.
        val action = context.packageName + ".WCH_PERMISSION." + UUID.randomUUID()
        permissionAction = action
        val listener = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = receiver.onReceive(c, intent)
        }
        register(IntentFilter(action), listener)
        resultReceiver = listener
        val flags = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        val token = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), flags)
        permission = token
        pending = callback
        manager.requestPermission(device, token)
        val timeout = Runnable {
            if (permissionAction == action && pending != null) fail(callback, "PERMISSION_TIMEOUT")
        }
        timer = timeout
        worker.postDelayed(timeout, 60000)
    }

    private fun ByteArray.hex() = joinToString("") { "%02X".format(it.toInt() and 255) }
    private fun open(device: UsbDevice, cb: Sink) {
        checkConnection()
        state("probing")
        usb = AndroidUsb(manager, device)
        val info = protocol().probe()
        checkConnection()
        if (info.uid.all { it == 0.toByte() } || info.uid.all { it == (-1).toByte() })
            return fail(cb, "UID_MISMATCH")
        uid = info.uid.clone()
        state("ready")
        finish(cb, JSONObject().put("ok", true).put("chip", "CH571F").put("uid", info.uid.hex())
            .put("bootloader", info.version.take(3).joinToString(".") { (it.toInt() and 255).toString() })
            .put("versionRaw", info.version.hex()))
    }

    private fun protocol() = Isp571 { tx, timeout ->
        if (generation.get() != epoch) throw IOException("USB disconnected")
        when (tx[0].toInt() and 255) {
            0xa4 -> { checkConnection(); state("erasing") }
            0xa5 -> if (phase != "writing") state("writing")
            0xa3 -> if (phase == "writing") state("verifying")
        }
        val link = usb ?: throw IOException("No link")
        val start = SystemClock.elapsedRealtime()
        if (debug) {
            // Do not log negotiation seed or encoded firmware, even on debug builds.
            val header = when (tx[0].toInt() and 255) {
                0xa3 -> tx.copyOf(3)
                0xa5, 0xa6 -> tx.copyOf(7)
                else -> tx
            }
            log("TX timeout=$timeout bytes=${tx.size} " + header.hex())
        }
        val rx = link.exchange(tx, timeout)
        if (debug) log("RX +${SystemClock.elapsedRealtime() - start}ms " + rx.hex())
        rx
    }

    private class HashMismatch : IOException("HASH_MISMATCH")

    // Only the queued task owns the input reference. Release it as soon as reading begins.
    private class Input(var value: String) {
        fun take(): String {
            val path = value
            value = ""
            return path
        }
    }

    private fun readImage(path: String): ByteArray {
        if (path.startsWith("base64:")) {
            val length = path.length - 7
            require(length in 4..262144 && length % 4 == 0) { "Invalid BIN encoding length" }
            val encoded = ByteArray(length)
            try {
                for (i in encoded.indices) {
                    val c = path[i + 7].code
                    require(c <= 127) { "Invalid BIN encoding" }
                    encoded[i] = c.toByte()
                }
                val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                var handedOff = false
                try {
                    val canonical = Base64.encode(bytes, Base64.NO_WRAP)
                    try {
                        require(bytes.size in 1..196608 && canonical.contentEquals(encoded)) {
                            "Invalid BIN encoding or size"
                        }
                    } finally {
                        canonical.fill(0)
                    }
                    handedOff = true
                    return bytes
                } finally {
                    if (!handedOff) bytes.fill(0)
                }
            } finally {
                encoded.fill(0)
            }
        }
        val uri = Uri.parse(path)
        val buffer = ByteArray(196609)
        try {
            val stream = when (uri.scheme) {
                "content" -> context.contentResolver.openInputStream(uri)
                "file" -> FileInputStream(requireNotNull(uri.path))
                null -> FileInputStream(File(path).also { require(it.isAbsolute) })
                else -> null
            } ?: throw IOException("Unsupported BIN path")
            var count = 0
            stream.use {
                while (count < buffer.size) {
                    val n = it.read(buffer, count, buffer.size - count)
                    if (n < 0) break
                    if (n == 0) throw IOException("Short read")
                    count += n
                }
            }
            require(count in 1..196608) { "BIN size outside 1..196608" }
            return buffer.copyOf(count)
        } finally {
            buffer.fill(0)
        }
    }

    @JvmStatic fun flash(filePath: String, autoReset: Boolean, expectedSha256: String, callback: Sink) {
        val input = Input(filePath)
        submit(callback) {
            val expected = uid
            if (expected == null) {
                input.value = ""
                return@submit fail(callback, "NOT_CONNECTED")
            }
            val start = SystemClock.elapsedRealtime()
            state("reading")
            val isp = protocol()
            val image = readImage(input.take())
            try {
                if (expectedSha256.isNotEmpty() &&
                    !MessageDigest.getInstance("SHA-256").digest(image).hex().equals(expectedSha256, true))
                    throw HashMismatch()
                state("probing")
                checkConnection()
                var last = 0L
                isp.flash(image, expected) { verify, done, total ->
                    val stage = if (verify) "verifying" else "writing"
                    val now = SystemClock.elapsedRealtime()
                    if (done <= 56 || now - last >= 80 || done == total) {
                        last = now
                        send(events, event("progress").put("stage", stage).put("completed", done)
                            .put("total", total).put("percent", 100.0 * done / total).put("elapsedMs", now - start))
                    }
                }
            } finally {
                image.fill(0)
            }
            val reset = if (!autoReset) "skipped" else {
                state("resetting")
                try { isp.reset(); "confirmed" }
                catch (e: Exception) { log("A2 $e"); "unconfirmed" }
            }
            release()
            state("completed")
            finish(callback, JSONObject().put("ok", true).put("verified", true)
                .put("resetStatus", reset).put("bytesWritten", image.size)
                .put("elapsedMs", SystemClock.elapsedRealtime() - start))
        }
    }
    @JvmStatic fun disconnect(callback: Sink) = submit(callback) {
        release()
        state("disconnected")
        finish(callback)
    }
    @JvmStatic fun destroy(callback: Sink) = submit(callback) {
        release()
        if (registered) context.unregisterReceiver(receiver)
        registered = false
        events = null
        debug = false
        worker.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null
        finish(callback)
    }
}
