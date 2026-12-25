package neth.iecal.curbox.services

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import neth.iecal.curbox.ui.activity.QuickActionActivity

/** The quick settings tile that shows the unlock sheet. It is a plain button, so it never lights up. */
class UnlockTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        QuickActionActivity.openFromTile(this, QuickActionActivity.ACTION_UNLOCK)
    }
}
