package app.bridgealarm

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import java.time.Instant
import java.time.ZoneId

// Everything here stays on the phone: a few preferences, the local clock and the alarm list.

internal const val CHECK_IN_ALARMS = 3
internal const val CHECK_IN_WEEK_MS = 7 * 86_400_000L
/** Ask about an alarm only while it is still fresh in the person's memory. */
internal const val CHECK_IN_FRESH_MS = 86_400_000L

/**
 * The last real alarm someone stopped. Sound tests and silent practice never write one.
 * [ordinal] counts real stops on this phone, 1 for the first, whether or not Home was opened.
 */
internal data class AlarmStop(val id: String, val fire: Long, val at: Long, val ordinal: Int = 0) {
    // A daily alarm keeps its id, so the stop time tells one morning from the next.
    val key
        get() = "$id@$at"

    /** The ring time without seconds; `time()` then uses the phone's 12/24 h format. */
    val minute
        get() = Math.floorDiv(fire, 60_000L) * 60_000L

    fun encode() = "$id\n$fire\n$at\n$ordinal"

    companion object {
        fun decode(text: String?): AlarmStop? {
            val parts = text?.split('\n') ?: return null
            if (parts.size != 4 || parts[0].isEmpty()) return null
            val fire = parts[1].toLongOrNull() ?: return null
            val at = parts[2].toLongOrNull() ?: return null
            val ordinal = parts[3].toIntOrNull() ?: return null
            return AlarmStop(parts[0], fire, at, ordinal)
        }
    }
}

internal enum class FollowUp {
    NONE,
    BUBBLES,
    REPORT,
}

/** First-week check-in state. Saved as plain preferences, so it survives updates. */
internal data class CheckIn(
    /** "Yes, it worked" ends the check-ins for good. */
    val closed: Boolean = false,
    /** When the first card appeared. The week counts from here. */
    val since: Long = 0L,
    /** Stops that already showed a card. Showing one again neither counts nor restarts the week. */
    val asked: Set<String> = emptySet(),
    /** Stops answered or dismissed. */
    val handled: Set<String> = emptySet(),
    val followUp: FollowUp = FollowUp.NONE,
) {
    fun ask(stop: AlarmStop?, now: Long, ringing: Boolean): AlarmStop? =
        when {
            stop == null || closed || ringing -> null
            since > 0 && now - since > CHECK_IN_WEEK_MS -> null
            now - stop.at > CHECK_IN_FRESH_MS -> null
            stop.key in handled -> null
            // The first three real stops, counted when they happen, not when a card is seen.
            stop.ordinal !in 1..CHECK_IN_ALARMS -> null
            else -> stop
        }

    fun shown(stop: AlarmStop, now: Long) =
        if (stop.key in asked) this
        else copy(since = if (since == 0L) now else since, asked = asked + stop.key)

    fun worked(stop: AlarmStop) =
        copy(closed = true, handled = handled + stop.key, followUp = FollowUp.BUBBLES)

    fun wentWrong(stop: AlarmStop) =
        copy(handled = handled + stop.key, followUp = FollowUp.REPORT)

    fun dismissed(stop: AlarmStop) = copy(handled = handled + stop.key)

    fun followUpDone() = copy(followUp = FollowUp.NONE)

    /** A suggestion never covers a ringing alarm. */
    fun followUp(ringing: Boolean) = if (ringing) FollowUp.NONE else followUp
}

internal class FirstWeek(private val prefs: SharedPreferences) {
    var checkIn by mutableStateOf(read(prefs))
        private set

    fun update(change: (CheckIn) -> CheckIn) {
        val next = change(checkIn)
        if (next == checkIn) return
        checkIn = next
        prefs.edit {
            putBoolean(CLOSED, next.closed)
            putLong(SINCE, next.since)
            putStringSet(ASKED, next.asked)
            putStringSet(HANDLED, next.handled)
            putString(FOLLOW_UP, next.followUp.name)
        }
    }

    fun lastStop() = AlarmStop.decode(prefs.getString(STOP, null))

    companion object {
        private const val STOP = "firstWeek.lastStop"
        private const val STOPS = "firstWeek.stops"
        private const val CLOSED = "firstWeek.closed"
        private const val SINCE = "firstWeek.since"
        private const val ASKED = "firstWeek.asked"
        private const val HANDLED = "firstWeek.handled"
        private const val FOLLOW_UP = "firstWeek.followUp"

        /** Numbers [stop] as the next real stop on this phone and keeps it as the last one. */
        fun recordStop(prefs: SharedPreferences, stop: AlarmStop): AlarmStop {
            val ordinal = prefs.getInt(STOPS, 0).coerceAtLeast(0) + 1
            val numbered = stop.copy(ordinal = ordinal)
            prefs.edit {
                putInt(STOPS, ordinal)
                putString(STOP, numbered.encode())
            }
            return numbered
        }

        fun read(prefs: SharedPreferences) =
            CheckIn(
                closed = prefs.getBoolean(CLOSED, false),
                since = prefs.getLong(SINCE, 0L),
                // Copy: Android may reuse the stored set.
                asked = prefs.getStringSet(ASKED, null)?.toSet().orEmpty(),
                handled = prefs.getStringSet(HANDLED, null)?.toSet().orEmpty(),
                followUp =
                    FollowUp.entries.firstOrNull { it.name == prefs.getString(FOLLOW_UP, null) }
                        ?: FollowUp.NONE,
            )
    }
}

internal enum class MascotMood(val art: Artwork) {
    /** The sleepy capybara with its moon and alarm clock. */
    EVENING(Artwork.NAP),
    /** The red panda that opened the lock. */
    MORNING(Artwork.LOCK),
}

/** [fire] and [now] are the hero card's own alarm and clock, so both countdowns agree. */
internal data class Mascot(val mood: MascotMood, val fire: Long = 0L, val now: Long = 0L) {
    val text: String
        get() =
            when (mood) {
                MascotMood.EVENING -> {
                    // The same "7 h 20 min" as the card's "In 7 h 20 min" line.
                    val left = remainingSpan(fire, now).orEmpty()
                    tr("All set · $left until wake-up", "Todo listo · $left para despertar")
                }
                MascotMood.MORNING ->
                    tr("Good morning — challenge cleared!", "¡Buenos días, reto superado!")
            }
}

private const val WAKE_WINDOW_MS = 16 * 3_600_000L

/**
 * Only the local clock and the alarm list decide. Evening (6 PM to 4 AM) with a morning alarm
 * armed: the capybara. Morning (4 AM to noon) after a real alarm was cleared today: the red panda.
 */
internal fun mascotFor(
    alarms: List<Alarm>,
    next: Alarm?,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): Mascot? {
    if (alarms.any { it.state == State.RINGING }) return null
    val hour = Instant.ofEpochMilli(now).atZone(zone).hour
    if (hour in 4..11) {
        val today = now.localDay(zone)
        return if (alarms.any { it.completedOn(today, zone) }) Mascot(MascotMood.MORNING) else null
    }
    if (hour in 12..17) return null
    if (next == null || next.state != State.ARMED || next.soundTest) return null
    val until = next.fire - now
    if (remainingSpan(next.fire, now) == null || until > WAKE_WINDOW_MS) return null
    if (Instant.ofEpochMilli(next.fire).atZone(zone).hour !in 3..11) return null
    return Mascot(MascotMood.EVENING, next.fire, now)
}

/** Tests pin the Home clock here. Null follows the phone. */
@VisibleForTesting internal var homeClockOverride by mutableStateOf<Long?>(null)

internal val MainActivity.homeNow
    get() = homeClockOverride ?: wallTime

@Composable
internal fun CheckInCard(
    a: MainActivity,
    stop: AlarmStop,
    week: FirstWeek,
    open: (Destination) -> Unit,
) {
    LaunchedEffect(stop.key) { week.update { it.shown(stop, System.currentTimeMillis()) } }
    val time = a.time(stop.minute)
    FirstWeekSurface(
        tr(
            "Did your $time alarm ring the way you expected?",
            "¿Tu alarma de las $time sonó como esperabas?",
        ),
        heading = true,
        dismiss = { week.update { it.dismissed(stop) } },
    ) {
        Button({ week.update { it.worked(stop) } }, Modifier.heightIn(min = 48.dp)) {
            Text(tr("Yes, it worked", "Sí, funcionó"))
        }
        // The card is tinted, so keep the outline and label at full contrast.
        OutlinedButton(
            {
                week.update { it.wentWrong(stop) }
                open(Destination.SETUP)
            },
            Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSecondaryContainer),
            border = BorderStroke(1.dp, colors.onSecondaryContainer),
        ) {
            Text(tr("Something went wrong", "Algo falló"))
        }
    }
}

@Composable
internal fun FollowUpCard(
    a: MainActivity,
    followUp: FollowUp,
    week: FirstWeek,
    open: (Destination) -> Unit,
) {
    val done = { week.update { it.followUpDone() } }
    when (followUp) {
        FollowUp.NONE -> Unit
        FollowUp.BUBBLES ->
            FirstWeekSurface(
                tr(
                    "Glad it worked! For gentle nudges during the day, try a bubble reminder.",
                    "¡Qué bien! Para avisos suaves durante el día, prueba un recordatorio flotante.",
                ),
                dismiss = done,
            ) {
                Button(
                    {
                        done()
                        open(Destination.BUBBLES)
                    },
                    Modifier.heightIn(min = 48.dp),
                ) {
                    Text(tr("Try bubbles", "Probar burbujas"))
                }
            }
        FollowUp.REPORT ->
            FirstWeekSurface(
                tr(
                    "Sorry about that. If it happens again, you can email us what you noticed. Nothing is attached automatically.",
                    "Lo sentimos. Si vuelve a pasar, puedes escribirnos lo que notaste. No se adjunta nada automáticamente.",
                ),
                dismiss = done,
            ) {
                Button(
                    {
                        done()
                        a.emailAlarmReport(open)
                    },
                    Modifier.heightIn(min = 48.dp),
                ) {
                    Text(tr("Email us", "Escríbenos"))
                }
            }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FirstWeekSurface(
    message: String,
    heading: Boolean = false,
    dismiss: () -> Unit,
    actions: @Composable () -> Unit,
) {
    Surface(color = colors.secondaryContainer, shape = Shell) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 4.dp, top = 6.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    message,
                    Modifier.weight(1f)
                        .padding(top = 12.dp, bottom = 10.dp)
                        .then(if (heading) Modifier.semantics { heading() } else Modifier),
                    style = if (heading) type.titleMedium else type.bodyLarge,
                    color = colors.onSecondaryContainer,
                )
                IconButton(dismiss) {
                    Icon(Icons.Outlined.Close, tr("Not now", "Ahora no"))
                }
            }
            FlowRow(
                Modifier.padding(end = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                actions()
            }
        }
    }
}

/** Opens the person's own email app with a blank template. Nothing about the phone is added. */
internal fun MainActivity.emailAlarmReport(open: (Destination) -> Unit) {
    val email = supportEmail
    val intent =
        Intent(Intent.ACTION_SENDTO, ("mailto:" + Uri.encode(email)).toUri())
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(email))
            .putExtra(
                Intent.EXTRA_SUBJECT,
                tr("My alarm didn’t ring as expected", "Mi alarma no sonó como esperaba"),
            )
            .putExtra(
                Intent.EXTRA_TEXT,
                tr(
                    "What happened (for example: no sound, late, or the screen stayed dark)?\n\n",
                    "¿Qué pasó? (por ejemplo: sin sonido, tarde o la pantalla no se encendió)\n\n",
                ),
            )
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // No email app: About shows the address with a copy button.
        open(Destination.ABOUT)
    }
}
