# Dev Switch

A tiny Android app (Android 11+) with developer switches and three Quick Settings tiles:
**Dev mode** (everything on/off, like the app's main button), **Wireless debugging** and **Keep screen on**.
On Android 13+ the app has a button that asks System UI to add the Dev mode tile.

- **USB debugging**
- **Wireless debugging**, showing the `adb connect ip:port` to use
- **Keep screen on**: sets the screen timeout to "never" and restores the old value when switched off
- **Disable adb authorization timeout**: sets `adb_allowed_connection_time` to 0 so computers stay authorized,
  as the Developer options switch does; switching it off brings back the previous timeout (7 days by default).
  It is left out of "Turn everything on/off". Switching it off asks first: Android may then revoke
  paired computers at once, including the one you're connected from.
- **Bluetooth HCI snoop log**: shows the current mode and opens Developer options at its Bluetooth page.
  The mode is a system property (`persist.bluetooth.btsnooplogmode`) that only system apps may set, so the app can't switch it.

## Setup

Android only lets an app change these settings after you grant it a permission over adb, once per install:

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell pm grant app.devswitch android.permission.WRITE_SECURE_SETTINGS
```

The grant survives app updates (`install -r`) but not an uninstall.

## Build

```sh
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew assembleRelease
```

## Notes

- The wireless debugging port is random. The app finds it from adbd's own mDNS advertisement (`_adb-tls-connect._tcp`).
- On a Wi-Fi network you haven't trusted yet, Android shows its own "Allow wireless debugging on this network?" dialog.
- Pairing a new computer still happens in Settings: the "Pair a new computer…" button opens Developer options at Wireless debugging.
- The list of paired computers can't be shown: Android serves it only to holders of `MANAGE_DEBUGGING`,
  which is `signature|privileged` and can't be granted over adb. It's on the Wireless debugging page.
- Since Android 17, the Bluetooth developer options sit on their own sub-page, with no activity of
  its own, so the app highlights the "Bluetooth" entry; the snoop log is one tap further.
- Switching off USB debugging also stops wireless debugging, since both are the same adbd.
- Since Android 17 QPR1, `Settings.Global` always answers `0` to third-party apps for `adb_enabled`,
  `adb_wifi_enabled` and `development_settings_enabled`. The substitution happens inside the app's
  own `Settings` class, so the app reads those keys by calling the settings provider directly
  (`GET_global`). If Google moves the redaction into the provider, the switches will show "off"
  while still working.
