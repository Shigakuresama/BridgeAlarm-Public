package app.bridgealarm

// Advance notice is a preference. The appointment is the last legitimate point to alert.
// Keep the requested advance on the row so that a later edit restores it automatically.
object CalendarTiming {
    fun alertAt(start: Long, leadSeconds: Int, now: Long, old: Alarm? = null): Long {
        val requested = start - leadSeconds * 1_000L
        if (old != null && old.start == start) {
            if (old.state == State.DONE || old.state == State.RINGING) return old.fire
            // A notification from Calendar can race the exact alarm broadcast. Never
            // cancel the pending delivery just because its scheduled time arrived.
            if (
                old.leadSeconds == leadSeconds &&
                    old.fire == requested &&
                    (old.state == State.ARMED || old.state == State.DETECTED && old.armed > 0L) &&
                    now - requested in 0L..600_000L
            )
                return old.fire
            // A fallback that has already reached the start time must not move backwards.
            if (now >= start && old.leadSeconds == leadSeconds && old.fire == start) return start
        }
        return if (requested <= now && start > now) start else requested
    }
}

val Alarm.atStartInsteadOfLead: Boolean
    get() = !manual && leadSeconds > 0 && fire == start && snoozes == 0

fun Alarm.startSuffix(): String =
    if (atStartInsteadOfLead && state == State.ARMED) tr("  ·  At start", "  ·  Al empezar") else ""

// Views share this chronological order. Home assigns each row to just one section.
fun List<Alarm>.comingUp(): List<Alarm> = filter {
    it.active
}
    .sortedWith(compareBy(Alarm::fire, Alarm::id))

fun remainingText(at: Long, now: Long): String {
    val span = remainingSpan(at, now)
    return when {
        span != null -> tr("In $span", "En $span")
        at - now < 1L -> tr("Due now", "Ahora")
        else -> tr("Under 1 min", "Menos de 1 min")
    }
}

/** "7 h 20 min", the duration inside [remainingText]. Null under one minute. */
internal fun remainingSpan(at: Long, now: Long): String? {
    val mins = ((at - now + 59_999L) / 60_000L).coerceAtLeast(0)
    val hours = mins / 60
    val days = hours / 24
    return when {
        mins == 0L || at - now < 60_000L -> null
        mins < 60 -> "$mins min"
        hours < 24 -> if (mins % 60 == 0L) "$hours h" else "$hours h ${mins % 60} min"
        else -> if (hours % 24 == 0L) "$days d" else "$days d ${hours % 24} h"
    }
}

internal fun Alarm.canEditEvent(now: Long) =
    !manual && !shared && active && snoozes == 0 && fire > now && start > now

/** Compare the visible rule, not sync timestamps that can change during a harmless refresh. */
internal fun Alarm.editEventRule(expected: Alarm, early: Int, challenge: Task, now: Long): Alarm? {
    if (!canEditEvent(now) || early !in 0..MAX_ADVANCE_SECONDS) return null
    if (
        id != expected.id ||
            source != expected.source ||
            start != expected.start ||
            fire != expected.fire ||
            leadSeconds != expected.leadSeconds ||
            task != expected.task
    )
        return null
    return copy(
        custom = true,
        leadSeconds = early,
        task = challenge,
        fire = CalendarTiming.alertAt(start, early, now),
        detected = now,
        armed = 0,
        state = State.DETECTED,
    )
}
