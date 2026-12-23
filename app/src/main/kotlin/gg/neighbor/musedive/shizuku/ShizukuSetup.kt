// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Optional Shizuku shortcut through setup. Shizuku (started by the owner through wireless debugging or ADB)
 * lends MuseDive the shell identity for a fixed list of setup actions; it is never required, and pairing
 * still needs the Mac relay or Muse on another device — Shizuku cannot advertise Bluetooth to this same phone.
 */
object ShizukuSetup {
    const val REQUEST_CODE = 0x4d44

    sealed class State {
        data object Unavailable : State()
        data object NeedsPermission : State()
        data class Ready(val uid: Int) : State()
        data object Running : State()
        data class Done(val report: String) : State()
        data class Failed(val reason: String) : State()
    }

    fun state(): State {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return State.Unavailable
        return try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                State.Ready(Shizuku.getUid())
            } else {
                State.NeedsPermission
            }
        } catch (_: Exception) {
            State.Unavailable
        }
    }

    fun requestPermission() {
        runCatching { Shizuku.requestPermission(REQUEST_CODE) }
    }

    suspend fun run(context: Context): State {
        val args = Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShizukuSetupService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("shizuku-setup")
            .version(BuildConfig.VERSION_CODE)
            .tag("musedive-setup")
        val service = withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine<IShizukuSetupService?> { continuation ->
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        if (continuation.isActive) {
                            continuation.resume(binder?.let { IShizukuSetupService.Stub.asInterface(it) })
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                continuation.invokeOnCancellation {
                    runCatching { Shizuku.unbindUserService(args, connection, true) }
                }
                try {
                    Shizuku.bindUserService(args, connection)
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        } ?: return State.Failed("bind")
        return try {
            val component = ComponentName(context, PilotAccessibilityService::class.java).flattenToString()
            val report = withContext(Dispatchers.IO) { service.setup(context.packageName, component) }
            if (report.contains("accessibility=ok")) State.Done(report) else State.Failed(report)
        } catch (_: Exception) {
            State.Failed("service")
        } finally {
            runCatching { service.destroy() }
        }
    }
}
