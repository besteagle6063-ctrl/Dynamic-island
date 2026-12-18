package com.droidisland.app

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/** Quick Settings tile: tap it to summon the music island any time. */
class IslandTile : TileService() {

    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        val overlay = IslandOverlay.get(this)
        if (overlay.mediaController == null) {
            Toast.makeText(this, "No music playing", Toast.LENGTH_SHORT).show()
        } else {
            overlay.showMedia()
        }
    }
}
