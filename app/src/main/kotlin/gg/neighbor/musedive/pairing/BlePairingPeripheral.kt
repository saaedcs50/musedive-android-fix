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
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.muse.MuseBleConstants
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.pairing.PairingCheck
import gg.neighbor.musedive.core.pairing.PairingResponder
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * This phone as a Muse gadget over Bluetooth, for a Muse app on another device (DESIGN.md 10.2): the SDK's setup
 * service as a GATT server, with all message handling in core's [PairingResponder].
 *
 * Discovery needs the full Link setup advertisement, not just the service UUID: the Muse app's scanner lists
 * `MuseGadget-XXXXXX` names carrying the Link manufacturer flag (Gadget setup v2). Android cannot advertise a
 * custom local name, so the adapter is renamed for the pairing window and restored afterwards. A phone still
 * cannot pair with a Muse app running on itself; that is what the Mac relay is for.
 */
@SuppressLint("MissingPermission")
class BlePairingPeripheral(private val context: Context, sdkToken: String) {
    sealed class State {
        data object Idle : State()
        data object Advertising : State()
        data object Connected : State()
        data class Paired(val vmName: String) : State()
        data class Failed(val reason: String) : State()
    }

    val state = MutableStateFlow<State>(State.Idle)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val responder = PairingResponder(PairingResponder.newSession(sdkToken.trim(), BuildConfig.VERSION_NAME), sdkToken.trim())
    private val lock = Any()
    private var server: BluetoothGattServer? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var device: BluetoothDevice? = null
    private var savedAdapterName: String? = null
    private var renamedTo: String? = null
    private var mtu = DEFAULT_MTU
    private val queue = ArrayDeque<ByteArray>()
    private var sending = false
    private val prepared = ByteArrayOutputStream()

    private val advertising = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            restoreAdapterName()
            runCatching { server?.close() }
            server = null
            state.value = State.Failed("advertise_$errorCode")
        }
    }

    fun start() {
        if (state.value is State.Advertising || state.value is State.Connected) return
        val adapter = manager?.adapter
        val advertiser = adapter?.bluetoothLeAdvertiser
        if (adapter == null || !adapter.isEnabled || advertiser == null) {
            state.value = State.Failed("bluetooth_unavailable")
            return
        }
        if (!renameAdapterForPairing(adapter)) {
            // Without a MuseGadget- name the Muse app's scanner never lists this phone; fail now instead of
            // leaving the owner waiting out the advertising timeout.
            state.value = State.Failed("bluetooth_name_unavailable")
            return
        }
        val gatt = manager.openGattServer(context, callback) ?: return run {
            restoreAdapterName()
            state.value = State.Failed("gatt_unavailable")
        }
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
        val response = AdvertiseData.Builder().setIncludeDeviceName(name.toByteArray().size <= MAX_NAME_BYTES).build()
        advertiser.startAdvertising(settings, data, response, advertising)
        state.value = State.Advertising
        scope.launch {
            delay(TIMEOUT_MS)
            if (state.value !is State.Paired) stop(State.Failed("timeout"))
        }
    }

    fun stop(final: State = State.Idle) {
        runCatching { manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertising) }
        restoreAdapterName()
        runCatching { server?.close() }
        server = null
        if (state.value !is State.Paired) state.value = final
        scope.cancel()
    }

    /**
     * Rename the adapter to this session's `MuseGadget-XXXXXX` name. Returns false when the name cannot be set
     * and the current name is not one the Muse scanner accepts. A name the owner already chose in that form is
     * left alone (and never "restored").
     */
    private fun renameAdapterForPairing(adapter: android.bluetooth.BluetoothAdapter): Boolean {
        val current = adapter.name.orEmpty()
        if (current.startsWith("MuseGadget") || current.startsWith("MG-")) return true
        val wanted = MuseBleConstants.advertisedName(responder.session.nodeId)
        savedAdapterName = current
        val renamed = runCatching { adapter.setName(wanted) }.getOrDefault(false) && adapter.name == wanted
        if (!renamed) {
            savedAdapterName = null
            return false
        }
        renamedTo = wanted
        return true
    }

    /** Put the owner's Bluetooth name back, unless they changed it themselves during pairing. */
    private fun restoreAdapterName() {
        val saved = savedAdapterName ?: return
        val renamed = renamedTo
        savedAdapterName = null
        renamedTo = null
        val adapter = manager?.adapter ?: return
        if (adapter.name == renamed) runCatching { adapter.setName(saved) }
    }

    private fun setupService(): BluetoothGattService {
        val service = BluetoothGattService(UUID.fromString(MuseBleConstants.SERVICE_UUID), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(
            UUID.fromString(MuseBleConstants.RX_UUID),
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        val notify = BluetoothGattCharacteristic(
            UUID.fromString(MuseBleConstants.TX_UUID),
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        notify.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(rx)
        service.addCharacteristic(notify)
        tx = notify
        return service
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(dev: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                synchronized(lock) { device = dev }
                if (state.value is State.Advertising) state.value = State.Connected
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                synchronized(lock) {
                    device = null
                    queue.clear()
                    sending = false
                    responder.disconnected()
                }
                if (state.value is State.Connected) state.value = State.Advertising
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
            if (preparedWrite) synchronized(lock) { prepared.write(bytes) } else receive(bytes)
            if (responseNeeded) server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, bytes)
        }

        override fun onExecuteWrite(dev: BluetoothDevice, requestId: Int, execute: Boolean) {
            val whole = synchronized(lock) { prepared.toByteArray().also { prepared.reset() } }
            if (execute && whole.isNotEmpty()) receive(whole)
            server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onDescriptorWriteRequest(
            dev: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (responseNeeded) server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
        }

        override fun onCharacteristicReadRequest(dev: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            server?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
        }

        override fun onNotificationSent(dev: BluetoothDevice, status: Int) {
            synchronized(lock) { sending = false }
            pump()
        }
    }

    private fun receive(write: ByteArray) {
        val step = synchronized(lock) { responder.receive(write) }
        send(step.outgoing)
        step.provisioned?.let(::provisioned)
    }

    private fun provisioned(record: MusePairingRecord) = scope.launch {
        when (val checked = PairingCheck.verify(record)) {
            is PairingCheck.Result.Ok -> {
                val saved = runCatching { context.museDive.pairing.save(checked.record) }.isSuccess
                send(synchronized(lock) { if (saved) responder.verified(true) else responder.storageFailed() })
                if (saved) {
                    state.value = State.Paired(checked.vmName)
                    MuseLinkService.instance?.restartLink()
                    delay(LINGER_MS)
                    stop()
                }
            }
            else -> {
                checked.rotated?.let { runCatching { context.museDive.pairing.save(it) } }
                send(synchronized(lock) { responder.verified(false) })
            }
        }
    }

    private fun send(messages: List<PairingResponder.Outgoing>) {
        synchronized(lock) { messages.forEach { queue.addAll(it.packets(mtu)) } }
        pump()
    }

    /** One notification at a time; the next goes out from onNotificationSent. */
    private fun pump() {
        val (dev, packet, characteristic) = synchronized(lock) {
            if (sending) return
            val d = device ?: return
            val c = tx ?: return
            val p = queue.removeFirstOrNull() ?: return
            sending = true
            Triple(d, p, c)
        }
        val gatt = server ?: return
        val queued = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.notifyCharacteristicChanged(dev, characteristic, false, packet) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = packet
            @Suppress("DEPRECATION")
            gatt.notifyCharacteristicChanged(dev, characteristic, false)
        }
        // A refused notification never reports back; the Muse app retries the exchange after a disconnect.
        if (!queued) synchronized(lock) { sending = false }
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val DEFAULT_MTU = 23
        /** The Mac script's cap; larger MTUs gain nothing for these short messages. */
        const val MAX_MTU = 185
        /** A legacy scan response holds 31 bytes; the name field takes 2 of them. */
        const val MAX_NAME_BYTES = 29
        const val TIMEOUT_MS = 10 * 60 * 1000L
        /** Lets the last notification reach the Muse app before the server closes. */
        const val LINGER_MS = 3_000L
    }
}
