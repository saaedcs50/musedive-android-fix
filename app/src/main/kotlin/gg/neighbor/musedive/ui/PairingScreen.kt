// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import gg.neighbor.musedive.R
import gg.neighbor.musedive.core.pairing.PairingFile
import gg.neighbor.musedive.core.pairing.PairingStart
import gg.neighbor.musedive.pairing.BlePairingPeripheral
import gg.neighbor.musedive.pairing.PairingImport
import gg.neighbor.musedive.core.pairing.RelayHandshake
import gg.neighbor.musedive.pairing.LanPairing
import gg.neighbor.musedive.pairing.MacPairing
import gg.neighbor.musedive.pairing.RelayPeripheral
import gg.neighbor.musedive.pairing.PairingService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.ui.theme.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch


@Composable
internal fun ManualPairing(onBack: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var imported by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        message = resources.getString(R.string.pair_checking)
        scope.launch {
            val result = PairingImport.import(context, uri)
            message = resources.getString(importText(result), (result as? PairingImport.Result.Paired)?.vmName ?: "")
            imported = uri.takeIf { result is PairingImport.Result.Paired }
        }
    }

    PageColumn {
        PageTop(stringResource(R.string.pair_title), onBack)
        if (BluetoothPairing()) return@PageColumn
        SectionHeading("02", stringResource(R.string.pair_file_title))
        Text(stringResource(R.string.pair_file_body))
        Text(stringResource(R.string.pair_file_warning), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 12.dp))
        Key(fill = Signal.hero, onClick = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }) {
            Text(stringResource(R.string.pair_import))
        }
        message?.let { Text(it, Modifier.padding(top = 12.dp)) }
        RelayClient()
        imported?.let { uri ->
            Text(stringResource(R.string.pair_delete_prompt))
            Key(onClick = {
                scope.launch {
                    val deleted = PairingImport.deleteSource(context, uri)
                    message = resources.getString(if (deleted) R.string.pair_deleted else R.string.pair_delete_failed)
                    imported = null
                }
            }) { Text(stringResource(R.string.pair_delete)) }
        }
    }
}

internal fun importText(result: PairingImport.Result) = when (result) {
    is PairingImport.Result.Paired -> R.string.pair_ok
    PairingImport.Result.Storage -> R.string.mac_storage
    PairingImport.Result.Unreadable -> R.string.pair_error_unreadable
    PairingImport.Result.AuthFailed -> R.string.pair_error_auth
    PairingImport.Result.NoNetwork -> R.string.pair_error_network
    is PairingImport.Result.Rejected -> when (result.reason) {
        PairingFile.Reason.TOO_LARGE -> R.string.pair_error_too_large
        PairingFile.Reason.NOT_JSON -> R.string.pair_error_not_json
        PairingFile.Reason.MISSING_FIELD -> R.string.pair_error_missing
        PairingFile.Reason.HOST_NOT_ALLOWED -> R.string.pair_error_host
    }
}

@Composable
private fun BluetoothPairing(): Boolean {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(PairMode.RELAY) }
    var macJob by remember { mutableStateOf<Job?>(null) }
    var macState by remember { mutableStateOf<MacPairing.State?>(null) }
    var lanJob by remember { mutableStateOf<Job?>(null) }
    var lanState by remember { mutableStateOf<LanPairing.State?>(null) }
    val paired by context.museDive.pairing.paired.collectAsState()
    var token by remember { mutableStateOf("") }
    var peripheral by remember { mutableStateOf<BlePairingPeripheral?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { peripheral?.stop() } }
    val focus = LocalFocusManager.current
    fun start(afterRequest: Boolean, request: (Array<String>) -> Unit) {
        focus.clearFocus()
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
                .filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        } else emptyList()
        when (PairingStart.decide(token, needed.isEmpty(), afterRequest)) {
            PairingStart.INVALID -> problem = resources.getString(R.string.pair_ble_token_invalid)
            PairingStart.DENIED -> problem = resources.getString(R.string.pair_ble_permission)
            PairingStart.REQUEST -> request(needed.toTypedArray())
            PairingStart.START -> {
                problem = null
                peripheral?.stop()
                val next = BlePairingPeripheral(context, token.trim())
                peripheral = next
                try {
                    next.start()
                    if (next.state.value !is BlePairingPeripheral.State.Failed) token = ""
                } catch (_: SecurityException) {
                    next.stop()
                    problem = resources.getString(R.string.pair_ble_permission)
                }
            }
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        start(afterRequest = true) {}
    }

    val status = macState
    if (status != null) {
        val text = when (status) {
            MacPairing.State.Waiting -> stringResource(R.string.mac_wait)
            MacPairing.State.Advertising -> stringResource(R.string.mac_ready)
            MacPairing.State.Checking -> stringResource(R.string.pair_checking)
            MacPairing.State.Failed -> stringResource(R.string.mac_failed)
            MacPairing.State.Rejected -> stringResource(R.string.pair_error_auth)
            is MacPairing.State.Offline -> stringResource(R.string.pair_error_network) + " (" + status.reason + ")"
            MacPairing.State.Storage -> stringResource(R.string.mac_storage)
            is MacPairing.State.Paired -> stringResource(R.string.pair_ok, status.vm)
        }
        Text(text)
        val running = status == MacPairing.State.Waiting || status == MacPairing.State.Advertising ||
            status == MacPairing.State.Checking
        if (status !is MacPairing.State.Paired) {
            Key(onClick = {
                macJob?.cancel()
                macState = null
            }) { Text(stringResource(if (running) R.string.pair_ble_stop else R.string.mac_retry)) }
        }
        return true
    }
    val lanStatus = lanState
    if (lanStatus != null) {
        val text = when (lanStatus) {
            is LanPairing.State.Listening -> stringResource(
                R.string.relay_listening, lanStatus.address, lanStatus.port, lanStatus.code,
            )
            LanPairing.State.Advertising -> stringResource(R.string.relay_ready)
            LanPairing.State.Checking -> stringResource(R.string.pair_checking)
            LanPairing.State.Failed -> stringResource(R.string.relay_failed)
            LanPairing.State.Rejected -> stringResource(R.string.pair_error_auth)
            is LanPairing.State.Offline -> stringResource(R.string.pair_error_network) + " (" + lanStatus.reason + ")"
            LanPairing.State.Storage -> stringResource(R.string.mac_storage)
            is LanPairing.State.Paired -> stringResource(R.string.pair_ok, lanStatus.vm)
        }
        Text(text)
        val running = lanStatus is LanPairing.State.Listening || lanStatus == LanPairing.State.Advertising ||
            lanStatus == LanPairing.State.Checking
        if (lanStatus !is LanPairing.State.Paired) {
            Key(onClick = {
                lanJob?.cancel()
                lanState = null
            }) { Text(stringResource(if (running) R.string.pair_ble_stop else R.string.mac_retry)) }
        }
        return true
    }
    SectionHeading(
        "01",
        stringResource(
            when (mode) {
                PairMode.MAC -> R.string.mac_title
                PairMode.RELAY -> R.string.relay_title
                PairMode.BLE -> R.string.pair_ble_title
            },
        ),
    )
    val current = peripheral
    val state = current?.state?.collectAsState()?.value
    if (current == null || state is BlePairingPeripheral.State.Failed || state is BlePairingPeripheral.State.Idle) {
        Text(
            stringResource(
                when (mode) {
                    PairMode.MAC -> R.string.mac_body
                    PairMode.RELAY -> R.string.relay_body
                    PairMode.BLE -> R.string.pair_ble_body
                },
            ),
        )
        Key(onClick = {
            mode = when (mode) {
                PairMode.RELAY -> PairMode.MAC
                PairMode.MAC -> PairMode.BLE
                PairMode.BLE -> PairMode.RELAY
            }
            problem = null
        }) {
            Text(
                stringResource(
                    when (mode) {
                        PairMode.RELAY -> R.string.mac_title
                        PairMode.MAC -> R.string.mac_other
                        PairMode.BLE -> R.string.relay_title
                    },
                ),
            )
        }
        if (mode != PairMode.BLE && paired) {
            Text(stringResource(R.string.mac_existing))
            return false
        }
        val sdkPage = "https://gadgets.muse.ai/settings/sdk-tokens"
        Key(onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sdkPage)))
            } catch (_: ActivityNotFoundException) {
                problem = sdkPage
            }
        }) { Text(stringResource(R.string.pair_sdk_open)) }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedTextField(
            value = token,
            onValueChange = { token = it; problem = null },
            label = { Text(stringResource(R.string.pair_ble_token)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Key(fill = Signal.hero, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), onClick = {
            if (token.isBlank()) {
                // Read plain text only on explicit request. Never resolve clipboard URIs or retain unrelated text.
                val pasted = try {
                    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    PairingStart.pasted(clip?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.text)
                } catch (_: SecurityException) {
                    null
                }
                if (pasted == null) {
                    problem = resources.getString(R.string.pair_ble_token_invalid)
                    return@Key
                }
                token = pasted
            }
            if (mode != PairMode.BLE) {
                val sdk = PairingStart.pasted(token)
                if (sdk == null) {
                    problem = resources.getString(R.string.pair_ble_token_invalid)
                    return@Key
                }
                focus.clearFocus()
                token = ""
                problem = null
                peripheral?.stop()
                peripheral = null
                if (mode == PairMode.MAC) {
                    macState = MacPairing.State.Waiting
                    macJob = scope.launch {
                        val job = coroutineContext[Job]
                        try {
                            PairingService.duringSetup(context) {
                                MacPairing(context).run(sdk) { if (job?.isActive == true) macState = it }
                            }
                        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                            macState = MacPairing.State.Failed
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: IllegalStateException) {
                            macState = MacPairing.State.Failed
                        } catch (_: SecurityException) {
                            macState = MacPairing.State.Failed
                        }
                    }
                } else {
                    lanJob = scope.launch {
                        val job = coroutineContext[Job]
                        try {
                            PairingService.duringSetup(context) {
                                LanPairing(context).run(sdk) { if (job?.isActive == true) lanState = it }
                            }
                        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                            lanState = LanPairing.State.Failed
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: IllegalStateException) {
                            lanState = LanPairing.State.Failed
                        } catch (_: SecurityException) {
                            lanState = LanPairing.State.Failed
                        }
                    }
                }
            } else start(afterRequest = false) { permissions.launch(it) }
        }) {
            Text(
                stringResource(
                    if (token.isBlank()) R.string.pair_ble_paste else when (mode) {
                        PairMode.MAC -> R.string.mac_start
                        PairMode.RELAY -> R.string.relay_start
                        PairMode.BLE -> R.string.pair_ble_start
                    },
                ),
            )
        }
    } else if (state !is BlePairingPeripheral.State.Paired) {
        Key(modifier = Modifier.padding(top = 8.dp), onClick = { current.stop() }) { Text(stringResource(R.string.pair_ble_stop)) }
    }
    val line = when (state) {
        BlePairingPeripheral.State.Advertising -> stringResource(R.string.pair_ble_waiting)
        BlePairingPeripheral.State.Connected -> stringResource(R.string.pair_ble_connected)
        is BlePairingPeripheral.State.Paired -> stringResource(R.string.pair_ok, state.vmName)
        is BlePairingPeripheral.State.Failed -> if (problem == null) stringResource(R.string.pair_ble_failed, state.reason) else null
        else -> null
    }
    line?.let { Text(it, Modifier.padding(top = 8.dp)) }
    return state is BlePairingPeripheral.State.Advertising || state is BlePairingPeripheral.State.Connected
}

private enum class PairMode { MAC, RELAY, BLE }

/** The borrowed phone's half: address + one-time code from the owner's phone, no account or token. */
@Composable
private fun RelayClient() {
    val context = LocalContext.current
    val resources = LocalResources.current
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var relay by remember { mutableStateOf<RelayPeripheral?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { relay?.stop() } }
    fun start(afterRequest: Boolean, request: (Array<String>) -> Unit) {
        val parts = address.trim().split(":")
        val port = parts.getOrNull(1)?.toIntOrNull()
        if (parts.size != 2 || parts[0].isBlank() || port == null || port !in 1..65535 ||
            !RelayHandshake.isCode(code.trim())
        ) {
            problem = resources.getString(R.string.relay_client_invalid)
            return
        }
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
                .filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        } else emptyList()
        if (needed.isNotEmpty() && !afterRequest) {
            request(needed.toTypedArray())
            return
        }
        if (needed.isNotEmpty()) {
            problem = resources.getString(R.string.pair_ble_permission)
            return
        }
        problem = null
        relay?.stop()
        val next = RelayPeripheral(context, parts[0], port, code.trim())
        relay = next
        try {
            next.start()
        } catch (_: SecurityException) {
            next.stop()
            problem = resources.getString(R.string.pair_ble_permission)
        }
    }
    val permissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { start(afterRequest = true) {} }
    SectionHeading("03", stringResource(R.string.relay_client_title))
    Text(stringResource(R.string.relay_client_body))
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val current = relay
    val state = current?.state?.collectAsState()?.value
    if (current == null || state is RelayPeripheral.State.Failed || state is RelayPeripheral.State.Idle) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it; problem = null },
            label = { Text(stringResource(R.string.relay_client_address)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it; problem = null },
            label = { Text(stringResource(R.string.relay_client_code)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Key(
            fill = Signal.hero,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            onClick = { start(afterRequest = false) { permissions.launch(it) } },
        ) { Text(stringResource(R.string.relay_client_start)) }
    } else if (state !is RelayPeripheral.State.Done) {
        Key(modifier = Modifier.padding(top = 8.dp), onClick = { current.stop() }) {
            Text(stringResource(R.string.pair_ble_stop))
        }
    }
    val line = when (state) {
        RelayPeripheral.State.Connecting -> stringResource(R.string.relay_client_connecting)
        RelayPeripheral.State.Advertising -> stringResource(R.string.relay_client_advertising)
        RelayPeripheral.State.Connected -> stringResource(R.string.relay_client_connected)
        RelayPeripheral.State.Done -> stringResource(R.string.relay_client_done)
        is RelayPeripheral.State.Failed ->
            if (problem == null) stringResource(R.string.relay_client_failed, state.reason) else null
        else -> null
    }
    line?.let { Text(it, Modifier.padding(top = 8.dp)) }
}
