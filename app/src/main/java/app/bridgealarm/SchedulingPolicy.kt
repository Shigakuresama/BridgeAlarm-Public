package app.bridgealarm

import java.time.ZoneId

internal const val MISSED_AFTER_MS = 10 * 60 * 1000L
internal const val MAX_PHONE_ALARMS = 128

internal data class PhoneQueue(val selected: List<Alarm>, val waiting: List<Alarm>)

/** Only tied instants prefer personal alarms. Storage order and sync order are immaterial. */
internal fun selectPhoneAlarms(rows: List<Alarm>, now: Long): PhoneQueue {
    val eligible =
        rows
            .filter { it.active && it.fire >= now - MISSED_AFTER_MS }
            .sortedWith(compareBy<Alarm> { it.fire }.thenBy { it.shared }.thenBy { it.id })
    return PhoneQueue(eligible.take(MAX_PHONE_ALARMS), eligible.drop(MAX_PHONE_ALARMS))
}

/** A finished alarm is a draft only when the user opens that specific occurrence from Recent. */
internal val Alarm.reusable: Boolean
    get() =
        manual && !soundTest && clock.isNotBlank() && (state == State.DONE || state == State.MISSED)

internal fun Alarm.editableFor(reuseFire: Long?): Boolean =
    if (reuseFire != null) reusable && fire == reuseFire
    else manual && !soundTest && !awakeRecheck && (active || state == State.PAUSED)

internal data class ManualTiming(
    val at: Long,
    val skippedDay: Long,
    val snoozes: Int,
    val pausedUntil: Long = 0,
) {
    fun applyTo(row: Alarm, paused: Boolean) =
        row.copy(
            start = if (snoozes > 0) row.start else at + row.advanceMillis,
            fire = at,
            skippedDay = skippedDay,
            pausedUntil = pausedUntil,
            snoozes = snoozes,
            state = if (paused) State.PAUSED else State.DETECTED,
            armed = 0,
        )
}

/** The editor and the serialized writer make the same decision, including after midnight. */
internal fun manualTiming(
    previous: Alarm?,
    clock: String,
    days: Int,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    scheduledDay: Long = if (days == 0) previous?.scheduledDay ?: 0L else 0L,
    leadSeconds: Int = previous?.leadSeconds ?: 0,
    notBefore: Long = 0L,
): ManualTiming {
    require(leadSeconds in 0..MAX_ADVANCE_SECONDS)
    val same =
        previous != null &&
            previous.clock == clock &&
            previous.days == days &&
            previous.scheduledDay == scheduledDay &&
            previous.daily == (days > 0)
    if (previous != null && same) {
        if (
            previous.snoozes > 0 &&
                previous.active &&
                previous.fire > now &&
                previous.leadSeconds == leadSeconds
        )
            return ManualTiming(
                previous.fire,
                previous.skippedDay,
                previous.snoozes,
                previous.pausedUntil,
            )
        // An unrelated edit keeps a dated one-time alarm on the occurrence it was saved for,
        // such as a quick reminder's second 01:11 on the night clocks fall back.
        val kept =
            notBefore.takeIf { it != 0L }
                ?: previous
                    .takeIf { it.active || it.state == State.PAUSED }
                    ?.savedTarget(zone)
                ?: 0L
        val next = previous.copy(leadSeconds = leadSeconds).nextLocal(now, zone, kept)
        return ManualTiming(next, previous.skippedDay, 0, previous.pausedUntil)
    }
    val advance = leadSeconds * 1_000L
    // A new time or new days keep a pause that has not ended. A one-time alarm has no pause.
    val pause = previous?.pausedUntil?.takeIf { days > 0 && it > now.localDay(zone) } ?: 0L
    val target =
        if (days > 0) nextRepeat(days, clock, now + advance, pause, zone)
        else datedOrNext(days, clock, scheduledDay, now + advance, zone, notBefore)
    return ManualTiming(target - advance, 0, 0, pause)
}

/** Only personal alarms are copied. Calendar, group, friend and sound-test rows have an owner. */
internal val Alarm.duplicable: Boolean
    get() = manual && !shared && !soundTest && clock.isNotBlank()

/**
 * A new, enabled personal alarm with the same settings, saved like one made with +. History,
 * snoozes and skipped dates stay with the original. A date that has passed rings next instead.
 */
internal fun Alarm.duplicate(
    newId: String,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): Alarm? {
    if (!duplicable || newId == id || leadSeconds !in 0..MAX_ADVANCE_SECONDS) return null
    val suffix = tr(" (copy)", " (copia)")
    val name = title.trim().ifEmpty { "Alarmoment" }.take(70 - suffix.length).trimEnd()
    fun timing(day: Long) = manualTiming(null, clock, days, now, zone, day, leadSeconds)
    val dated = if (days == 0 && scheduledDay != 0L && timing(scheduledDay).at > now) scheduledDay else 0L
    val next = timing(dated)
    val draft =
        Alarm(
            newId,
            name + suffix,
            next.at + leadSeconds * 1_000L,
            task,
            leadSeconds = leadSeconds,
            daily = days > 0,
            days = days,
            clock = clock,
            sound = sound,
            phrase = phrase,
            phraseMode = phraseMode,
            scheduledDay = dated,
            categoryId = categoryId,
        )
    return next.applyTo(draft, paused = false)
}
