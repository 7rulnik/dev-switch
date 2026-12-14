package app.devswitch

import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
                Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) { MainScreen() }
            }
        }
    }
}

@Composable
private fun MainScreen() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(DevSettings.read(context)) }
    val refresh = { state = DevSettings.read(context) }
    val change = { block: () -> Unit ->
        try {
            block()
        } catch (e: SecurityException) {
            Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    DisposableEffect(Unit) {
        val stop = DevSettings.observe(context, refresh)
        onDispose { stop() }
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }
    // Pick up the adb grant as soon as it is run, without reopening the app.
    LaunchedEffect(state.canWrite) {
        while (!state.canWrite) {
            delay(1_000)
            refresh()
        }
    }
    // adbd picks a new port each time wireless debugging starts; look it up while it is on.
    var port by remember { mutableStateOf<Int?>(null) }
    DisposableEffect(state.wireless) {
        port = null
        val finder = AdbPortFinder(context) { port = it }
        if (state.wireless) finder.start()
        onDispose { finder.stop() }
    }
    var confirmAuthTimeout by remember { mutableStateOf(false) }
    if (confirmAuthTimeout) {
        // Android drops computers it hasn't recorded connecting within the timeout as soon as the timeout
        // comes back; while it was off, it may not have recorded any, so even this computer can be revoked.
        AlertDialog(
            onDismissRequest = { confirmAuthTimeout = false },
            title = { Text("Turn the timeout back on?") },
            text = {
                Text(
                    "Android may revoke paired computers right away, including the one you're connected from. " +
                        "Its open connection keeps working, but the next one will need pairing again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmAuthTimeout = false
                    change { DevSettings.setAuthForever(context, false) }
                }) { Text("Turn on timeout") }
            },
            dismissButton = { TextButton(onClick = { confirmAuthTimeout = false }) { Text("Cancel") } },
        )
    }

    val address = state.wifiIp?.let { ip -> port?.let { "$ip:$it" } }?.takeIf { state.wireless }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Dev Switch", style = MaterialTheme.typography.headlineMedium)

        if (!state.canWrite) SetupCard(DevSettings.grantCommand(context))

        Card {
            ToggleRow(
                icon = R.drawable.ic_adb,
                title = "USB debugging",
                subtitle = if (state.usb) "On" else "Off",
                checked = state.usb,
                enabled = state.canWrite,
            ) { on -> change { DevSettings.setUsb(context, on) } }
            HorizontalDivider()
            ToggleRow(
                icon = R.drawable.ic_wifi,
                title = "Wireless debugging",
                subtitle = when {
                    address != null -> address
                    state.wireless -> state.wifiIp?.let { "On · $it" } ?: "On"
                    state.wifiIp == null -> "Off · no Wi-Fi"
                    else -> "Off"
                },
                checked = state.wireless,
                enabled = state.canWrite,
            ) { on -> change { DevSettings.setWireless(context, on) } }
            HorizontalDivider()
            ToggleRow(
                icon = R.drawable.ic_coffee,
                title = "Keep screen on",
                subtitle = if (state.screenOn) {
                    "Screen never turns off or locks"
                } else {
                    "Turns off after ${DevSettings.formatTimeout(state.timeout.toLong())}"
                },
                checked = state.screenOn,
                enabled = state.canWrite,
            ) { on -> change { DevSettings.setScreenOn(context, on) } }
            HorizontalDivider()
            ToggleRow(
                icon = R.drawable.ic_key,
                title = "Disable adb authorization timeout",
                subtitle = if (state.authForever) {
                    "Computers stay authorized"
                } else {
                    "Revoked after ${DevSettings.formatTimeout(state.authTime)} without connecting"
                },
                checked = state.authForever,
                enabled = state.canWrite,
            ) { on -> if (on) change { DevSettings.setAuthForever(context, true) } else confirmAuthTimeout = true }
        }

        Card {
            LinkRow(
                icon = R.drawable.ic_bluetooth,
                title = "Bluetooth HCI snoop log",
                subtitle = when (state.btSnoop) {
                    "full" -> "On · toggle Bluetooth to start, then adb bugreport"
                    "filtered" -> "Filtered: no packet contents"
                    else -> "Off · Developer options → Bluetooth"
                },
            ) { context.startActivity(DevSettings.btSnoopSettingsIntent()) }
        }

        address?.let { ConnectCard("adb connect $it") }


        val allOn = state.allOn
        Button(
            onClick = { change { if (allOn) DevSettings.setAllOff(context) else DevSettings.setAllOn(context) } },
            enabled = state.canWrite,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (allOn) "Turn everything off" else "Turn everything on") }

        OutlinedButton(
            onClick = { context.startActivity(DevSettings.wirelessSettingsIntent()) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Pair a new computer…") }

        if (Build.VERSION.SDK_INT >= 33) {
            OutlinedButton(onClick = { requestDevModeTile(context) }, modifier = Modifier.fillMaxWidth()) {
                Text("Add Dev mode tile to Quick Settings")
            }
        }

        Text(
            "Wireless debugging and Keep screen on have tiles too: find them in the Quick Settings editor.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ToggleRow(
    icon: Int,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onChange,
        ),
    )
}

/** Opens a Developer options entry the app can show but not change. */
@Composable
private fun LinkRow(icon: Int, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        trailingContent = { Icon(painterResource(R.drawable.ic_open), contentDescription = "Open in Developer options") },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun SetupCard(command: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("One-time setup", style = MaterialTheme.typography.titleMedium)
            Text(
                "Android lets an app change these settings only after you grant it a permission over adb. " +
                    "Run this on a computer with the phone connected:",
            )
            SelectionContainer {
                Text(command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            Text("The switches unlock as soon as it runs.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ConnectCard(command: String) {
    val context = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(command, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            TextButton(onClick = { copy(context, command) }) { Text("Copy") }
        }
    }
}

/** Asks System UI to add the Dev mode tile; it shows its own confirmation dialog. */
@RequiresApi(33)
private fun requestDevModeTile(context: Context) {
    val statusBar = context.getSystemService(StatusBarManager::class.java) ?: return
    statusBar.requestAddTileService(
        ComponentName(context, DevModeTile::class.java),
        "Dev mode",
        Icon.createWithResource(context, R.drawable.ic_adb),
        context.mainExecutor,
    ) { result ->
        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
            Toast.makeText(context, "The Dev mode tile is already in Quick Settings", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("adb", text))
}
