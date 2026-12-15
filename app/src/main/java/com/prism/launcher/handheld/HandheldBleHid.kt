package com.prism.launcher.handheld

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.prism.launcher.PrismLogger
import java.util.UUID

/**
 * The controller, presented over Bluetooth LE instead of the classic HID device profile.
 *
 * ## Why this exists at all
 *
 * The G Cloud's Bluetooth build declares `HidDeviceService` and then switches it off with a
 * resource: `bool/profile_supported_hid_device` is false, so the profile never resolves and
 * `BluetoothHidDevice` cannot bind. The classic route is therefore closed by the firmware, not by
 * Prism and not by a missing permission.
 *
 * What the firmware cannot close is the generic GATT server. HID over GATT is the same gamepad
 * descriptor, carried as characteristics of the standard HID service (0x1812): a host reads the
 * report map, subscribes to the input report, and from then on receives the same seven bytes a
 * classic pad would send. Phones and computers treat that as a Bluetooth controller because it is
 * one; the transport underneath is just LE.
 *
 * ## What it still cannot do
 *
 * The reports go to whoever connected. A device cannot connect to its own peripheral, so a game
 * running ON this console does not see them. That is why the on-screen mapping exists alongside
 * this: the pad is for the phone, the desktop or the headset the console is paired with, and the
 * console's own games are driven by the touches the key map produces.
 */
class HandheldBleHid(
    private val context: Context,
    private val profile: ControllerProfile,
    private val onStatus: (String) -> Unit,
) {

    private var server: BluetoothGattServer? = null
    private var adapter: BluetoothAdapter? = null
    private var report: BluetoothGattCharacteristic? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var host: BluetoothDevice? = null
    private var subscribed = false
    private var running = false

    /** Button bits currently held, in the report's own numbering. */
    private var buttons = 0

    /** The hat value last sent: 0..7 are directions, [HidGamepad.HAT_NEUTRAL] is centred. */
    private var hat = HidGamepad.HAT_NEUTRAL

    /**
     * Builds the service, opens the server and starts advertising.
     *
     * Every failure is reported rather than thrown: this is called from a foreground service whose
     * whole job is to keep working or to say why it is not, and a Bluetooth stack that refuses a
     * call must not take the process with it.
     */
    fun start(): Boolean = runCatching {
        if (running) return true
        if (!hasPermissions()) {
            onStatus("Bluetooth permission has not been granted, so no controller is advertised")
            return false
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        if (adapter == null) {
            onStatus("This device has no Bluetooth adapter")
            return false
        }
        if (!adapter.isEnabled) {
            onStatus("Bluetooth is off, so the controller is not advertised")
            return false
        }
        if (!adapter.isMultipleAdvertisementSupported) {
            onStatus(
                "This Bluetooth chip cannot advertise, so the controller cannot be offered over " +
                    "Bluetooth LE. Mapped buttons still press on the screen.",
            )
            return false
        }
        val gatt = manager.openGattServer(context, callback) ?: run {
            onStatus("The Bluetooth stack refused a GATT server, so no controller is advertised")
            return false
        }
        server = gatt
        this.adapter = adapter
        // A server left over from an earlier run in this process would otherwise collect a second
        // copy of the service, and a host reads whichever it finds first.
        runCatching { gatt.clearServices() }
        gatt.addService(hidService())
        gatt.addService(deviceInformationService())
        val le = adapter.bluetoothLeAdvertiser ?: run {
            onStatus("The Bluetooth stack offered no advertiser, so no controller is advertised")
            return false
        }
        advertiser = le
        running = true
        le.startAdvertising(advertisingSettings(), advertisingData(), advertiseCallback)
        true
    }.onFailure {
        PrismLogger.logWarning(TAG, "The Bluetooth LE controller could not start: " + it.message)
        onStatus("The Bluetooth LE controller could not start: " + (it.message ?: "unknown reason"))
    }.getOrDefault(false)

    /** Stops advertising and closes the server. Safe to call more than once. */
    fun stop() {
        running = false
        subscribed = false
        host = null
        val le = advertiser
        advertiser = null
        runCatching { le?.stopAdvertising(advertiseCallback) }
        val gatt = server
        server = null
        runCatching { gatt?.close() }
        report = null
    }

    /**
     * Tries the connection this feature would rather make: the console to its own pad.
     *
     * IT IS ATTEMPTED RATHER THAN ASSUMED IMPOSSIBLE. A Bluetooth device's reports go to a host,
     * and one controller is one link-layer endpoint, so a device paging itself into a connection is
     * not something the specification provides. Some vendors' stacks do surface their own
     * advertisement in a scan, so the honest thing is to look, try the connection, and report what
     * actually happened: that answer is what arms the meshnet failsafe, and it will differ from one
     * Bluetooth chip to the next.
     *
     * [onResult] is called exactly once, on the main thread, with a sentence for the log and the
     * status row.
     */
    fun attemptSelfConnect(onResult: (String) -> Unit) {
        val local = adapter
        if (local == null) {
            onResult("There is no Bluetooth adapter to connect with")
            return
        }
        val scanner = runCatching { local.bluetoothLeScanner }.getOrNull()
        if (scanner == null) {
            onResult("This Bluetooth stack offers no scanner, so the self connection was not attempted")
            return
        }
        val ownName = runCatching { local.name }.getOrNull()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val settled = java.util.concurrent.atomic.AtomicBoolean(false)
        var callback: ScanCallback? = null

        fun finish(message: String) {
            if (!settled.compareAndSet(false, true)) return
            runCatching { callback?.let { scanner.stopScan(it) } }
            handler.removeCallbacksAndMessages(null)
            PrismLogger.logInfo(TAG, message)
            onResult(message)
        }

        callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val device = result?.device ?: return
                val seen = runCatching { device.name }.getOrNull()
                if (ownName.isNullOrBlank() || seen != ownName) return
                if (!settled.compareAndSet(false, true)) return
                runCatching { scanner.stopScan(this) }
                handler.removeCallbacksAndMessages(null)
                // Seen. Now the part that decides it: a connection attempt to our own address.
                val outcome = java.util.concurrent.atomic.AtomicBoolean(false)
                fun report(message: String) {
                    if (!outcome.compareAndSet(false, true)) return
                    PrismLogger.logInfo(TAG, message)
                    onResult(message)
                }
                val gatt = runCatching {
                    device.connectGatt(
                        context,
                        false,
                        object : android.bluetooth.BluetoothGattCallback() {
                            override fun onConnectionStateChange(gatt: android.bluetooth.BluetoothGatt, status: Int, newState: Int) {
                                runCatching { gatt.close() }
                                if (newState == BluetoothProfile.STATE_CONNECTED) {
                                    report("The console connected to its own pad; the self connection works on this chip")
                                } else {
                                    report("The console refused a connection to itself (status " + status + ")")
                                }
                            }
                        },
                    )
                }.getOrNull()
                if (gatt == null) {
                    report("The console could not even open a connection to its own advertisement")
                    return
                }
                handler.postDelayed(
                    {
                        runCatching { gatt.close() }
                        report("The console never answered its own connection attempt")
                    },
                    4_000L,
                )
            }

            override fun onScanFailed(errorCode: Int) {
                finish("The scan for the console's own pad failed with error " + errorCode)
            }
        }

        val started = runCatching {
            scanner.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(HID_SERVICE)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                callback,
            )
        }
        if (started.isFailure) {
            finish("The scan could not start: " + (started.exceptionOrNull()?.message ?: "unknown reason"))
            return
        }
        handler.postDelayed(
            { finish("The console never saw its own pad in a scan, so it cannot connect to it") },
            SELF_CONNECT_TIMEOUT,
        )
    }

    /**
     * Sends one mapped control to the connected host.
     *
     * Returns whether the press reached a host, because the caller uses that to decide whether the
     * key was consumed: a pad nobody is connected to must not swallow the console's own buttons.
     */
    fun send(key: HandheldKey, down: Boolean, direction: HandheldKey.Direction?): Boolean {
        if (key.kind == HandheldKey.Kind.DPAD) {
            hat = if (down) hatFor(direction) else HidGamepad.HAT_NEUTRAL
        } else {
            val bit = HidGamepad.buttonBit(key)
            if (bit < 0) return false
            buttons = if (down) buttons or (1 shl bit) else buttons and (1 shl bit).inv()
        }
        return push()
    }

    /**
     * Sets the whole pad state and sends it, for callers that are not local buttons.
     *
     * The relay uses this: it receives a state from the mesh and forwards it to the pad it is
     * advertising, without knowing or caring which key moved.
     */
    fun applyState(hat: Int, buttons: Int): Boolean {
        this.hat = hat.coerceIn(0, HidGamepad.HAT_NEUTRAL)
        this.buttons = buttons
        return push()
    }

    private fun push(): Boolean {
        val device = host ?: return false
        if (!subscribed) return false
        val characteristic = report ?: return false
        val gatt = server ?: return false
        val value = HidGamepad.report(hat = hat, buttons = buttons)
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.notifyCharacteristicChanged(device, characteristic, false, value) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = value
                @Suppress("DEPRECATION")
                gatt.notifyCharacteristicChanged(device, characteristic, false)
            }
        }.getOrDefault(false)
    }

    private fun hatFor(direction: HandheldKey.Direction?): Int = when (direction) {
        HandheldKey.Direction.UP -> 0
        HandheldKey.Direction.RIGHT -> 2
        HandheldKey.Direction.DOWN -> 4
        HandheldKey.Direction.LEFT -> 6
        null -> HidGamepad.HAT_NEUTRAL
    }

    // ── The service ─────────────────────────────────────────────────────────

    private fun hidService(): BluetoothGattService {
        val service = BluetoothGattService(HID_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        // HID information: version 1.11, country 0, flags 0x03 (normally connectable, remote wake).
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                HID_INFORMATION,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ,
            ).apply { value = byteArrayOf(0x11, 0x01, 0x00, 0x03) },
        )

        service.addCharacteristic(
            BluetoothGattCharacteristic(
                REPORT_MAP,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ,
            ).apply { value = profile.descriptor() },
        )

        service.addCharacteristic(
            BluetoothGattCharacteristic(
                HID_CONTROL_POINT,
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE,
            ),
        )

        // Report protocol rather than boot protocol: the descriptor above is what the host parses.
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                PROTOCOL_MODE,
                BluetoothGattCharacteristic.PROPERTY_READ or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_READ or
                    BluetoothGattCharacteristic.PERMISSION_WRITE,
            ).apply { value = byteArrayOf(0x01) },
        )

        val input = BluetoothGattCharacteristic(
            REPORT,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        ).apply { value = HidGamepad.report() }
        // Which report this characteristic carries: id 0 (the descriptor declares none), input.
        input.addDescriptor(
            BluetoothGattDescriptor(
                REPORT_REFERENCE,
                BluetoothGattDescriptor.PERMISSION_READ,
            ).apply { value = byteArrayOf(HidGamepad.REPORT_ID.toByte(), 0x01) },
        )
        service.addCharacteristic(input)
        report = input
        return service
    }

    private fun deviceInformationService(): BluetoothGattService {
        val service = BluetoothGattService(DEVICE_INFO, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(text(MANUFACTURER, profile.provider))
        service.addCharacteristic(text(MODEL, profile.sdpName))
        // PnP ID: vendor source 0x02 (USB implementer's forum), and a vendor id of zero because
        // Prism owns no assigned number. A host that reads it shows a name rather than "unknown".
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                PNP_ID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ,
            ).apply { value = byteArrayOf(0x02, 0x00, 0x00, 0x01, 0x00) },
        )
        return service
    }

    private fun text(id: UUID, content: String) = BluetoothGattCharacteristic(
        id,
        BluetoothGattCharacteristic.PROPERTY_READ,
        BluetoothGattCharacteristic.PERMISSION_READ,
    ).apply { value = content.toByteArray() }

    private val callback = object : BluetoothGattServerCallback() {

        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                PrismLogger.logWarning(TAG, "A HID service was refused: " + status)
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    host = device
                    // The report goes out as soon as the host subscribes, so that a host which reads
                    // the state of a pad on connect sees a resting one rather than nothing.
                    onStatus("Connected to " + (nameOf(device) ?: "a Bluetooth host"))
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (host == device) {
                        host = null
                        subscribed = false
                    }
                    onStatus("Waiting for a host: pair " + profile.sdpName + " from its Bluetooth screen")
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (descriptor.uuid == CCCD && value.isNotEmpty()) {
                subscribed = (value[0].toInt() and 0x01) != 0
                if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                if (subscribed) {
                    host = device
                    push()
                }
                return
            }
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val value = characteristic.value ?: ByteArray(0)
            val slice = if (offset >= value.size) ByteArray(0) else value.copyOfRange(offset, value.size)
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            // Protocol mode and the control point are writes with no answer expected, but one that
            // does ask has to be answered or the host waits forever.
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            PrismLogger.logInfo(TAG, "The host set the report MTU to " + mtu)
        }
    }

    private fun nameOf(device: BluetoothDevice): String? = runCatching { device.name }.getOrNull()

    private fun advertisingSettings() = AdvertiseSettings.Builder()
        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
        .setConnectable(true)
        .setTimeout(0)
        .build()

    private fun advertisingData() = AdvertiseData.Builder()
        // The HID service in the advertisement is what makes a host classify this as a controller
        // rather than as an unknown peripheral it would have to be told to connect to.
        .addServiceUuid(ParcelUuid(HID_SERVICE))
        .setIncludeDeviceName(true)
        .setIncludeTxPowerLevel(false)
        .build()

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            onStatus(
                "Advertising " + profile.sdpName + " over Bluetooth LE: pair it from the other " +
                    "device's Bluetooth screen",
            )
        }

        override fun onStartFailure(errorCode: Int) {
            running = false
            PrismLogger.logWarning(TAG, "Advertising failed: " + errorCode)
            onStatus(
                when (errorCode) {
                    ADVERTISE_FAILED_DATA_TOO_LARGE ->
                        "The advertisement was refused as too large, so no controller is offered"
                    ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ->
                        "This device is already advertising something else, so no controller is offered"
                    ADVERTISE_FAILED_ALREADY_STARTED,
                    ADVERTISE_FAILED_INTERNAL_ERROR,
                    ->
                        "The Bluetooth stack refused the advertisement, so no controller is offered"
                    else ->
                        "The Bluetooth stack refused the advertisement (" + errorCode + ")"
                },
            )
        }
    }

    private fun hasPermissions(): Boolean {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
        }
        return needed.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private companion object {
        private const val TAG = "PrismHandheld"

        /** How long the self connection is given before it is treated as having failed. */
        private const val SELF_CONNECT_TIMEOUT = 6_000L

        /** The standard HID service, the same one a BLE mouse or keyboard presents. */
        val HID_SERVICE: UUID = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb")
        private val HID_INFORMATION = UUID.fromString("00002a4a-0000-1000-8000-00805f9b34fb")
        private val REPORT_MAP = UUID.fromString("00002a4b-0000-1000-8000-00805f9b34fb")
        private val HID_CONTROL_POINT = UUID.fromString("00002a4c-0000-1000-8000-00805f9b34fb")
        private val REPORT = UUID.fromString("00002a4d-0000-1000-8000-00805f9b34fb")
        private val PROTOCOL_MODE = UUID.fromString("00002a4e-0000-1000-8000-00805f9b34fb")
        private val REPORT_REFERENCE = UUID.fromString("00002908-0000-1000-8000-00805f9b34fb")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val DEVICE_INFO = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
        private val MANUFACTURER = UUID.fromString("00002a29-0000-1000-8000-00805f9b34fb")
        private val MODEL = UUID.fromString("00002a24-0000-1000-8000-00805f9b34fb")
        private val PNP_ID = UUID.fromString("00002a50-0000-1000-8000-00805f9b34fb")
    }
}

/** The GATT status the stack returns for a notification it accepted. */
private object BluetoothStatusCodes {
    const val SUCCESS = 0
}
