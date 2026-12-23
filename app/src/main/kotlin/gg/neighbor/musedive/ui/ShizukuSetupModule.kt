// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import gg.neighbor.musedive.R
import gg.neighbor.musedive.shizuku.ShizukuSetup
import gg.neighbor.musedive.ui.theme.ActionRow
import gg.neighbor.musedive.ui.theme.Module
import gg.neighbor.musedive.ui.theme.MuseType
import gg.neighbor.musedive.ui.theme.Space
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/** The optional Shizuku shortcut on the Accessibility step; hidden state stays honest when Shizuku is absent. */
@Composable
internal fun ShizukuSetupModule(onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ShizukuSetup.State>(ShizukuSetup.state()) }
    DisposableEffect(Unit) {
        val received = Shizuku.OnBinderReceivedListener { state = ShizukuSetup.state() }
        val dead = Shizuku.OnBinderDeadListener { state = ShizukuSetup.State.Unavailable }
        val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> state = ShizukuSetup.state() }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(received)
            Shizuku.addBinderDeadListener(dead)
            Shizuku.addRequestPermissionResultListener(permission)
        }
        onDispose {
            runCatching {
                Shizuku.removeBinderReceivedListener(received)
                Shizuku.removeBinderDeadListener(dead)
                Shizuku.removeRequestPermissionResultListener(permission)
            }
        }
    }
    Module(Modifier.padding(top = Space.l)) {
        Text(stringResource(R.string.shizuku_title), style = MuseType.headline)
        Text(stringResource(R.string.shizuku_body), style = MuseType.note)
        when (val current = state) {
            ShizukuSetup.State.Unavailable ->
                Text(stringResource(R.string.shizuku_unavailable), style = MuseType.small)
            ShizukuSetup.State.NeedsPermission ->
                ActionRow(stringResource(R.string.shizuku_allow), { ShizukuSetup.requestPermission() })
            is ShizukuSetup.State.Ready ->
                ActionRow(stringResource(R.string.shizuku_run), {
                    state = ShizukuSetup.State.Running
                    scope.launch {
                        state = ShizukuSetup.run(context)
                        onDone()
                    }
                })
            ShizukuSetup.State.Running ->
                Text(stringResource(R.string.shizuku_running), style = MuseType.small)
            is ShizukuSetup.State.Done ->
                Text(stringResource(R.string.shizuku_done), style = MuseType.small)
            is ShizukuSetup.State.Failed ->
                Text(stringResource(R.string.shizuku_failed, current.reason), style = MuseType.small)
        }
    }
}
