package app.bridgealarm

import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.*

enum class Pattern(val days: Int) {
    ONCE(0),
    EVERY_DAY(127),
    WEEKDAYS(31),
    WEEKEND(96),
    CUSTOM(-1);

    fun label() =
        when (this) {
            ONCE -> tr("Once", "Una vez")
            EVERY_DAY -> tr("Daily", "Diaria")
            WEEKDAYS -> tr("Mon–Fri", "Lun–vie")
            WEEKEND -> tr("Sat–Sun", "Sáb–dom")
            CUSTOM -> tr("Custom", "Personalizada")
        }

    fun next(clock: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        nextForDays(days, clock, now, zone)
}

fun DayOfWeek.bit() = 1 shl (value - 1)

fun DayOfWeek.shortName() = getDisplayName(java.time.format.TextStyle.SHORT, BridgeLanguage.locale)

// Zero = once. Otherwise bits 0..6 are Monday..Sunday in the device's local zone.
fun nextForDays(days: Int, clock: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
    require(days in 0..127)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val time = LocalTime.parse(clock)
    for (offset in 0L..7L) {
        val date = today.plusDays(offset)
        if (days != 0 && days and date.dayOfWeek.bit() == 0) continue
        val at = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
        if (at > now) return at
    }
    error("No repeat day")
}

/**
 * The first repeat strictly after [from] whose local date is on or after [pausedUntil] (an epoch
 * day; zero or a past day has no effect). Searching from the paused day's local midnight keeps
 * daylight-saving and time-zone changes on the same path as an ordinary repeat.
 */
internal fun nextRepeat(
    days: Int,
    clock: String,
    from: Long,
    pausedUntil: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): Long {
    if (days == 0 || pausedUntil == 0L) return nextForDays(days, clock, from, zone)
    val resume = LocalDate.ofEpochDay(pausedUntil).atStartOfDay(zone).toInstant().toEpochMilli()
    return nextForDays(days, clock, maxOf(from, resume - 1), zone)
}

fun Long.localDay(zone: ZoneId = ZoneId.systemDefault()) =
    Instant.ofEpochMilli(this).atZone(zone).toLocalDate().toEpochDay()

internal fun datedOrNext(
    days: Int,
    clock: String,
    scheduledDay: Long,
    now: Long,
    zone: ZoneId,
    notBefore: Long = 0L,
): Long {
    if (days > 0 || scheduledDay == 0L) return nextForDays(days, clock, now, zone)
    val local = LocalDate.ofEpochDay(scheduledDay).atTime(LocalTime.parse(clock)).atZone(zone)
    // When clocks fall back the time exists twice. If its first instance has passed, or comes
    // before [notBefore] (a quick reminder counted across the repeated hour), the second is it.
    val first = local.withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
    val second = local.withLaterOffsetAtOverlap().toInstant().toEpochMilli()
    val floor = maxOf(now + 1, notBefore)
    return if (first < floor && second >= floor) second else first
}

internal fun Alarm.expiredDate(now: Long) = scheduledDay != 0L && !daily && nextLocal(now) <= now

/**
 * The target a dated one-time alarm was saved for, when it is still its own date and clock here.
 * Passed as notBefore, it keeps the second of two repeated times on the night clocks fall back.
 * A past target changes nothing, and after a zone change the time is resolved afresh (zero).
 */
internal fun Alarm.savedTarget(zone: ZoneId = ZoneId.systemDefault()): Long {
    if (daily || scheduledDay == 0L || clock.isBlank()) return 0L
    val local = Instant.ofEpochMilli(start).atZone(zone)
    val same =
        local.toLocalDate().toEpochDay() == scheduledDay &&
            local.toLocalTime() == LocalTime.parse(clock)
    return if (same) start else 0L
}

/** After a time zone change: the next local time, keeping a dated one-off's saved occurrence. */
internal fun Alarm.refreshedLocally(now: Long, zone: ZoneId = ZoneId.systemDefault()): Alarm =
    rearmedAt(nextLocal(now, zone, savedTarget(zone)))

fun Alarm.nextLocal(now: Long, zone: ZoneId = ZoneId.systemDefault(), notBefore: Long = 0L): Long {
    val mask = if (!daily) 0 else days.takeIf { it in 1..127 } ?: 127
    // Search by the target's local date, then subtract elapsed time. This also covers
    // daylight-saving changes and a Monday event with a Sunday-night alert.
    val candidate =
        if (mask > 0) nextRepeat(mask, clock, now + advanceMillis, pausedUntil, zone)
        else datedOrNext(mask, clock, scheduledDay, now + advanceMillis, zone, notBefore)
    val target =
        if (daily && skippedDay != 0L && candidate.localDay(zone) == skippedDay)
            nextForDays(mask, clock, candidate, zone)
        else candidate
    return target - advanceMillis
}

fun Alarm.canUndoSkip(now: Long, zone: ZoneId = ZoneId.systemDefault()) =
    daily &&
        active &&
        skippedDay != 0L &&
        nextForDays(days, clock, now + advanceMillis, zone).localDay(zone) == skippedDay

fun Alarm.skipOnce(now: Long, zone: ZoneId = ZoneId.systemDefault()): Alarm? {
    if (!manual || !active || !daily || snoozes != 0 || fire <= now || pausedOn(now, zone))
        return null
    val skip = if (canUndoSkip(now, zone)) 0L else start.localDay(zone)
    val edited = copy(skippedDay = skip)
    val at = edited.nextLocal(now, zone)
    return edited.rearmedAt(at).copy(detected = now)
}

fun Alarm.resumed(now: Long, zone: ZoneId = ZoneId.systemDefault()): Alarm {
    check(manual && state == State.PAUSED)
    return rearmedAt(nextLocal(now, zone, savedTarget(zone))).copy(detected = now)
}

fun Alarm.pattern() =
    if (!daily) Pattern.ONCE
    else Pattern.entries.find { it.days == days && days > 0 } ?: Pattern.CUSTOM

data class WakeOptions(
    val minutes: Int = 5,
    val limit: Int = 3,
    val vibrate: Boolean = true,
    val quiet: Boolean = true,
    val fadeSeconds: Int = 0,
    val face: AlarmFace = AlarmFace.HORIZON,
    val keepScreenOn: Boolean = false,
    val fadeStartPercent: Int = 1,
    val backgroundMotion: Boolean = true,
) {
    fun defer(alarm: Alarm, now: Long): Alarm? {
        if (alarm.state != State.RINGING || alarm.snoozes >= limit || minutes <= 0) return null
        return alarm.copy(
            fire = now + minutes * 60000L,
            state = State.DETECTED,
            snoozes = alarm.snoozes + 1,
            detected = now,
            armed = 0,
        )
    }
}

/** A category without a custom face inherits the default image as well as its palette. */
internal data class RingScene(
    val face: AlarmFace,
    val owner: String = "",
    val motion: Boolean = true,
    val playGif: Boolean = false,
) {
    companion object {
        fun resolve(fallback: AlarmFace, categoryId: String, custom: AlarmFace?): RingScene =
            if (categoryId.isEmpty() || custom == null) RingScene(fallback)
            else RingScene(custom, categoryId)
    }
}

class OptionStore(private val prefs: SharedPreferences) {
    internal fun faceOverride(categoryId: String): AlarmFace? {
        if (categoryId.isEmpty()) return null
        val value = prefs.getString("screen." + digest(categoryId), null) ?: return null
        return AlarmFace.entries.firstOrNull { it.name == value }
    }

    internal fun setFaceOverride(categoryId: String, face: AlarmFace?) {
        if (categoryId.isEmpty()) return
        val key = "screen." + digest(categoryId)
        prefs.edit { if (face == null) remove(key) else putString(key, face.name) }
    }

    // One token for the current import, another only for an explicit opt-in.
    internal fun gifId(owner: String): String? =
        prefs.getString("screen.clip." + digest(owner), null)

    internal fun approvedGif(owner: String): String? =
        prefs.getString("screen.play." + digest(owner), null)

    internal fun gifPlayback(owner: String): Boolean? =
        gifId(owner)?.let { it == approvedGif(owner) }

    internal fun replaceGif(owner: String, id: String?) {
        val key = digest(owner)
        prefs.edit {
            putString("screen.clip." + key, id)
            remove("screen.play." + key)
        }
    }

    internal fun setGifPlayback(owner: String, id: String, enabled: Boolean) {
        if (gifId(owner) == id)
            prefs.edit { putString("screen.play." + digest(owner), if (enabled) id else null) }
    }

    internal fun scene(categoryId: String = "", fallback: AlarmFace = read().face): RingScene {
        val scene = RingScene.resolve(fallback, categoryId, faceOverride(categoryId))
        return scene.copy(
            motion = prefs.getBoolean("backgroundMotion", true),
            playGif = scene.face == AlarmFace.PHOTO && gifPlayback(scene.owner) == true,
        )
    }

    fun read(): WakeOptions {
        val duration =
            prefs.getInt("fadeSeconds", if (prefs.getBoolean("fade", false)) 15 else 0).takeIf {
                it in AlarmRamp.durations
            } ?: 0
        // Existing enabled ramps began at 20%. A newly enabled ramp starts softly.
        val start = prefs.getInt("fadeStartPercent", if (duration == 0) 1 else 20)
        return WakeOptions(
            prefs.getInt("minutes", 5),
            prefs.getInt("limit", 3),
            prefs.getBoolean("vibrate", true),
            prefs.getBoolean("quiet", true),
            duration,
            AlarmFace.entries.find { it.name == prefs.getString("face", "") } ?: AlarmFace.HORIZON,
            prefs.getBoolean("keepScreenOn", false),
            start.takeIf { it in AlarmRamp.starts } ?: 1,
            prefs.getBoolean("backgroundMotion", true),
        )
    }

    fun save(o: WakeOptions) {
        prefs.edit {
            putInt("minutes", o.minutes)
            putInt("limit", o.limit)
            putBoolean("vibrate", o.vibrate)
            putBoolean("quiet", o.quiet)
            putInt("fadeSeconds", o.fadeSeconds)
            putInt("fadeStartPercent", o.fadeStartPercent)
            putString("face", o.face.name)
            putBoolean("backgroundMotion", o.backgroundMotion)
            putBoolean("keepScreenOn", o.keepScreenOn)
        }
    }
}

// A stable, uniformly distributed choice per occurrence. Snoozing, reloading and rebooting
// cannot be used to pick an easier task. Daily repetitions use the next occurrence instant.
fun Alarm.challenge(): Task =
    if (task != Task.RANDOM) task
    else Task.basics[digest("$id:$start").take(8).toLong(16).rem(3).toInt()]

fun Alarm.statusText() =
    if (state == State.ARMED && snoozes > 0) tr("Snoozed", "Pospuesta") else state.label()
