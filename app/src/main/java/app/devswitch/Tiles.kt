package app.devswitch

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/** A Quick Settings tile that flips one setting; without the permission it opens the app's setup screen. */
abstract class ToggleTile : TileService() {
    protected abstract val label: String
    protected abstract val icon: Int
    protected abstract fun isOn(): Boolean
    protected abstract fun set(on: Boolean)
    protected open fun subtitle(on: Boolean) = if (on) "On" else "Off"

    private var stopObserving: (() -> Unit)? = null

    override fun onStartListening() {
        stopObserving = DevSettings.observe(this) {
            onSettingsChanged()
            render()
        }
        onSettingsChanged()
        render()
    }

    protected open fun onSettingsChanged() {}

    override fun onStopListening() {
        stopObserving?.invoke()
        stopObserving = null
    }

    override fun onClick() {
        if (!DevSettings.canWrite(this)) {
            openApp()
            return
        }
        try {
            set(!isOn())
        } catch (e: SecurityException) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
        }
        render()
    }

    protected fun render() {
        val tile = qsTile ?: return
        val ready = DevSettings.canWrite(this)
        val on = ready && isOn()
        tile.label = label
        tile.icon = Icon.createWithResource(this, icon)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (ready) subtitle(on) else "Tap to set up"
        tile.updateTile()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

/** A tile whose subtitle shows the wireless debugging address while it is on. */
abstract class AddressTile : ToggleTile() {
    private var port: Int? = null
    private val finder by lazy {
        AdbPortFinder(this) {
            port = it
            render()
        }
    }
    private var wirelessWasOn = false

    override fun subtitle(on: Boolean): String {
        val ip = DevSettings.wifiIp(this)
        return when {
            !on -> "Off"
            ip != null && port != null -> "$ip:$port"
            else -> ip ?: "On"
        }
    }

    // Fires for every watched setting; only a wireless debugging restart means a new port.
    override fun onSettingsChanged() {
        val wireless = DevSettings.isWirelessOn(this)
        if (wireless != wirelessWasOn) {
            port = null
            finder.stop()
        }
        wirelessWasOn = wireless
        if (wireless) finder.start()
    }

    override fun onStopListening() {
        super.onStopListening()
        finder.stop()
        port = null
        wirelessWasOn = false
    }
}

class WirelessTile : AddressTile() {
    override val label = "Wireless debugging"
    override val icon = R.drawable.ic_wifi
    override fun isOn() = DevSettings.isWirelessOn(this)
    override fun set(on: Boolean) = DevSettings.setWireless(this, on)
}

/** The app's "Turn everything on/off" button: USB and wireless debugging plus keep screen on. */
class DevModeTile : AddressTile() {
    override val label = "Dev mode"
    override val icon = R.drawable.ic_adb
    override fun isOn() = DevSettings.isAllOn(this)
    override fun set(on: Boolean) = if (on) DevSettings.setAllOn(this) else DevSettings.setAllOff(this)
}

class ScreenTile : ToggleTile() {
    override val label = "Keep screen on"
    override val icon = R.drawable.ic_coffee
    override fun isOn() = DevSettings.isScreenOn(this)
    override fun set(on: Boolean) = DevSettings.setScreenOn(this, on)
}
