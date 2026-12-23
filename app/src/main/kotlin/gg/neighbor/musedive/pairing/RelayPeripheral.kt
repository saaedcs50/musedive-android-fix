// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import gg.neighbor.musedive.core.muse.MuseBleConstants
import gg.neighbor.musedive.core.pairing.RelayHandshake
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * This phone as a borrowed pairing relay: it advertises the Muse setup service and forwards BLE packets
 * to the owner's phone over the local network, the Android equivalent of the Mac relay script. It holds
 * no Muse account, no SDK token and no pairing keys; the setup stays encrypted between the Muse app and
 * the owner's phone. Stop it as soon as pairing finishes.
 */
@SuppressLint("MissingPermission")
class RelayPeripheral(
    private val context: Context,
    private val host: String,
    private val port: Int,
    private val code: String,
) {
    sealed class State {
        data object Idle : State()
        data object Connecting : State()
        data object Advertising : State()
        data object Connected : State()
        data object Done : State()
        data class Failed(val reason: String) : State()
    }

    val state = MutableStateFlow<State>(State.Idle)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val lock = Any()
    private var server: BluetoothGattServer? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var device: BluetoothDevice? = null
    private var savedAdapterName: String? = null
    private var renamedTo: String? = null
    private var mtu = DEFAULT_MTU
    private val queue = ArrayDeque<ByteArray>()
    private var sending = false
    private var last = ByteArray(0)
    private var result: Int? = null
    private val prepared = ByteArrayOutputStream()
    @Volatile private var socket: Socket? = null
    @Volatile private var writer: DataOutputStream? = null

    private val advertising = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) = fail("advertise_$errorCode")
    }

    fun start() {
        if (state.value is State.Connecting || state.value is State.Advertising ||
            state.value is State.Connected
        ) return
        state.value = State.Connecting
        scope.launch {
            try {
                val connected = withContext(Dispatchers.IO) {
                    Socket(host, port).apply {
                        soTimeout = 180_000
                        RelayHandshake.present(outputStream, code)
                        val header = ByteArray(4)
                        DataInputStream(inputStream).readFully(header)
                        check(header.contentEquals("MD01".toByteArray(Charsets.US_ASCII))) { "relay header" }
                    }
                }
                socket = connected
                writer = DataOutputStream(connected.outputStream)
                launch(Dispatchers.IO) { readReplies(connected) }
                withContext(Dispatchers.Main) { advertise() }
                delay(TIMEOUT_MS)
                if (state.value !is State.Done) fail("timeout")
            } catch (_: Exception) {
                if (state.value !is State.Done) fail("relay_unreachable")
            }
        }
    }

    private fun advertise() {
        val adapter = manager?.adapter
        val advertiser = adapter?.bluetoothLeAdvertiser
        if (adapter == null || !adapter.isEnabled || advertiser == null) return fail("bluetooth_unavailable")
        if (!renameAdapter(adapter)) return fail("bluetooth_name_unavailable")
        val gatt = manager.openGattServer(context, callback) ?: return fail("gatt_unavailable")
        server = gatt
        gatt.addService(setupService())
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(UUID.fromString(MuseBleConstants.SERVICE_UUID)))
            .addManufacturerData(
                MuseBleConstants.LINK_SETUP_COMPANY_ID,
                byteArrayOf(MuseBleConstants.LINK_ADV_BLE_GADGET),
            )
            .build()
        val name = adapter.name.orEmpty()
        val response = AdvertiseData.Builder()
            .setIncludeDeviceName(name.toByteArray().size <= MAX_NAME_BYTES).build()
        advertiser.startAdvertising(settings, data, response, advertising)
        state.value = State.Advertising
        sendWord(0) // ready, like the Mac script
    }

    fun stop(final: State = State.Idle) {
        runCatching { manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertising) }
        restoreAdapterName()
        runCatching { server?.close() }
        server = null
        runCatching { socket?.close() }
        socket = null
        writer = null
        if (state.value !is State.Done) state.value = final
        scope.cancel()
    }

    private fun fail(reason: String) {
        if (state.value is State.Done) return
        stop(State.Failed(reason))
    }

    private fun renameAdapter(adapter: android.bluetooth.BluetoothAdapter): Boolean {
        val current = adapter.name.orEmpty()
        if (current.startsWith("MuseGadget") || current.startsWith("MG-")) return true
        val suffix = "%06X".format(SecureRandom().nextInt(0x1000000))
        val wanted = "MuseGadget-$suffix"
        savedAdapterName = current
        val renamed = runCatching { adapter.setName(wanted) }.getOrDefault(false) && adapter.name == wanted
        if (!renamed) {
            savedAdapterName = null
            return false
        }
        renamedTo = wanted
        return true
    }

    private fun restoreAdapterName() {
        val saved = savedAdapterName ?: return
        val renamed = renamedTo
        savedAdapterName = null
        renamedTo = null
        val adapter = manager?.adapter ?: return
        if (adapter.name == renamed) runCatching { adapter.setName(saved) }
    }

    private fun setupService(): BluetoothGattService {
        val service = BluetoothGattService(
            UUID.fromString(MuseBleConstants.SERVICE_UUID), BluetoothGattService.SERVICE_TYPE_PRIMARY,
        )
        val rx = BluetoothGattCharacteristic(
            UUID.fromString(MuseBleConstants.RX_UUID),
            BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        val notify = BluetoothGattCharacteristic(
            UUID.fromString(MuseBleConstants.TX_UUID),
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        notify.addDescriptor(
            BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or
                BluetoothGattDescriptor.PERMISSION_WRITE),
        )
        service.addCharacteristic(rx)
        service.addCharacteristic(notify)
        tx = notify
        return service
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(dev: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                synchronized(lock) {
                    if (device == null) device = dev
                }
                if (state.value is State.Advertising) state.value = State.Connected
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                val wasOwner = synchronized(lock) {
                    val owner = device?.address == dev.address
                    if (owner) {
                        device = null
                        queue.clear()
                        sending = false
                    }
                    owner
                }
                if (!wasOwner) return
                when (result) {
                    0 -> stop(State.Done)
                    null -> {
                        // Muse may retry the exchange; tell the owner's phone and advertise again.
                        sendWord(0)
                        if (state.value is State.Connected) state.value = State.Advertising
                    }
                    else -> fail("rejected")
                }
            }
        }

        override fun onMtuChanged(dev: BluetoothDevice, newMtu: Int) {
            synchronized(lock) { mtu = newMtu.coerceAtMost(MAX_MTU) }
        }

        override fun onCharacteristicWriteRequest(
            dev: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            val bytes = value ?: ByteArray(0)
            if (preparedWrite) synchronized(lock) { prepared.write(bytes) } else forward(bytes)
            if (responseNeeded) server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, bytes)
        }

        override fun onExecuteWrite(dev: BluetoothDevice, requestId: Int, execute: Boolean) {
            val whole = synchronized(lock) { prepared.toByteArray().also { prepared.reset() } }
            if (execute && whole.isNotEmpty()) forward(whole)
            server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onDescriptorWriteRequest(
            dev: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (responseNeeded) server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
        }

        override fun onCharacteristicReadRequest(
            dev: BluetoothDevice, requestId: Int, offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val value = synchronized(lock) { last }
            val slice = if (offset in 0..value.size) value.copyOfRange(offset, value.size) else ByteArray(0)
            server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        override fun onNotificationSent(dev: BluetoothDevice, status: Int) {
            synchronized(lock) { sending = false }
            pump()
        }
    }

    private fun forward(write: ByteArray) {
        if (write.isEmpty() || write.size > MAX_WRITE_BYTES) return
        val limit = synchronized(lock) { (mtu - 3).coerceIn(20, 160) }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val out = writer ?: return@runCatching
                synchronized(out) {
                    out.writeShort(write.size)
                    out.writeShort(limit)
                    out.write(write)
                    out.flush()
                }
            }.onFailure { fail("relay_unreachable") }
        }
    }

    private fun sendWord(value: Int) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val out = writer ?: return@runCatching
                synchronized(out) {
                    out.writeShort(value)
                    out.flush()
                }
            }
        }
    }

    private fun readReplies(connected: Socket) {
        try {
            val reader = DataInputStream(connected.inputStream)
            while (true) {
                val size = reader.readUnsignedShort()
                if (size == 0 || size == 65535) {
                    result = size
                    pump()
                    scope.launch {
                        delay(LINGER_MS)
                        if (size == 0) stop(State.Done) else fail("rejected")
                    }
                    return
                }
                require(size <= 512)
                val packet = ByteArray(size).also { reader.readFully(it) }
                synchronized(lock) { queue.add(packet) }
                pump()
            }
        } catch (_: Exception) {
            if (state.value !is State.Done && result == null) fail("relay_unreachable")
        }
    }

    private fun pump() {
        val (dev, packet, characteristic) = synchronized(lock) {
            if (sending) return
            val d = device ?: return
            val c = tx ?: return
            val p = queue.removeFirstOrNull() ?: return
            sending = true
            last = p
            Triple(d, p, c)
        }
        val gatt = server ?: return
        val queued = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.notifyCharacteristicChanged(dev, characteristic, false, packet) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = packet
            @Suppress("DEPRECATION")
            gatt.notifyCharacteristicChanged(dev, characteristic, false)
        }
        if (!queued) synchronized(lock) { sending = false }
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val DEFAULT_MTU = 23
        const val MAX_MTU = 185
        const val MAX_NAME_BYTES = 29
        const val MAX_WRITE_BYTES = 8192
        const val TIMEOUT_MS = 5 * 60 * 1000L
        const val LINGER_MS = 3_000L
    }
}
