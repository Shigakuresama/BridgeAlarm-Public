package app.bridgealarm

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val ALARM = "alarm"
private const val BUBBLE = "bubble"

/**
 * One Android permission, Display over other apps, serves two separate choices. Both start off
 * and each one changes only when the person flips its own switch here or later in the app.
 */
@Composable
internal fun OverAppsPage(a: MainActivity, status: DeviceStatus, advance: () -> Unit) {
    val store = a.bubbles
    val outside by store.outside.collectAsStateWithLifecycle()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    val request =
        rememberOverAppsRequest(a) { granted ->
            when (pending) {
                ALARM -> if (granted) AlarmDisplay.choose(a, true)
                BUBBLE ->
                    if (BubbleAccess.ready(a)) store.setOutside(true)
                    else if (granted) notice = bubbleNotificationsOff
            }
            pending = null
            a.tick++
        }
    val tick = a.tick
    val alarmOn = remember(tick) { AlarmDisplay.enabled(a) }
    val bubbleOn = remember(tick, outside) { outside && BubbleAccess.ready(a) }
    val ask: (String) -> Unit = { target ->
        // One Android grant serves both. A choice saved earlier but shown off, because access
        // was revoked since, must not come back on when only the other switch is turned on.
        if (target == BUBBLE && !alarmOn) AlarmDisplay.choose(a, false)
        if (target == ALARM && !bubbleOn) store.setOutside(false)
        pending = target
        if (!request()) {
            pending = null
            notice =
                tr(
                    "This phone couldn’t open Display over other apps. You can allow it later in Android settings.",
                    "Este teléfono no pudo abrir Mostrar sobre otras apps. Puedes permitirlo luego en los ajustes de Android.",
                )
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        val compact = LocalDensity.current.fontScale > 1.35f || height < 570.dp
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = height)
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .semantics { paneTitle = overAppsHeading },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            if (height >= 520.dp) {
                SetupIllustration(
                    SetupStep.OVER_APPS,
                    Modifier.size(if (compact) 72.dp else (height * .2f).coerceIn(90.dp, 150.dp)),
                )
                Spacer(Modifier.height(if (compact) 10.dp else 20.dp))
            }
            Text(tr("Optional", "Opcional"), color = Peach, style = type.labelLarge)
            Spacer(Modifier.height(9.dp))
            Text(
                overAppsHeading,
                Modifier.semantics { heading() },
                style = type.headlineLarge,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                letterSpacing = (-.03).em,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                tr(
                    "Android’s Display over other apps permission is used for two separate choices. Both stay off until you turn them on.",
                    "El permiso de Android Mostrar sobre otras apps se usa para dos opciones separadas. Ambas siguen desactivadas hasta que las actives.",
                ),
                Modifier.padding(horizontal = 7.dp),
                style = type.bodyLarge,
                textAlign = TextAlign.Center,
                color = Lavender,
            )
            Spacer(Modifier.height(20.dp))
            Choice(
                tr("Alarms open over apps", "Alarmas sobre otras apps"),
                if (status.canAlert)
                    tr(
                        "While you use another app, the challenge opens full screen. When off, you get a notification to tap. Change it later in Settings → Alarm setup.",
                        "Mientras usas otra app, el reto se abre a pantalla completa. Si está desactivado, recibes un aviso para tocar. Cámbialo luego en Ajustes → Configurar alarmas.",
                    )
                else
                    tr(
                        "Allow alarm notifications first. Go back to the alerts step.",
                        "Primero permite los avisos de alarma. Vuelve al paso de avisos.",
                    ),
                alarmOn,
                enabled = status.canAlert,
            ) { on ->
                notice = null
                when {
                    !on -> {
                        AlarmDisplay.choose(a, false)
                        a.tick++
                    }
                    AlarmDisplay.granted(a) -> {
                        AlarmDisplay.choose(a, true)
                        a.tick++
                    }
                    else -> ask(ALARM)
                }
            }
            if (BubbleAccess.supported) {
                Spacer(Modifier.height(8.dp))
                Choice(
                    tr("Bubble reminders on screen", "Recordatorios flotantes en pantalla"),
                    tr(
                        "Small silent reminders float over your apps, never inside Alarmoment. Write them in Bubble reminder.",
                        "Pequeños recordatorios sin sonido flotan sobre tus apps, nunca dentro de Alarmoment. Escríbelos en Recordatorio flotante.",
                    ),
                    bubbleOn,
                ) { on ->
                    notice = null
                    when {
                        !on -> store.setOutside(false)
                        BubbleAccess.ready(a) -> store.setOutside(true)
                        AlarmDisplay.granted(a) -> notice = bubbleNotificationsOff
                        else -> ask(BUBBLE)
                    }
                    a.tick++
                }
            }
            notice?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = Peach,
                    style = type.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(24.dp))
            Spacer(Modifier.weight(1.4f))
            GuideAction(tr("Continue", "Continuar")) {
                // Leaving it off here is a decision, so Home doesn't ask again right away.
                if (status.canAlert && AlarmDisplay.undecided(a))
                    AlarmDisplay.choose(a, false)
                advance()
            }
        }
    }
}

private val overAppsHeading
    get() = tr("Over your other apps", "Sobre tus otras apps")

private val bubbleNotificationsOff
    get() =
        tr(
            "Bubbles also need Alarmoment notifications. Turn them on in the app settings.",
            "Las burbujas también necesitan las notificaciones de Alarmoment. Actívalas en los ajustes de la app.",
        )

@Composable
private fun Choice(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean = true,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (enabled) Color.White else Lavender,
                style = type.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(detail, color = Lavender, style = type.bodyMedium)
        }
        Switch(
            checked,
            null,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Peach, checkedThumbColor = Ink),
        )
    }
}
