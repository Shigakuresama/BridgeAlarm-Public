package app.bridgealarm

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal data class HomeSchedule(
    val next: Alarm?,
    val attention: List<Alarm>,
    val later: List<Alarm>,
    val summary: List<Alarm>,
) {
    val hiddenDates
        get() = later.size - summary.size

    val empty
        get() = next == null && attention.isEmpty() && later.isEmpty()
}

internal fun homeSchedule(rows: List<Alarm>): HomeSchedule {
    // A pending wake-up check has its own card with I'm up. It is not a separate alarm.
    val upcoming = rows.filterNot { it.awakeRecheck }.comingUp()
    val pending = upcoming.takeWhile { it.state != State.ARMED }
    val confirmed = upcoming.drop(pending.size)
    // Collapse a repeat before removing the featured occurrence. Otherwise tomorrow's
    // repeat would immediately replace it and look like a second alarm.
    return HomeSchedule(
        confirmed.firstOrNull(),
        pending,
        confirmed.drop(1),
        confirmed.nextPerSeries().drop(1),
    )
}

@Composable
internal fun Attention(
    a: MainActivity,
    rows: List<Alarm>,
    device: DeviceStatus,
    show: () -> Unit,
) {
    val first = rows.first()
    val permission = !device.exact && Build.VERSION.SDK_INT >= 31
    val queued = first.state == State.QUEUED
    Surface(color = colors.tertiaryContainer, shape = Shell) {
        Column(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                tr("Not scheduled", "Sin programar"),
                style = type.titleMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                a.stamp(first.fire) + " · " + first.title,
                style = type.bodyLarge,
            )
            Text(
                when {
                    permission ->
                        tr(
                            "Android needs exact alarm access.",
                            "Android necesita permiso para alarmas exactas.",
                        )
                    queued ->
                        tr(
                            "All 128 slots are in use. This alarm moves up as earlier ones finish.",
                            "Los 128 espacios están ocupados. Esta alarma avanzará al terminar las anteriores.",
                        )
                    first.state == State.ERROR ->
                        tr(
                            "Android could not schedule this alarm.",
                            "Android no pudo programar esta alarma.",
                        )
                    else ->
                        tr(
                            "Waiting for Android to confirm.",
                            "Esperando la confirmación de Android.",
                        )
                },
                style = type.bodyMedium,
            )
            FlowRow {
                TextButton({
                    if (permission) a.settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    else a.engine().refresh()
                }) {
                    Text(
                        if (permission) tr("Review permission", "Revisar permiso")
                        else tr("Check again", "Revisar de nuevo"),
                    )
                }
                TextButton(show) {
                    Text(tr("View pending", "Ver pendientes") + " · " + rows.size)
                }
            }
        }
    }
}

@Composable
internal fun Hero(
    a: MainActivity,
    next: Alarm?,
    source: String?,
    openSource: (() -> Unit)?,
    edit: (Alarm?) -> Unit,
    rehearse: (String) -> Unit,
    wide: Boolean = false,
    mascot: ((Long) -> Mascot?)? = null,
) {
    var expand by rememberSaveable(next?.id) { mutableStateOf(false) }
    val hasActions = next != null && !next.shared && !next.soundTest
    val face: @Composable () -> Unit = {
        // One "now" for both the countdown line and the greeting, so they always agree.
        val now =
            remember(next?.id, next?.fire, a.wallTime, homeClockOverride) {
                homeClockOverride ?: System.currentTimeMillis()
            }
        val greeting = mascot?.invoke(now)
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(30.dp))
                .background(Ink)
                .clickable(enabled = next?.soundTest != true) {
                    if (next == null) edit(null) else expand = !expand
                }
                .semantics {
                    if (next != null && !next.soundTest)
                        stateDescription =
                            if (expand) tr("Expanded", "Abierta") else tr("Collapsed", "Cerrada")
                },
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 20.dp, top = 21.dp)) {
                // A one-line greeting inside the hero, not another card above the list.
                if (greeting != null) {
                    Row(
                        Modifier.padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Decorative: Illustration draws without semantics, the text is read.
                        Illustration(greeting.mood.art, Modifier.size(40.dp))
                        Text(
                            greeting.text,
                            Modifier.weight(1f),
                            color = Color.White,
                            style = type.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        if (next == null) Icons.Outlined.Alarm else Icons.Outlined.CheckCircle,
                        null,
                        Modifier.size(18.dp),
                        tint = Peach,
                    )
                    Text(
                        if (next == null) tr("Your schedule", "Tu horario")
                        else tr("Scheduled on this phone", "Programada en este teléfono"),
                        Modifier.weight(1f),
                        color = Peach,
                        style = type.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (next != null && !next.soundTest)
                        Icon(
                            if (expand) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            tr("Alarm options", "Opciones de alarma"),
                            tint = Lavender,
                        )
                }
                Spacer(Modifier.height(9.dp))
                if (next == null) {
                    Text(
                        tr("No alarm scheduled", "Sin alarmas programadas"),
                        style = type.headlineMedium.copy(letterSpacing = (-.035).em),
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                } else {
                    AnimatedContent(
                        next.fire,
                        transitionSpec = {
                            (fadeIn(tween(220)) +
                                slideInVertically(tween(240)) { it / 6 }) togetherWith
                                fadeOut(tween(90))
                        },
                        label = "Confirmed time",
                    ) { fire ->
                        AlarmTime(
                            a.time(fire),
                            64,
                            weight = FontWeight.SemiBold,
                            align = androidx.compose.ui.text.style.TextAlign.Start,
                            color = Color.White,
                        )
                    }
                    Text(
                        day(next.fire) + " · " + next.title,
                        style = type.titleMedium,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (next.leadSeconds > 0 && next.snoozes == 0) next.leadSummary(a)
                        else
                            (if (next.snoozes > 0) tr("Snoozed", "Pospuesta")
                            else next.challengeLabel()) +
                                source?.let { " · $it" }.orEmpty() +
                                " · " +
                                remainingText(next.fire, now),
                        color = Lavender,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = type.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            Dawn()
        }
    }
    val controls: @Composable () -> Unit = {
        if (next != null) {
            AnimatedContent(
                expand,
                transitionSpec = { fadeIn(tween(175, 50)) togetherWith fadeOut(tween(100)) },
                label = "Alarm actions",
            ) { expanded ->
                if (expanded)
                    Panel {
                        Text(next.title, style = type.titleMedium)
                        if (next.leadSeconds > 0 && next.snoozes == 0) Hint(next.leadSummary(a))
                        PausedNote(a, next)
                        Options(a, next, edit, rehearse)
                    }
                else if (hasActions) {
                    NextActions(a, next, source, openSource, { edit(next) }, { rehearse(next.id) })
                }
            }
        }
    }
    if (wide && hasActions)
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Box(Modifier.weight(1f)) { face() }
            Box(Modifier.weight(1f)) { controls() }
        }
    else
        Column {
            face()
            if (hasActions) Spacer(Modifier.height(12.dp))
            controls()
        }
}

/** One quiet reveal, never a continuous animation. Compose respects the device motion scale. */
@Composable
private fun Dawn() {
    val rise = remember { Animatable(0f) }
    LaunchedEffect(Unit) { rise.animateTo(1f, tween(710, easing = LinearOutSlowInEasing)) }
    Box(Modifier.fillMaxWidth().clipToBounds()) {
        Landscape(
            Modifier.fillMaxWidth().graphicsLayer {
                compositingStrategy = CompositingStrategy.ModulateAlpha
                translationY = (1f - rise.value) * size.height * .085f
                alpha = .68f + .32f * rise.value
            },
        )
    }
}

@Composable
internal fun FirstAlarm(add: () -> Unit, calendar: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Action(tr("Set a personal alarm", "Crear alarma personal"), Icons.Outlined.AddAlarm, add)
        OutlinedButton(
            calendar,
            Modifier.fillMaxWidth().heightIn(min = 54.dp),
            shape = RoundedCornerShape(18.dp),
        ) {
            Icon(Icons.Outlined.CalendarMonth, null)
            Spacer(Modifier.width(8.dp))
            Text(tr("Use my calendar", "Usar mi calendario"), style = type.titleMedium)
        }
    }
}

@Composable
internal fun CalendarReceipt(a: MainActivity, row: Alarm, view: ViewData) {
    val source = view.sources.find { it.id == row.source } ?: return
    val calendar = view.choices.find { it.id == row.source }
    val report = view.reports[row.source]
    val event = report?.upcoming?.find { it.eventKey() == row.eventKey() && it.start == row.start }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (event != null && calendar != null) {
            CheckLine(tr("Event found in ", "Evento en ") + calendar.name, true)
            CheckLine(
                ruleResult(source, event, row),
                row.custom || source.acceptsTitle(event.title),
            )
        } else {
            CheckLine(
                tr(
                    "Last saved event · Check calendar sync",
                    "Última cita guardada · Revisa la sincronización",
                ),
                false,
            )
        }
        CheckLine(
            row.challengeLabel() + tr(" alarm set for ", " · alarma a las ") + a.time(row.fire),
            row.state == State.ARMED,
        )
    }
}

@Composable
internal fun CheckLine(label: String, okay: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            if (okay) Icons.Outlined.CheckCircle else Icons.Outlined.Info,
            if (okay) tr("Confirmed", "Confirmado") else tr("Check", "Revisar"),
            Modifier.size(19.dp),
            tint = if (okay) colors.primary else colors.onSurfaceVariant,
        )
        Text(label, style = type.bodyMedium, color = colors.onSurface)
    }
}

internal fun ruleResult(source: Source, event: Occurrence, row: Alarm?): String {
    val prefix =
        source.prefix
            ?: PrefixRule.defaults.firstOrNull { PrefixRule.matches(event.title, it) }
            ?: "Alarmoment"
    return when {
        row?.custom == true && row.active ->
            tr("Included for this event only", "Incluido solo para esta cita")
        source.mode == Mode.SELECT ->
            tr("Pick events · Choose this event", "Selección manual · Elige esta cita")
        source.mode == Mode.TIMED -> tr("All timed events", "Todos los eventos con hora")
        source.acceptsTitle(event.title) ->
            tr("Title starts with “$prefix”", "El título empieza por «$prefix»")
        else -> tr("Title needs “$prefix”", "Falta «$prefix» en el título")
    }
}
