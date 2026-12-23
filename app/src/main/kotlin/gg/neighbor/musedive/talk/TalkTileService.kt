// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.talk

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import gg.neighbor.musedive.R
import gg.neighbor.musedive.museDive
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class TalkTileService : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            museDive.prefs.showAvatar.collectLatest { visible ->
                val tile = qsTile ?: return@collectLatest
                tile.label = getString(R.string.tile_label)
                tile.state = if (visible) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = getString(if (visible) R.string.avatar_hide else R.string.avatar_show)
                }
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        super.onStopListening()
    }

    override fun onClick() {
        val prefs = museDive.prefs
        prefs.setAvatar(!prefs.showAvatar.value)
    }
}
