package app.pocketfoundry.core.controller

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.InputDevice
import app.pocketfoundry.core.controller.VirtualPad.Source.STEAM
import app.pocketfoundry.core.logs.ScreenLog
import app.pocketfoundry.core.system.mainHandler
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/**
 * The 2026 Steam Controller over Bluetooth, which Android takes for a mouse and a keyboard and never lists as a gamepad
 * (#114). Valve's own GATT service stays open to apps, and the controller sends its state there once its lizard mode
 * (the mouse and keyboard) and its Steam watchdog are off, which it needs to hear every second. The protocol is
 * Nightjar's SteamControllerBleDriver (GPL-3.0), after Linux's hid-steam and SDL's driver for this controller.
 */
@SuppressLint("MissingPermission")
class SteamController(context: Context, private val onHome: () -> Unit, private val onInHand: (Boolean) -> Unit) {
    private val context = context.applicationContext
    private var thread: HandlerThread? = null
    private var links = emptyList<Link>()

    fun start() {
        if (thread != null || !permitted(context)) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val controllers = try {
            if (adapter.isEnabled) adapter.bondedDevices.orEmpty().filter { named(it.name) } else emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
        if (controllers.isEmpty()) return
        val thread = HandlerThread("SteamController").apply { start() }
        val handler = Handler(thread.looper)
        this.thread = thread
        links = controllers.map { Link(it, handler) }
        for (link in links) handler.post { link.connect(auto = false) }
    }

    fun stop() {
        val thread = thread ?: return
        this.thread = null
        val stopping = links
        links = emptyList()
        val handler = Handler(thread.looper)
        // After the links stop taking reports, or one could press a button again.
        handler.post {
            stopping.forEach(Link::stop)
            VirtualPad.release(STEAM)
        }
        handler.postDelayed({ stopping.forEach(Link::close); thread.quitSafely() }, CLOSE_MS)
    }

    private inner class Link(private val device: BluetoothDevice, private val handler: Handler) : BluetoothGattCallback() {
        private val name = device.name ?: "the Steam Controller"
        private var gatt: BluetoothGatt? = null
        private var feature: BluetoothGattCharacteristic? = null
        private var state: BluetoothGattCharacteristic? = null
        private val subscriptions = ArrayDeque<BluetoothGattCharacteristic>()
        private val writes = ArrayDeque<ByteArray>()
        private var writing = false
        private var ready = false
        private var stopping = false
        private var held = 0
        private var used = false
        private var reconnects = 0
        private val retry = Runnable { flush() }
        private val keepAlive = object : Runnable {
            override fun run() {
                send(DIGITAL_OFF)
                send(settings(playing = true))
                handler.postDelayed(this, KEEP_ALIVE_MS)
            }
        }

        fun connect(auto: Boolean) {
            if (stopping) return
            if (!auto) ScreenLog.add("Steam Controller: connecting to $name")
            gatt = try {
                device.connectGatt(context, auto, this, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK,
                                   handler)
            } catch (e: SecurityException) {
                ScreenLog.add("Steam Controller: no permission to connect to $name")
                return
            }
            // With Bluetooth off there's no connection to wait on, and nothing says when it's back on.
            if (gatt == null) handler.postDelayed({ connect(auto = true) }, RECONNECT_MS)
        }

        fun stop() {
            stopping = true
            inHand(false)
            handler.removeCallbacks(keepAlive)
            if (!ready) return close()
            writes.clear()
            writes += byteArrayOf(LOAD_DEFAULT_SETTINGS, 0)
            writes += byteArrayOf(DEFAULT_DIGITAL_MAPPINGS, 0)
            writes += settings(playing = false)
            flush()
        }

        fun close() {
            val g = gatt ?: return
            gatt = null
            g.disconnect()
            g.close()
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g != gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (!g.requestMtu(MTU)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                lost(g, "lost $name (status $status)")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (g != gatt) return
            if (mtu < MTU_NEEDED) return fail(g, "$name takes $mtu bytes at a time, too few for its state")
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g != gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) return lost(g, "couldn't read $name's services (status $status)")
            val service = g.getService(SERVICE) ?: return fail(g, "$name has no Valve service (status $status)")
            val all = service.characteristics
            val ids = all.associateWith { valveId(it.uuid) }
            fun notifying(id: Long) = all.firstOrNull { ids[it] == id && it.notifies() }
            // The original Steam Controller has the same service without these.
            state = notifying(STATE_TIMED) ?: notifying(STATE)
            feature = all.firstOrNull { ids[it] == FEATURE && it.writable() }
                ?: all.firstOrNull { ids[it] in OUTPUTS && it.writable() }
            val state = state ?: return fail(g, "$name isn't a 2026 Steam Controller, or sends its state elsewhere")
            if (feature == null) return fail(g, "$name takes no commands")
            subscriptions.clear()
            subscriptions += state
            subscriptions += all.filter { it != state && it.notifies() && ids[it] in NOTIFYING }
            subscribeNext(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (g == gatt) subscribeNext(g)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (g != gatt) return
            writing = false
            flush()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (g == gatt && !stopping && ch == state && value.size >= STATE_BYTES) apply(Pad.of(value))
        }

        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            onCharacteristicChanged(g, ch, ch.value ?: return)
        }

        private fun subscribeNext(g: BluetoothGatt) {
            val ch = subscriptions.removeFirstOrNull() ?: return ready()
            val cccd = ch.getDescriptor(CCCD)
            if (!g.setCharacteristicNotification(ch, true) || cccd == null || !enable(g, cccd)) subscribeNext(g)
        }

        private fun ready() {
            ready = true
            reconnects = 0
            ScreenLog.add("Steam Controller: $name plays as a controller")
            send(DIGITAL_OFF)
            send(settings(playing = true))
            handler.postDelayed(keepAlive, KEEP_ALIVE_MS)
        }

        private fun send(command: ByteArray) {
            if (writes.size < MAX_WRITES) writes += command
            flush()
        }

        private fun flush() {
            val g = gatt ?: return
            val ch = feature ?: return
            if (writing) return
            val command = writes.removeFirstOrNull()
            if (command == null) {
                if (stopping) close()
                return
            }
            writing = true
            if (write(g, ch, command)) return
            writing = false
            writes.addFirst(command)
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, RETRY_MS)
        }

        private fun apply(pad: Pad) {
            for (i in BUTTONS.indices) VirtualPad.button(STEAM, BUTTONS[i].second, pad.buttons and BUTTONS[i].first != 0)
            VirtualPad.axis(STEAM, PadAxis.LEFT_X, pad.leftX)
            VirtualPad.axis(STEAM, PadAxis.LEFT_Y, pad.leftY)
            VirtualPad.axis(STEAM, PadAxis.RIGHT_X, pad.rightX)
            VirtualPad.axis(STEAM, PadAxis.RIGHT_Y, pad.rightY)
            VirtualPad.axis(STEAM, PadAxis.LEFT_TRIGGER, pad.leftTrigger)
            VirtualPad.axis(STEAM, PadAxis.RIGHT_TRIGGER, pad.rightTrigger)
            if (held and STEAM_BUTTON != 0 && pad.buttons and STEAM_BUTTON == 0) mainHandler.post(onHome)
            held = pad.buttons
            if (pad.active) inHand(true)
        }

        private fun inHand(now: Boolean) {
            if (used == now) return
            used = now
            mainHandler.post { onInHand(now) }
        }

        private fun lost(g: BluetoothGatt, why: String) {
            reset(g)
            if (stopping) return
            if (reconnects++ < LOGGED_RECONNECTS) ScreenLog.add("Steam Controller: $why; waiting for it")
            handler.postDelayed({ connect(auto = true) }, RECONNECT_MS)
        }

        private fun fail(g: BluetoothGatt, why: String) {
            ScreenLog.add("Steam Controller: $why")
            reset(g)
        }

        private fun reset(g: BluetoothGatt) {
            gatt = null
            g.close()
            ready = false
            writing = false
            writes.clear()
            subscriptions.clear()
            handler.removeCallbacks(keepAlive)
            handler.removeCallbacks(retry)
            held = 0
            VirtualPad.release(STEAM)
            inHand(false)
        }
    }

    internal class Pad(val buttons: Int, val leftTrigger: Float, val rightTrigger: Float, val leftX: Float,
                       val leftY: Float, val rightX: Float, val rightY: Float) {
        val active get() = buttons and PRESSES != 0 || maxOf(abs(leftX), abs(leftY), abs(rightX), abs(rightY)) > 0.5f ||
            maxOf(leftTrigger, rightTrigger) > 0.5f

        companion object {
            // The controller's Y points up and Android's down.
            fun of(data: ByteArray) = Pad(int(data, 1), trigger(short(data, 5)), trigger(short(data, 7)),
                                          stick(short(data, 9)), -stick(short(data, 11)),
                                          stick(short(data, 13)), -stick(short(data, 15)))

            private fun int(data: ByteArray, at: Int) =
                (data[at].toInt() and 0xff) or ((data[at + 1].toInt() and 0xff) shl 8) or
                    ((data[at + 2].toInt() and 0xff) shl 16) or ((data[at + 3].toInt() and 0xff) shl 24)

            private fun short(data: ByteArray, at: Int) =
                ((data[at].toInt() and 0xff) or ((data[at + 1].toInt() and 0xff) shl 8)).toShort().toInt()

            private fun stick(raw: Int) = if (raw < 0) raw / 32768f else raw / 32767f
            private fun trigger(raw: Int) = (raw / 32767f).coerceIn(0f, 1f)
        }
    }

    companion object {
        private const val VALVE = 0x28de
        private val NAMES = listOf("steam ctrl", "steam controller", "steamcontroller")

        private val SERVICE = UUID.fromString("100f6c32-1735-4313-b402-38567131e5f3")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val VALVE_UUID_TAIL = "-1735-4313-b402-38567131e5f3"
        private const val FEATURE = 0x100f6c34L
        private const val STATE = 0x100f6c7aL
        private const val STATE_TIMED = 0x100f6c7cL
        private val NOTIFYING = 0x100f6c75L..0x100f6c7cL
        private val OUTPUTS = 0x100f6cb5L..0x100f6cbeL

        // SDL's driver: some Android builds turn on the longer packets this controller needs only when asked for 517.
        private const val MTU = 517
        private const val MTU_NEEDED = 48
        private const val STATE_BYTES = 45
        private const val KEEP_ALIVE_MS = 1000L
        private const val RETRY_MS = 50L
        private const val RECONNECT_MS = 1000L
        private const val CLOSE_MS = 1500L
        private const val MAX_WRITES = 8
        private const val LOGGED_RECONNECTS = 3

        private const val CLEAR_DIGITAL_MAPPINGS = 0x81.toByte()
        private const val DEFAULT_DIGITAL_MAPPINGS = 0x85.toByte()
        private const val SET_SETTINGS = 0x87.toByte()
        private const val LOAD_DEFAULT_SETTINGS = 0x8e.toByte()
        private const val LIZARD_MODE: Byte = 9
        private const val IMU_MODE: Byte = 48
        private const val STEAM_WATCHDOG: Byte = 71

        private const val STEAM_BUTTON = 0x0001_0000
        private val BUTTONS = arrayOf(
            0x0000_0001 to PadButton.SOUTH, 0x0000_0002 to PadButton.EAST,
            0x0000_0004 to PadButton.WEST, 0x0000_0008 to PadButton.NORTH,
            0x0008_0000 to PadButton.LEFT_SHOULDER, 0x0000_0200 to PadButton.RIGHT_SHOULDER,
            0x0000_8000 to PadButton.LEFT_STICK, 0x0000_0020 to PadButton.RIGHT_STICK,
            // SDL's driver for this controller reads Valve's VIEW and MENU bits the other way round.
            0x0000_4000 to PadButton.BACK, 0x0000_0040 to PadButton.START,
            0x0000_2000 to PadButton.DPAD_UP, 0x0000_0400 to PadButton.DPAD_DOWN,
            0x0000_1000 to PadButton.DPAD_LEFT, 0x0000_0800 to PadButton.DPAD_RIGHT,
            // As SDL's mapping for this controller: QAM, R4, L4, R5, L5, then the left pad's click and the right's.
            0x0000_0010 to PadButton.MISC1, 0x0000_0080 to PadButton.RIGHT_PADDLE1,
            0x0002_0000 to PadButton.LEFT_PADDLE1, 0x0000_0100 to PadButton.RIGHT_PADDLE2,
            0x0004_0000 to PadButton.LEFT_PADDLE2, 0x0400_0000 to PadButton.TOUCHPAD, 0x0040_0000 to PadButton.MISC2,
        )
        // Touching a stick or a pad sets a bit too.
        private val PRESSES = BUTTONS.fold(STEAM_BUTTON) { bits, (bit, _) -> bits or bit }

        private val DIGITAL_OFF = byteArrayOf(CLEAR_DIGITAL_MAPPINGS, 0)

        private fun settings(playing: Boolean): ByteArray {
            val off: Byte = if (playing) 0 else 1
            return byteArrayOf(SET_SETTINGS, 9, LIZARD_MODE, off, 0, IMU_MODE, 0, 0, STEAM_WATCHDOG, off, 0)
        }

        private fun valveId(uuid: UUID): Long {
            val text = uuid.toString()
            return if (text.endsWith(VALVE_UUID_TAIL)) text.substring(0, 8).toLong(16) else -1L
        }

        private fun BluetoothGattCharacteristic.notifies() = properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
        private fun BluetoothGattCharacteristic.writable() = properties and
            (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

        private fun enable(g: BluetoothGatt, cccd: BluetoothGattDescriptor): Boolean {
            val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return g.writeDescriptor(cccd, on) == BluetoothStatusCodes.SUCCESS
            @Suppress("DEPRECATION")
            return cccd.setValue(on) && g.writeDescriptor(cccd)
        }

        private fun write(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray): Boolean {
            val type = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                       else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return g.writeCharacteristic(ch, value, type) == BluetoothStatusCodes.SUCCESS
            @Suppress("DEPRECATION")
            return run {
                ch.writeType = type
                ch.setValue(value) && g.writeCharacteristic(ch)
            }
        }

        fun named(name: String?) = name != null && name.lowercase(Locale.ROOT).let { lower -> NAMES.any { it in lower } }

        /** Its mouse and keyboard, while lizard mode is on. */
        fun looksLike(device: InputDevice) = !device.isVirtual && (device.vendorId == VALVE || named(device.name))

        fun permitted(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

        fun seen(context: Context) = devices(context).any(::looksLike)

        fun usable(context: Context) = seen(context) && permitted(context)
    }
}
