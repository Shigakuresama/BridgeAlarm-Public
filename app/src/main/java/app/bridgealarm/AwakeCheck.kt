package app.bridgealarm

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri

/**
 * "Still awake?" is an ordinary alarm row with its own ID, so it is armed with setAlarmClock,
 * survives Doze and reboots, and rings through the normal challenge. The row's advance holds the
 * quiet prompt: it first fires [AWAKE_WINDOW_MS] early (the prompt), then at its start (the ring).
 */
internal const val AWAKE_PREFIX = "awake-"
internal const val AWAKE_DELAY_MS = 5 * 60_000L
internal const val AWAKE_WINDOW_MS = 60_000L

internal val Alarm.awakeRecheck: Boolean
    get() = id.startsWith(AWAKE_PREFIX)

internal fun awakeIdFor(alarmId: String) = AWAKE_PREFIX + alarmId

/**
 * The prompt is due before the row's start. A snoozed or delayed ring has no prompt left, and a
 * check that already rang goes straight back to ringing, even if the clock was moved back.
 */
internal val Alarm.awakePromptDue: Boolean
    get() = awakeRecheck && snoozes == 0 && !awakeRang && fire < start

/**
 * The check to schedule when [this] alarm's challenge is cleared at [now], or null. Only personal
 * alarms with the switch on. Clearing a check never schedules another, so it cannot loop. Its ID
 * is derived from the alarm, so a second stop replaces the pending check instead of stacking.
 */
internal fun Alarm.awakeFollowUp(now: Long): Alarm? {
    if (!awakeCheck || !manual || shared || soundTest || awakeRecheck) return null
    val ring = now + AWAKE_DELAY_MS + AWAKE_WINDOW_MS
    return Alarm(
        awakeIdFor(id),
        title,
        ring,
        task,
        leadSeconds = (AWAKE_WINDOW_MS / 1000).toInt(),
        fire = ring - AWAKE_WINDOW_MS,
        phrase = phrase,
        sound = sound,
        phraseMode = phraseMode,
        categoryId = categoryId,
        detected = now,
    )
}

/**
 * Only a waiting check can be withdrawn with "I'm up". Once it has rung, even if it was snoozed
 * or a restart put it back to wait for its ring, only its challenge stops it.
 */
internal val Alarm.awakeConfirmable: Boolean
    get() = awakeRecheck && active && snoozes == 0 && !awakeRang

/**
 * A check row never carries the "Still awake?" switch itself (it cannot be edited and never
 * schedules another check), so on a check the stored flag records that it has rung.
 */
internal val Alarm.awakeRang: Boolean
    get() = awakeRecheck && awakeCheck

/** [this] row as it starts ringing. A check remembers that it rang, across restarts too. */
internal fun Alarm.ringing(): Alarm =
    copy(state = State.RINGING, awakeCheck = awakeCheck || awakeRecheck)

/**
 * Runs the optional "Still awake?" step after a stop has been committed. If it fails, [report]
 * hears about it and [cleanup] still runs, so the stopped alarm never starts sounding again.
 */
internal inline fun afterStop(followUp: () -> Unit, report: (Exception) -> Unit, cleanup: () -> Unit) {
    try {
        followUp()
    } catch (e: Exception) {
        report(e)
    }
    cleanup()
}

/** A ring cut short by a restart rings again through an exact alarm [RING_RECOVERY_MS] later. */
internal const val RING_RECOVERY_MS = 4000L

internal fun Alarm.recoveredRing(now: Long): Alarm =
    copy(fire = now + RING_RECOVERY_MS, state = State.DETECTED)

/**
 * Spanish says "a la 1:05" but "a las 2:05". [hour] is 0..23; a 12-hour clock reads 13:05 as 1:05.
 */
internal fun spanishAt(hour: Int, is24: Boolean) =
    if (hour == 1 || (!is24 && hour == 13)) "a la" else "a las"

internal fun Context.spanishAt(at: Long): String =
    spanishAt(
        java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).hour,
        android.text.format.DateFormat.is24HourFormat(this),
    ) + " " + time(at)

/**
 * The notification's links name the check and the exact round they were made for (its detected
 * time). A stale link from an earlier round never withdraws a newer check.
 */
private const val AWAKE_LINK = "bridge://awake/"

internal fun awakeLink(row: Alarm) = "$AWAKE_LINK${row.id}/${row.detected}"

/** The check ID and round named by [link], or null for anything else. */
internal fun awakeTarget(link: String?): Pair<String, Long>? {
    val rest = link?.takeIf { it.startsWith(AWAKE_LINK) }?.removePrefix(AWAKE_LINK) ?: return null
    val id = rest.substringBeforeLast('/', "")
    if (!id.startsWith(AWAKE_PREFIX) || id.length > 128 || id.any { it in "/?#" }) return null
    val round = rest.substringAfterLast('/').takeIf { r -> r.all { it.isDigit() } }
    return id to (round?.toLongOrNull() ?: return null)
}

/**
 * Between the prompt and the ring, within the minute the prompt gives. After a restart, which
 * clears notifications, a check in this window asks again.
 */
internal fun Alarm.awakePromptShowing(now: Long) =
    awakeConfirmable && !awakePromptDue && fire > now && fire - now <= AWAKE_WINDOW_MS

/** After the prompt: ring at the row's start, and never sooner than a full minute from now. */
internal fun Alarm.afterAwakePrompt(now: Long): Alarm =
    copy(
        fire = maxOf(start, now + AWAKE_WINDOW_MS),
        state = State.DETECTED,
        armed = 0,
        detected = now,
    )

object AwakeNotice {
    /** Opens the Alarms tab. It confirms nothing, so another app sending it does no harm. */
    const val OPEN = "app.bridgealarm.AWAKE_OPEN"
    private const val CHANNEL = "awake"
    private const val ID = 79

    private fun channel(manager: NotificationManager) {
        // High importance so the question peeks on screen; no sound or vibration of its own.
        manager.createNotificationChannel(
            NotificationChannel(
                    CHANNEL,
                    tr("Still awake?", "¿Sigues despierto?"),
                    NotificationManager.IMPORTANCE_HIGH,
                )
                .apply {
                    setSound(null, null)
                    enableVibration(false)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                },
        )
    }

    // Both targets are not exported: only this notification can confirm a check.
    private fun confirmIntent(c: Context, row: Alarm) =
        PendingIntent.getBroadcast(
            c,
            0,
            Intent(c, AwakeReceiver::class.java).setData(awakeLink(row).toUri()),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun openIntent(c: Context, row: Alarm) =
        PendingIntent.getActivity(
            c,
            0,
            Intent(c, AwakeConfirmActivity::class.java).setData(awakeLink(row).toUri()),
            PendingIntent.FLAG_IMMUTABLE,
        )

    fun show(c: Context, row: Alarm) {
        val manager = c.getSystemService(NotificationManager::class.java)
        channel(manager)
        if (!manager.areNotificationsEnabled()) return
        val n =
            NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.notice)
                .setContentTitle(tr("Still awake?", "¿Sigues despierto?"))
                .setContentText(
                    tr(
                        "Tap I’m up, or the alarm rings again at ${c.time(row.fire)}.",
                        "Toca Ya me levanté o la alarma volverá a sonar ${c.spanishAt(row.fire)}.",
                    ),
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setTimeoutAfter(maxOf(1_000L, row.fire - System.currentTimeMillis()))
                .setContentIntent(openIntent(c, row))
                .addAction(R.drawable.notice, tr("I’m up", "Ya me levanté"), confirmIntent(c, row))
                .build()
        manager.notify(row.id, ID, n)
    }

    fun clear(c: Context, id: String) {
        c.getSystemService(NotificationManager::class.java).cancel(id, ID)
    }
}

class AwakeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val (id, round) = awakeTarget(i.dataString) ?: return
        val pending = goAsync()
        c.engine().confirmAwake(id, round) { pending.finish() }
    }
}

/**
 * Tapping the prompt itself: confirm, then open the Alarms tab. Not exported, kept out of Recents
 * and history, and a restored or relaunched copy confirms nothing.
 */
class AwakeConfirmActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val fresh =
            state == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        val target = awakeTarget(intent.dataString)
        if (fresh && target != null) engine().confirmAwake(target.first, target.second)
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(AwakeNotice.OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}

/** Home shows a pending check with a direct I'm up, instead of listing it as an alarm. */
@Composable
internal fun AwakeCheckCard(a: MainActivity, row: Alarm) {
    Panel {
        Info(
            Icons.Outlined.WbSunny,
            tr("Still awake?", "¿Sigues despierto?"),
            when {
                !row.awakeConfirmable ->
                    tr(
                        "${row.title} rings again at ${a.time(row.fire)}. Its challenge stops it.",
                        "${row.title} volverá a sonar ${a.spanishAt(row.fire)}. Su reto la detiene.",
                    )
                row.awakePromptDue ->
                    tr(
                        "Check at ${a.time(row.fire)} for ${row.title}",
                        "Comprobación ${a.spanishAt(row.fire)} para ${row.title}",
                    )
                else ->
                    tr(
                        "${row.title} rings again at ${a.time(row.fire)} unless you confirm.",
                        "${row.title} volverá a sonar ${a.spanishAt(row.fire)} si no confirmas.",
                    )
            },
        )
        if (row.awakeConfirmable)
            FilledTonalButton(
                { a.engine().confirmAwake(row.id, row.detected) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(tr("I’m up", "Ya me levanté"))
            }
    }
}

/** Off by default. Lives with the challenge because it decides what happens after it. */
@Composable
internal fun AwakeCheckSwitch(checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(tr("Check I’m awake", "Comprobar que sigo despierto"), style = type.titleSmall)
            Hint(
                tr(
                    "5 minutes after you stop it, a quiet notice asks if you’re up. No answer within a minute and it rings again.",
                    "5 minutos después de detenerla, un aviso silencioso pregunta si sigues despierto. Si no respondes en un minuto, vuelve a sonar.",
                ),
            )
        }
        Switch(checked, null)
    }
}
