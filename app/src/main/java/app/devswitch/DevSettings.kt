package app.devswitch

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.net.Inet4Address

/**
 * The developer settings this app flips. Writing them needs WRITE_SECURE_SETTINGS,
 * which Android only lets you grant over adb (see [grantCommand]).
 */
object DevSettings {
    private const val PERMISSION = "android.permission.WRITE_SECURE_SETTINGS"

    // Settings.Global.ADB_WIFI_ENABLED is @hide, but the key has been stable since Android 11.
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

    /** "Keep screen on" sets the screen timeout to this; anything at or above a day counts as on. */
    private const val NEVER = Int.MAX_VALUE
    private const val NEVER_THRESHOLD = 24 * 60 * 60 * 1000
    private const val DEFAULT_TIMEOUT = 60_000
    private const val PREFS = "state"
    private const val PREF_TIMEOUT = "screen_off_timeout"

    /** How long a computer stays authorized without reconnecting; 0 means forever. Settings.Global.ADB_ALLOWED_CONNECTION_TIME is @hide. */
    private const val ADB_AUTH_TIME = "adb_allowed_connection_time"
    private const val DEFAULT_AUTH_TIME = 7L * 24 * 60 * 60 * 1000
    private const val PREF_AUTH_TIME = "adb_allowed_connection_time"

    data class State(
        val canWrite: Boolean,
        val usb: Boolean,
        val wireless: Boolean,
        val screenOn: Boolean,
        /** Screen timeout in ms, as set now. */
        val timeout: Int,
        /** The phone's Wi-Fi IPv4 address, or null with no Wi-Fi. */
        val wifiIp: String?,
        /** Computers stay authorized however long they go without connecting. */
        val authForever: Boolean,
        /** The authorization timeout in ms when it is on. */
        val authTime: Long,
        /** Bluetooth HCI snoop log mode: "full", "filtered", "disabled", or null when unset. */
        val btSnoop: String?,
    ) {
        val allOn: Boolean get() = usb && wireless && screenOn
    }

    fun grantCommand(ctx: Context) = "adb shell pm grant ${ctx.packageName} $PERMISSION"

    fun canWrite(ctx: Context) = ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun read(ctx: Context): State {
        val cr = ctx.contentResolver
        val timeout = Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, DEFAULT_TIMEOUT)
        val authTime = globalLong(cr, ADB_AUTH_TIME) ?: DEFAULT_AUTH_TIME
        return State(
            canWrite = canWrite(ctx),
            usb = globalInt(cr, Settings.Global.ADB_ENABLED) == 1,
            wireless = globalInt(cr, ADB_WIFI_ENABLED) == 1,
            screenOn = timeout >= NEVER_THRESHOLD,
            timeout = timeout,
            wifiIp = wifiIp(ctx),
            authForever = authTime == 0L,
            authTime = authTime,
            btSnoop = getprop(BT_SNOOP_PROP),
        )
    }

    fun isUsbOn(ctx: Context) = globalInt(ctx.contentResolver, Settings.Global.ADB_ENABLED) == 1

    /** What "Turn everything on" switches on; the adb authorization timeout is left out. */
    fun isAllOn(ctx: Context) = isUsbOn(ctx) && isWirelessOn(ctx) && isScreenOn(ctx)

    fun isWirelessOn(ctx: Context) = globalInt(ctx.contentResolver, ADB_WIFI_ENABLED) == 1

    fun isScreenOn(ctx: Context) =
        Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, DEFAULT_TIMEOUT) >= NEVER_THRESHOLD

    /** Turning USB debugging off also stops wireless debugging: they are the same adbd. */
    fun setUsb(ctx: Context, on: Boolean) {
        if (on) putGlobal(ctx, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
        putGlobal(ctx, Settings.Global.ADB_ENABLED, if (on) 1 else 0)
    }

    /**
     * On a Wi-Fi network it has not trusted yet, Android shows its own
     * "Allow wireless debugging on this network?" dialog and only then starts listening.
     */
    fun setWireless(ctx: Context, on: Boolean) {
        if (on) setUsb(ctx, true)
        putGlobal(ctx, ADB_WIFI_ENABLED, if (on) 1 else 0)
    }

    /** Sets the screen timeout to "never", remembering the old one to put back. */
    fun setScreenOn(ctx: Context, on: Boolean) {
        val cr = ctx.contentResolver
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, DEFAULT_TIMEOUT)
        if (on) {
            if (current < NEVER_THRESHOLD) prefs.edit().putInt(PREF_TIMEOUT, current).apply()
            Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, NEVER)
        } else if (current >= NEVER_THRESHOLD) {
            Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, prefs.getInt(PREF_TIMEOUT, DEFAULT_TIMEOUT))
        }
    }

    /** What "Disable adb authorization timeout" in Developer options does; a custom timeout comes back when switched off. */
    fun setAuthForever(ctx: Context, forever: Boolean) {
        val cr = ctx.contentResolver
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = globalLong(cr, ADB_AUTH_TIME) ?: DEFAULT_AUTH_TIME
        if (forever) {
            if (current != 0L) prefs.edit().putLong(PREF_AUTH_TIME, current).apply()
            Settings.Global.putLong(cr, ADB_AUTH_TIME, 0)
        } else if (current == 0L) {
            Settings.Global.putLong(cr, ADB_AUTH_TIME, prefs.getLong(PREF_AUTH_TIME, DEFAULT_AUTH_TIME))
        }
    }

    fun setAllOn(ctx: Context) {
        setWireless(ctx, true)
        setScreenOn(ctx, true)
    }

    /** Leaves Developer options themselves on. */
    fun setAllOff(ctx: Context) {
        setScreenOn(ctx, false)
        setWireless(ctx, false)
        setUsb(ctx, false)
    }

    /** Calls [onChange] on the main thread whenever one of the settings changes. Returns the unsubscribe call. */
    fun observe(ctx: Context, onChange: () -> Unit): () -> Unit {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = onChange()
        }
        val cr = ctx.contentResolver
        listOf(
            Settings.Global.getUriFor(Settings.Global.ADB_ENABLED),
            Settings.Global.getUriFor(ADB_WIFI_ENABLED),
            Settings.Global.getUriFor(ADB_AUTH_TIME),
            Settings.System.getUriFor(Settings.System.SCREEN_OFF_TIMEOUT),
        ).forEach { cr.registerContentObserver(it, false, observer) }
        return { cr.unregisterContentObserver(observer) }
    }

    /**
     * Developer options, scrolled to and highlighting the entry with this preference key.
     * Settings reads the key either as an extra or inside the fragment arguments, depending on version.
     */
    fun devOptionsIntent(key: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", key)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Pairing a new computer happens on the Wireless debugging page. */
    fun wirelessSettingsIntent() = devOptionsIntent("toggle_adb_wireless")

    /**
     * The HCI snoop log is a system property, not a setting: apps can read it but not set it,
     * so the app only shows it and opens Developer options. Since Android 17 the switch lives on
     * the Bluetooth sub-page, which has no activity of its own, so highlight that entry.
     */
    fun btSnoopSettingsIntent() = devOptionsIntent("bluetooth_development_settings")

    fun formatTimeout(ms: Long): String = when {
        ms >= DAY && ms % DAY == 0L -> (ms / DAY).let { if (it == 1L) "1 day" else "$it days" }
        ms >= HOUR && ms % HOUR == 0L -> "${ms / HOUR} h"
        ms >= 60_000 && ms % 60_000 == 0L -> "${ms / 60_000} min"
        else -> "${ms / 1000} s"
    }

    private const val HOUR = 60L * 60 * 1000
    private const val DAY = 24 * HOUR

    /**
     * Since Android 17 QPR1, Settings.Global answers "0" to third-party apps for the adb and
     * developer-options keys, whatever they really are. That substitution happens inside the
     * Settings class in our own process, so ask the settings provider directly.
     */
    private fun globalInt(cr: ContentResolver, key: String): Int = globalLong(cr, key)?.toInt() ?: 0

    /** The setting's value, or null when it is unset. */
    private fun globalLong(cr: ContentResolver, key: String): Long? {
        val raw = try {
            cr.call(SETTINGS_URI, "GET_global", key, null)?.getString(Settings.NameValueTable.VALUE)
        } catch (_: Exception) {
            Settings.Global.getString(cr, key)
        }
        return raw?.toLongOrNull()
    }

    private val SETTINGS_URI = Uri.parse("content://settings")
    private const val BT_SNOOP_PROP = "persist.bluetooth.btsnooplogmode"

    private fun getprop(key: String): String? = try {
        ProcessBuilder("getprop", key).start().inputStream.bufferedReader().use { it.readText() }.trim().ifEmpty { null }
    } catch (_: Exception) {
        null
    }

    private fun putGlobal(ctx: Context, key: String, value: Int) {
        Settings.Global.putInt(ctx.contentResolver, key, value)
    }

    fun wifiIp(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION") // The callback API is overkill for a one-off read.
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            // A VPN reports its underlying transport too; skip it so the address is the LAN one.
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) continue
            val address = cm.getLinkProperties(network)?.linkAddresses
                ?.map { it.address }
                ?.firstOrNull { it is Inet4Address }
            if (address != null) return address.hostAddress
        }
        return null
    }
}
