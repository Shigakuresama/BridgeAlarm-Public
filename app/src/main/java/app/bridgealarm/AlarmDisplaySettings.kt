package app.bridgealarm

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri

@Composable
internal fun AlarmDisplaySettings(a: MainActivity, device: DeviceStatus) {
    val access = device.screenStep?.access(device)
    val prefs = a.engine().prefs
    var checked by remember(a.tick) { mutableStateOf(AlarmDisplay.enabled(a)) }
    Panel {
        Info(
            Icons.Outlined.PhonelinkLock,
            tr("Full-screen alarms", "Alarmas a pantalla completa"),
            when {
                access != null -> access.explanation
                checked ->
                    tr(
                        "Your challenge opens full screen on the lock screen and while you’re using another app. Calls stay in front.",
                        "El reto se abre a pantalla completa con el teléfono bloqueado y mientras usas otra app. Las llamadas siguen en primer plano.",
                    )
                AlarmDisplay.granted(a) ->
                    tr(
                        "Your challenge opens when the screen is locked. Android already allows Display over other apps: turn on Open over other apps below so it also opens full screen while you use another app.",
                        "El reto se abre con la pantalla bloqueada. Android ya permite Mostrar sobre otras apps: activa Abrir sobre otras apps abajo para que también se abra a pantalla completa mientras usas otra app.",
                    )
                else ->
                    tr(
                        "Your challenge opens when the screen is locked. While you use another app, Android shows only an alert until you allow Display over other apps.",
                        "El reto se abre con la pantalla bloqueada. Mientras usas otra app, Android solo muestra un aviso hasta que permitas Mostrar sobre otras apps.",
                    )
            },
            warm = !device.canShowAlarmScreen || device.overAppsWanted,
        )
        // Missing access blocks turning it on. It must never prevent turning it off.
        if (AlarmDisplay.available && (checked || device.canAlert)) {
            OverAppsSwitch(a, checked) { on ->
                prefs.edit { putBoolean(AlarmDisplay.PREFERENCE, on) }
                checked = on && device.canAlert && AlarmDisplay.granted(a)
            }
        }
        if (access != null) {
            OutlinedButton({ access.request(a) }) { Text(access.action) }
        } else {
            TextButton({ a.openAlarmChannel() }) {
                Text(tr("Review alarm alerts", "Revisar avisos"))
            }
        }
    }
}

internal val overAppsLabel
    get() = tr("Open over other apps", "Abrir sobre otras apps")

/**
 * Opens Android's Display over other apps page for this app. [done] receives whether access was
 * granted on return. Returns a launcher; null result means the page could not open.
 */
@Composable
internal fun rememberOverAppsRequest(
    a: MainActivity,
    done: (Boolean) -> Unit,
): () -> Boolean {
    val grant =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            done(AlarmDisplay.granted(a))
        }
    return {
        runCatching {
                grant.launch(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        "package:${a.packageName}".toUri(),
                    ),
                )
            }
            .isSuccess
    }
}

internal val overAppsExplanation
    get() =
        tr(
            "Android only lets an alarm open full screen over the app you’re using after you allow Display over other apps. Calls stay in front. Alarmoment doesn’t read your screen or track which app is open.",
            "Android solo permite que una alarma se abra a pantalla completa sobre la app que usas si permites Mostrar sobre otras apps. Las llamadas siguen en primer plano. Alarmoment no lee tu pantalla ni registra qué app está abierta.",
        )

@Composable
private fun OverAppsSwitch(a: MainActivity, checked: Boolean, setEnabled: (Boolean) -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    var cannotOpen by rememberSaveable { mutableStateOf(false) }
    val request = rememberOverAppsRequest(a) { granted -> if (granted) setEnabled(true) }
    val label = overAppsLabel
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch) {
            cannotOpen = false
            when {
                !it -> setEnabled(false)
                AlarmDisplay.granted(a) -> setEnabled(true)
                else -> confirm = true
            }
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), style = type.titleMedium)
        Switch(checked, null)
    }
    if (cannotOpen && !checked)
        Hint(
            tr(
                "This phone couldn’t open Display over other apps. Tap Open challenge on the alarm alert instead.",
                "Este teléfono no pudo abrir Mostrar sobre otras apps. Toca Abrir reto en el aviso de alarma.",
            ),
        )
    if (!confirm) return
    val appName = a.getString(R.string.app_name)
    AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(label) },
        text = {
            Text(
                overAppsExplanation +
                    "\n\n" +
                    tr(
                        "Choose $appName in Android settings and allow access.",
                        "Elige $appName en los ajustes de Android y permite el acceso.",
                    ),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton({
                confirm = false
                if (!request()) cannotOpen = true
            }) {
                Text(tr("Open settings", "Abrir ajustes"))
            }
        },
        dismissButton = {
            // An explicit off survives a later grant, for example one made for bubbles.
            TextButton({
                confirm = false
                setEnabled(false)
            }) {
                Text(tr("Keep off", "Mantener desactivado"))
            }
        },
    )
}

/** Home asks once Android access is missing. Notifications only records an explicit off. */
@Composable
internal fun OverAppsPrompt(a: MainActivity) {
    var cannotOpen by rememberSaveable { mutableStateOf(false) }
    val request = rememberOverAppsRequest(a) { granted ->
        if (granted) a.engine().prefs.edit { putBoolean(AlarmDisplay.PREFERENCE, true) }
        a.tick++
    }
    Panel {
        Info(
            Icons.Outlined.PhonelinkLock,
            tr("Let alarms open full screen", "Abre las alarmas a pantalla completa"),
            tr(
                "While you use another app, an alarm shows only a notification. Allow it to open full screen over the app instead.",
                "Mientras usas otra app, la alarma solo muestra una notificación. Permite que se abra a pantalla completa sobre la app.",
            ),
            warm = true,
        )
        if (cannotOpen)
            Hint(
                tr(
                    "This phone couldn’t open Display over other apps. Tap Open challenge on the alarm alert instead.",
                    "Este teléfono no pudo abrir Mostrar sobre otras apps. Toca Abrir reto en el aviso de alarma.",
                ),
            )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                if (AlarmDisplay.granted(a)) {
                    AlarmDisplay.choose(a, true)
                    a.tick++
                } else if (!request()) cannotOpen = true
            }) {
                Text(tr("Allow", "Permitir"))
            }
            TextButton({
                a.engine().prefs.edit { putBoolean(AlarmDisplay.PREFERENCE, false) }
                a.tick++
            }) {
                Text(tr("Notifications only", "Solo notificaciones"))
            }
        }
    }
}
