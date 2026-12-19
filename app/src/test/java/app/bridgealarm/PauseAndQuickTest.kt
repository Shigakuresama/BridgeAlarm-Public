package app.bridgealarm

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

/** Pause until a date, the "Still awake?" check and quick reminders. Fictitious alarms only. */
class PauseAndQuickTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    // Friday 6 March 2026, 04:00 in Los Angeles. Daylight saving starts on Sunday 8 March.
    private val now = Instant.parse("2026-03-06T12:00:00Z").toEpochMilli()
    private val clock = "07:30"
    private val weekdays =
        Alarm(
            "walk",
            "Morning walk",
            Pattern.WEEKDAYS.next(clock, now, zone),
            Task.MATH,
            daily = true,
            clock = clock,
            days = Pattern.WEEKDAYS.days,
            state = State.ARMED,
        )

    private fun day(text: String) = LocalDate.parse(text).toEpochDay()

    private fun at(text: String) = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    // Pause date math

    @Test
    fun pausingSkipsEveryOccurrenceBeforeTheDateAcrossSpringForward() {
        val paused = weekdays.pauseUntil(day("2026-03-11"), now, zone)!!
        // Fri 6, Mon 9 and Tue 10 do not ring. Wednesday rings at 07:30 PDT.
        assertEquals(at("2026-03-11T07:30-07:00[America/Los_Angeles]"), paused.fire)
        assertEquals(paused.fire, paused.start)
        assertEquals(State.DETECTED, paused.state)
        assertTrue(paused.pausedOn(now, zone))
        // Re-arming (boot, exact access, schedule refresh) keeps the same answer.
        assertEquals(paused.fire, paused.nextLocal(now + 3_600_000L, zone))
    }

    @Test
    fun aDateOnANonRepeatDayRingsOnTheNextRepeatDay() {
        val paused = weekdays.pauseUntil(day("2026-03-14"), now, zone)!!
        // Saturday 14 → Monday 16.
        assertEquals(at("2026-03-16T07:30-07:00[America/Los_Angeles]"), paused.fire)
    }

    @Test
    fun theResumeDayItselfRingsAndIsNoLongerShownAsPaused() {
        val paused = weekdays.pauseUntil(day("2026-03-09"), now, zone)!!
        val resumeMorning = at("2026-03-09T06:00-07:00[America/Los_Angeles]")
        assertFalse(paused.pausedOn(resumeMorning, zone))
        assertEquals(at("2026-03-09T07:30-07:00[America/Los_Angeles]"), paused.nextLocal(resumeMorning, zone))
        // After it rings, the pause has no further effect.
        val afterRing = at("2026-03-09T07:31-07:00[America/Los_Angeles]")
        assertEquals(at("2026-03-10T07:30-07:00[America/Los_Angeles]"), paused.nextLocal(afterRing, zone))
    }

    @Test
    fun aMidnightAlarmOnTheResumeDayRingsThatNight() {
        val midnight = weekdays.copy(clock = "00:00", days = 127)
        val paused = midnight.pauseUntil(day("2026-03-10"), now, zone)!!
        assertEquals(at("2026-03-10T00:00-07:00[America/Los_Angeles]"), paused.fire)
    }

    @Test
    fun aTimeZoneChangeKeepsTheLocalResumeDate() {
        val paused = weekdays.pauseUntil(day("2026-03-11"), now, zone)!!
        val madrid = ZoneId.of("Europe/Madrid")
        // The phone moves to Madrid: the same local date and clock, in the new zone.
        assertEquals(at("2026-03-11T07:30+01:00[Europe/Madrid]"), paused.nextLocal(now, madrid))
    }

    @Test
    fun anAdvanceStillUsesTheTargetDate() {
        val early = weekdays.copy(leadSeconds = 900, start = weekdays.start)
        val paused = early.pauseUntil(day("2026-03-11"), now, zone)!!
        assertEquals(at("2026-03-11T07:15-07:00[America/Los_Angeles]"), paused.fire)
        assertEquals(at("2026-03-11T07:30-07:00[America/Los_Angeles]"), paused.start)
    }

    @Test
    fun onlyEnabledRepeatingPersonalAlarmsFromTomorrowToSixtyDays() {
        val today = now.localDay(zone)
        assertNull(weekdays.pauseUntil(today, now, zone))
        assertNull(weekdays.pauseUntil(today + MAX_PAUSE_DAYS + 1, now, zone))
        assertNotNull(weekdays.pauseUntil(today + 1, now, zone))
        assertNotNull(weekdays.pauseUntil(today + MAX_PAUSE_DAYS, now, zone))
        assertNull(weekdays.copy(daily = false, days = 0).pauseUntil(today + 3, now, zone))
        assertNull(weekdays.copy(source = "work").pauseUntil(today + 3, now, zone))
        assertNull(weekdays.copy(source = "group:x").pauseUntil(today + 3, now, zone))
        assertNull(weekdays.copy(id = TEST_ALARM_ID).pauseUntil(today + 3, now, zone))
        assertNull(weekdays.copy(id = awakeIdFor("walk")).pauseUntil(today + 3, now, zone))
        assertNull(weekdays.copy(snoozes = 1).pauseUntil(today + 3, now, zone))
        assertNull(weekdays.copy(state = State.RINGING).pauseUntil(today + 3, now, zone))
        assertNull(weekdays.copy(state = State.PAUSED).pauseUntil(today + 3, now, zone))
    }

    @Test
    fun pausingReplacesASkippedDateAndBlocksSkippingUntilItEnds() {
        val skipped = weekdays.skipOnce(now, zone)!!
        assertNotEquals(0L, skipped.skippedDay)
        val paused = skipped.pauseUntil(day("2026-03-11"), now, zone)!!
        assertEquals(0L, paused.skippedDay)
        assertNull(paused.skipOnce(now, zone))
    }

    @Test
    fun resumeNowRestoresTheNextOrdinaryRepeat() {
        val paused = weekdays.pauseUntil(day("2026-04-20"), now, zone)!!
        val resumed = paused.resumeNow(now, zone)!!
        assertEquals(0L, resumed.pausedUntil)
        assertEquals(weekdays.fire, resumed.fire)
        assertEquals(State.DETECTED, resumed.state)
        assertFalse(resumed.pausedOn(now, zone))
        assertNull(resumed.resumeNow(now, zone))
        // A switched-off alarm only forgets the date; it stays off.
        val off = paused.copy(state = State.PAUSED).resumeNow(now, zone)!!
        assertEquals(State.PAUSED, off.state)
        assertEquals(0L, off.pausedUntil)
        assertEquals(weekdays.fire, off.resumed(now, zone).fire)
    }

    @Test
    fun switchingOffEndsADatedPauseSoNothingClaimsADateItWillNotRing() {
        val paused = weekdays.pauseUntil(day("2026-03-11"), now, zone)!!
        val off = paused.switchedOff()
        assertEquals(State.PAUSED, off.state)
        assertEquals(0L, off.pausedUntil)
        assertFalse(off.pausedOn(now, zone))
        // Turning it back on rings at the next ordinary repeat, as for any switched-off alarm.
        assertEquals(weekdays.fire, off.resumed(now, zone).fire)
        // A switched-off row never reads as "Paused until", even with a stored date.
        assertFalse(paused.copy(state = State.PAUSED).pausedOn(now, zone))
    }

    // Friday-only, seen on Monday 9 March 2026 at 06:00.
    private val monday = at("2026-03-09T06:00-07:00[America/Los_Angeles]")
    private val fridays =
        weekdays.copy(
            id = "fri",
            days = java.time.DayOfWeek.FRIDAY.bit(),
            fire = at("2026-03-13T07:30-07:00[America/Los_Angeles]"),
        ).let { it.copy(start = it.fire) }

    @Test
    fun aPauseMustHoldBackAtLeastTheNextRepeat() {
        // Wednesday comes before this Friday's repeat: it would hold nothing back: refused.
        assertNull(fridays.pauseUntil(day("2026-03-11"), monday, zone))
        assertNull(fridays.pauseUntil(day("2026-03-13"), monday, zone))
        assertEquals(day("2026-03-14")..day("2026-05-08"), fridays.pauseDays(monday, zone))
        val paused = fridays.pauseUntil(day("2026-03-14"), monday, zone)!!
        assertEquals(at("2026-03-20T07:30-07:00[America/Los_Angeles]"), paused.fire)
        assertTrue(paused.pausedOn(monday, zone))
    }

    @Test
    fun aSkippedRepeatIsNeverUndoneByAPause() {
        val skipped = fridays.skipOnce(monday, zone)!!
        assertEquals(day("2026-03-13"), skipped.skippedDay)
        assertEquals(at("2026-03-20T07:30-07:00[America/Los_Angeles]"), skipped.fire)
        // Pausing until Wednesday would have brought back the skipped Friday. It is refused, and
        // the earliest date left is after the next Friday that still rings.
        assertNull(skipped.pauseUntil(day("2026-03-11"), monday, zone))
        assertEquals(day("2026-03-21"), skipped.pauseDays(monday, zone).first)
        val paused = skipped.pauseUntil(day("2026-03-21"), monday, zone)!!
        assertEquals(at("2026-03-27T07:30-07:00[America/Los_Angeles]"), paused.fire)
    }

    @Test
    fun aPauseWithNothingLeftToHoldBackLeavesSkipAvailable() {
        // Paused until Wednesday, then edited to Fridays: Friday rings anyway, so the alarm
        // does not claim to be paused, and Friday can still be skipped.
        val paused = weekdays.pauseUntil(day("2026-03-11"), now, zone)!!
        val edited = manualTiming(paused, clock, fridays.days, monday, zone)
                .applyTo(paused.copy(days = fridays.days), false)
        assertEquals(fridays.fire, edited.fire)
        assertEquals(day("2026-03-13"), edited.unpausedDay(monday, zone))
        assertEquals(day("2026-03-11"), edited.pausedUntil)
        assertFalse(edited.pausedOn(monday, zone))
        assertNotNull(edited.skipOnce(monday, zone))
    }

    @Test
    fun anAdvanceIsCountedWhenShowingThePause() {
        // 00:05 with a 10-minute advance: Wednesday's repeat fires at 23:55 on Tuesday.
        val night =
            weekdays.copy(clock = "00:05", days = Pattern.EVERY_DAY.days, leadSeconds = 600)
        val paused = night.pauseUntil(day("2026-03-11"), now, zone)!!
        assertEquals(at("2026-03-10T23:55-07:00[America/Los_Angeles]"), paused.fire)
        // Monday noon: Tuesday's 00:05 is held back.
        assertTrue(paused.pausedOn(at("2026-03-09T12:00-07:00[America/Los_Angeles]"), zone))
        // Tuesday noon: Tuesday's has passed and nothing before Wednesday is left to hold back.
        assertFalse(paused.pausedOn(at("2026-03-10T12:00-07:00[America/Los_Angeles]"), zone))
        // At 23:50 Tuesday the next ring is Wednesday's, five minutes away: not shown as paused,
        // and Skip works.
        val late = at("2026-03-10T23:50-07:00[America/Los_Angeles]")
        assertFalse(paused.pausedOn(late, zone))
        assertNotNull(paused.skipOnce(late, zone))
    }

    @Test
    fun editsKeepAPauseThatHasNotEnded() {
        val paused = weekdays.pauseUntil(day("2026-03-11"), now, zone)!!
        // Same time and days: the pause and its date stay.
        val same = manualTiming(paused, clock, paused.days, now, zone)
        assertEquals(paused.fire, same.at)
        assertEquals(paused.pausedUntil, same.pausedUntil)
        // A new time keeps the pause.
        val later = manualTiming(paused, "08:00", paused.days, now, zone)
        assertEquals(at("2026-03-11T08:00-07:00[America/Los_Angeles]"), later.at)
        assertEquals(paused.pausedUntil, later.pausedUntil)
        // A one-time alarm has no pause.
        val once = manualTiming(paused, "08:00", 0, now, zone)
        assertEquals(0L, once.pausedUntil)
        assertEquals(at("2026-03-06T08:00-08:00[America/Los_Angeles]"), once.at)
        // A pause that already ended is dropped when the schedule changes.
        val afterwards = at("2026-03-12T09:00-07:00[America/Los_Angeles]")
        assertEquals(0L, manualTiming(paused, "08:00", paused.days, afterwards, zone).pausedUntil)
        // The saved row carries it.
        val row = later.applyTo(paused.copy(pausedUntil = 0), paused = false)
        assertEquals(paused.pausedUntil, row.pausedUntil)
    }

    @Test
    fun aCopyStartsWithoutThePause() {
        val paused = weekdays.pauseUntil(day("2026-03-11"), now, zone)!!
        val copy = paused.duplicate("copy", now, zone)!!
        assertEquals(0L, copy.pausedUntil)
        assertEquals(weekdays.fire, copy.fire)
    }

    // Still awake?

    private val stopped = now + 60_000L
    private val checked = weekdays.copy(awakeCheck = true, state = State.RINGING)

    @Test
    fun aStoppedAlarmAsksFiveMinutesLaterAndRingsAMinuteAfterThat() {
        val check = checked.awakeFollowUp(stopped)!!
        assertEquals(awakeIdFor("walk"), check.id)
        assertTrue(check.awakeRecheck && check.manual && check.active)
        assertEquals(stopped + 5 * 60_000L, check.fire)
        assertEquals(stopped + 6 * 60_000L, check.start)
        assertTrue(check.awakePromptDue)
        assertEquals(checked.task, check.task)
        assertEquals(checked.phrase, check.phrase)
        assertFalse(check.daily)
        assertEquals("", check.clock)
        // At the prompt, the same row waits for the ring instead of ringing.
        val waiting = check.afterAwakePrompt(check.fire)
        assertEquals(check.start, waiting.fire)
        assertEquals(State.DETECTED, waiting.state)
        assertFalse(waiting.awakePromptDue)
    }

    @Test
    fun aLatePromptStillGivesAFullMinute() {
        val check = checked.awakeFollowUp(stopped)!!
        val late = check.start + 30_000L
        assertEquals(late + AWAKE_WINDOW_MS, check.afterAwakePrompt(late).fire)
    }

    @Test
    fun noCheckWithoutTheSwitchForSharedOrTestAlarmsOrForACheckItself() {
        assertNull(weekdays.copy(state = State.RINGING).awakeFollowUp(stopped))
        assertNull(checked.copy(source = "work").awakeFollowUp(stopped))
        assertNull(checked.copy(source = "group:x").awakeFollowUp(stopped))
        assertNull(checked.copy(source = "check:x").awakeFollowUp(stopped))
        assertNull(checked.copy(id = TEST_ALARM_ID).awakeFollowUp(stopped))
        // Stopping the re-ring never schedules another check.
        val check = checked.awakeFollowUp(stopped)!!.copy(awakeCheck = true)
        assertNull(check.awakeFollowUp(stopped + 400_000L))
    }

    @Test
    fun aSecondStopReplacesThePendingCheckInsteadOfStacking() {
        val first = checked.awakeFollowUp(stopped)!!
        val second = checked.awakeFollowUp(stopped + 90_000L)!!
        assertEquals(first.id, second.id)
    }

    @Test
    fun aSnoozedReRingRingsWithoutAnotherPrompt() {
        val ringing = checked.awakeFollowUp(stopped)!!.let { it.afterAwakePrompt(it.fire) }
            .copy(state = State.RINGING)
        val snoozed = WakeOptions().defer(ringing, ringing.fire + 10_000L)!!
        assertFalse(snoozed.awakePromptDue)
    }

    @Test
    fun onlyAWaitingCheckCanBeWithdrawnWithImUp() {
        val check = checked.awakeFollowUp(stopped)!!
        assertTrue(check.awakeConfirmable)
        assertTrue(check.afterAwakePrompt(check.fire).awakeConfirmable)
        val ringing = check.afterAwakePrompt(check.fire).copy(state = State.RINGING)
        assertFalse(ringing.awakeConfirmable)
        // Snoozing a ringing check must not turn I'm up back on: its challenge stops it.
        val snoozed = WakeOptions().defer(ringing, ringing.fire + 10_000L)!!
        assertTrue(snoozed.active)
        assertFalse(snoozed.awakeConfirmable)
        assertFalse(weekdays.awakeConfirmable)
    }

    @Test
    fun aCheckThatRangStaysUnconfirmableAfterARestart() {
        val check = checked.awakeFollowUp(stopped)!!
        // A restart while it rings puts it back to wait for an exact re-ring, snoozes still 0.
        val rang = check.afterAwakePrompt(check.fire).ringing()
        assertTrue(rang.awakeRang)
        val recovered = rang.recoveredRing(rang.fire + 30_000L)
        assertTrue(recovered.active)
        assertEquals(0, recovered.snoozes)
        assertEquals(rang.fire + 30_000L + RING_RECOVERY_MS, recovered.fire)
        assertFalse(recovered.awakeConfirmable)
        assertFalse(recovered.awakePromptShowing(recovered.fire - 1_000L))
        // A check still waiting, or restored between its prompt and its ring, stays confirmable.
        assertTrue(check.awakeConfirmable)
        val prompted = check.afterAwakePrompt(check.fire)
        assertTrue(prompted.awakeConfirmable)
        assertTrue(prompted.awakePromptShowing(prompted.fire - 30_000L))
        // An ordinary alarm's switch is not a ring mark, and ringing does not turn it on.
        assertFalse(checked.awakeRang)
        assertFalse(weekdays.ringing().awakeCheck)
        assertTrue(checked.ringing().awakeCheck)
    }

    @Test
    fun aRungCheckRestoredAfterTheClockMovedBackRingsInsteadOfAskingAgain() {
        val check = checked.awakeFollowUp(stopped)!!
        assertTrue(check.awakePromptDue)
        val rang = check.afterAwakePrompt(check.fire).ringing()
        // The clock was set back ten minutes before the restart: the re-ring is before start.
        val recovered = rang.recoveredRing(rang.start - 10 * 60_000L)
        assertTrue(recovered.fire < recovered.start)
        assertFalse(recovered.awakePromptDue)
    }

    @Test
    fun aFailedFollowUpStillLetsTheStoppedAlarmGoQuiet() {
        val reported = mutableListOf<Exception>()
        var cleaned = false
        afterStop(
            followUp = { throw IllegalStateException("database full") },
            report = { reported += it },
        ) {
            cleaned = true
        }
        assertTrue(cleaned)
        assertEquals(listOf("database full"), reported.map { it.message })
        var order = ""
        afterStop({ order += "check," }, { order += "report," }) { order += "cleanup" }
        assertEquals("check,cleanup", order)
    }

    @Test
    fun notificationLinksNameTheCheckAndItsRound() {
        val check = checked.awakeFollowUp(stopped)!!
        assertEquals(check.id to check.detected, awakeTarget(awakeLink(check)))
        assertNull(awakeTarget(null))
        assertNull(awakeTarget("bridge://alarm/${check.id}/${check.detected}"))
        assertNull(awakeTarget("bridge://awake/walk/${check.detected}"))
        assertNull(awakeTarget("bridge://awake/${check.id}"))
        assertNull(awakeTarget("bridge://awake/${check.id}/x1"))
        assertNull(awakeTarget("bridge://awake/${check.id}/12?a=1"))
        // A later stop makes a new round, so an old notification's link no longer matches it.
        val later = checked.awakeFollowUp(stopped + 90_000L)!!
        assertNotEquals(awakeTarget(awakeLink(check)), awakeTarget(awakeLink(later)))
    }

    @Test
    fun aRestartDuringThePromptMinuteAsksAgain() {
        val waiting = checked.awakeFollowUp(stopped)!!.let { it.afterAwakePrompt(it.fire) }
        assertTrue(waiting.awakePromptShowing(waiting.fire - 30_000L))
        assertFalse(waiting.awakePromptShowing(waiting.fire + 1))
        // Before the prompt, the prompt itself is still to come.
        val pending = checked.awakeFollowUp(stopped)!!
        assertFalse(pending.awakePromptShowing(pending.fire - 30_000L))
        val snoozed =
            WakeOptions().defer(waiting.copy(state = State.RINGING), waiting.fire + 1_000L)!!
        assertFalse(snoozed.awakePromptShowing(snoozed.fire - 30_000L))
    }

    @Test
    fun spanishSaysALaUnaButALasOtherwise() {
        assertEquals("a la", spanishAt(1, is24 = true))
        assertEquals("a la", spanishAt(1, is24 = false))
        assertEquals("a la", spanishAt(13, is24 = false))
        assertEquals("a las", spanishAt(13, is24 = true))
        assertEquals("a las", spanishAt(0, is24 = false))
        assertEquals("a las", spanishAt(2, is24 = true))
        assertEquals("a las", spanishAt(12, is24 = false))
    }

    @Test
    fun aCheckIsNeitherEditableNorCopiedNorListedAsAnAlarm() {
        val check = checked.awakeFollowUp(stopped)!!.copy(state = State.ARMED)
        assertFalse(check.editableFor(null))
        assertFalse(check.duplicable)
        assertFalse(check.canExport())
        assertFalse(check.pausable)
        val home = homeSchedule(listOf(check, weekdays))
        assertEquals(weekdays.id, home.next?.id)
        assertTrue(home.later.none { it.awakeRecheck })
    }

    // Quick reminders

    private fun QuickTime.shown() = clock to day

    @Test
    fun quickTimesRoundUpToTheNextWholeMinute() {
        val base = at("2026-12-19T10:07:40-08:00[America/Los_Angeles]")
        assertEquals("10:23" to day("2026-12-19"), quickTime(15, base, zone).shown())
        assertEquals("10:38" to day("2026-12-19"), quickTime(30, base, zone).shown())
        assertEquals("11:08" to day("2026-12-19"), quickTime(60, base, zone).shown())
        assertEquals(base + 60 * 60_000L, quickTime(60, base, zone).notBefore)
        val exact = at("2026-12-19T10:07:00-08:00[America/Los_Angeles]")
        assertEquals("10:22" to day("2026-12-19"), quickTime(15, exact, zone).shown())
    }

    private fun quickAt(minutes: Int, start: Long): Long {
        val quick = quickTime(minutes, start, zone)
        return manualTiming(
                null,
                quick.clock,
                0,
                start,
                zone,
                scheduledDay = quick.day,
                notBefore = quick.floorFor(quick.clock, quick.day),
            )
            .at
    }

    @Test
    fun aQuickReminderAcrossTheRepeatedHourKeepsItsInstant() {
        // Clocks fall back at 02:00 PDT on 1 November 2026, so 01:00 to 01:59 happens twice.
        val tap = at("2026-11-01T01:10:40-07:00[America/Los_Angeles]")
        // +1 h is 01:10:40 PST. The first 01:11 (PDT) is only 20 seconds away.
        assertEquals(at("2026-11-01T01:11-08:00[America/Los_Angeles]"), quickAt(60, tap))
        // +15 min stays in the first 01:26 (PDT): the earlier time is the one asked for.
        assertEquals(at("2026-11-01T01:26-07:00[America/Los_Angeles]"), quickAt(15, tap))
        assertEquals(at("2026-11-01T01:41-07:00[America/Los_Angeles]"), quickAt(30, tap))
        // Without the quick instant the shown time keeps its ordinary meaning.
        val quick = quickTime(60, tap, zone)
        assertEquals(0L, quick.floorFor("01:12", quick.day))
        assertEquals(
            at("2026-11-01T01:11-07:00[America/Los_Angeles]"),
            manualTiming(null, quick.clock, 0, tap, zone, scheduledDay = quick.day).at,
        )
    }

    @Test
    fun renamingAQuickReminderKeepsTheRepeatedTimeItWasSavedFor() {
        val tap = at("2026-11-01T01:10:40-07:00[America/Los_Angeles]")
        val quick = quickTime(60, tap, zone)
        val target = quickAt(60, tap)
        assertEquals(at("2026-11-01T01:11-08:00[America/Los_Angeles]"), target)
        val saved =
            Alarm(
                "quick",
                "Quick reminder",
                target,
                Task.MATH,
                clock = quick.clock,
                scheduledDay = quick.day,
                state = State.ARMED,
            )
        // Reopened and renamed seconds later, before the first 01:11 (PDT) has passed.
        val later = tap + 5_000L
        val renamed = manualTiming(saved, saved.clock, 0, later, zone)
        assertEquals(target, renamed.at)
        // A new advance keeps the same occurrence too: one minute before 01:11 PST.
        assertEquals(target - 60_000L, manualTiming(saved, saved.clock, 0, later, zone, leadSeconds = 60).at)
        // An alarm saved for the first 01:11 keeps that one.
        val first = at("2026-11-01T01:11-07:00[America/Los_Angeles]")
        assertEquals(first, manualTiming(saved.copy(start = first, fire = first), saved.clock, 0, later, zone).at)
    }

    /** A +1 h quick reminder tapped at 01:10:40 PDT, saved for the second 01:11 (PST). */
    private val fallBackTap = at("2026-11-01T01:10:40-07:00[America/Los_Angeles]")
    private val secondEleven = at("2026-11-01T01:11-08:00[America/Los_Angeles]")
    private val firstEleven = at("2026-11-01T01:11-07:00[America/Los_Angeles]")
    private val fallBackSaved =
        Alarm(
            "quick",
            "Quick reminder",
            secondEleven,
            Task.MATH,
            clock = "01:11",
            scheduledDay = day("2026-11-01"),
            state = State.ARMED,
        )

    @Test
    fun aSwitchedOffQuickReminderKeepsItsRepeatedTimeWhenEditedOrSwitchedOn() {
        val off = fallBackSaved.switchedOff()
        val later = fallBackTap + 5_000L
        // Renamed while off, before the first 01:11 (PDT): still the second one.
        assertEquals(secondEleven, manualTiming(off, off.clock, 0, later, zone).at)
        // Switched back on before the first 01:11: the second one again.
        val on = off.resumed(later, zone)
        assertEquals(secondEleven, on.fire)
        assertEquals(State.DETECTED, on.state)
        // One saved for the first 01:11 keeps the first.
        val early = off.copy(start = firstEleven, fire = firstEleven)
        assertEquals(firstEleven, manualTiming(early, early.clock, 0, later, zone).at)
        assertEquals(firstEleven, early.resumed(later, zone).fire)
    }

    @Test
    fun aTimeZoneRefreshKeepsTheRepeatedTimeItWasSavedFor() {
        val later = fallBackTap + 5_000L
        assertEquals(secondEleven, fallBackSaved.refreshedLocally(later, zone).fire)
        val early = fallBackSaved.copy(start = firstEleven, fire = firstEleven)
        assertEquals(firstEleven, early.refreshedLocally(later, zone).fire)
        // In another zone the saved instant is not its date and clock there: resolved afresh.
        val denver = ZoneId.of("America/Denver")
        assertEquals(0L, fallBackSaved.savedTarget(denver))
        assertEquals(
            fallBackSaved.nextLocal(later, denver),
            fallBackSaved.refreshedLocally(later, denver).fire,
        )
    }

    @Test
    fun aPastOneOffResolvesAsBeforeInEveryPath() {
        // Hours after both 01:11s: a saved target in the past changes nothing.
        val after = at("2026-11-01T05:00-08:00[America/Los_Angeles]")
        val plain = fallBackSaved.nextLocal(after, zone)
        assertTrue(plain <= after)
        assertEquals(plain, manualTiming(fallBackSaved, "01:11", 0, after, zone).at)
        assertEquals(plain, manualTiming(fallBackSaved.switchedOff(), "01:11", 0, after, zone).at)
        assertEquals(plain, fallBackSaved.switchedOff().resumed(after, zone).fire)
        assertEquals(plain, fallBackSaved.refreshedLocally(after, zone).fire)
        // Between the two 01:11s the first has passed, so the second is next, as before.
        val between = at("2026-11-01T01:30-07:00[America/Los_Angeles]")
        val early = fallBackSaved.copy(start = firstEleven, fire = firstEleven)
        assertEquals(early.nextLocal(between, zone), early.refreshedLocally(between, zone).fire)
        assertEquals(early.nextLocal(between, zone), early.switchedOff().resumed(between, zone).fire)
        // An ordinary day has a single 01:11, saved target or not.
        val ordinary =
            fallBackSaved.copy(
                start = at("2026-12-19T01:11-08:00[America/Los_Angeles]"),
                scheduledDay = day("2026-12-19"),
            )
        val evening = at("2026-12-18T22:00-08:00[America/Los_Angeles]")
        assertEquals(ordinary.start, ordinary.refreshedLocally(evening, zone).fire)
        assertEquals(ordinary.start, ordinary.switchedOff().resumed(evening, zone).fire)
    }

    @Test
    fun quickRemindersOnOrdinaryAndSpringForwardDays() {
        val ordinary = at("2026-12-19T10:07:40-08:00[America/Los_Angeles]")
        assertEquals(at("2026-12-19T11:08-08:00[America/Los_Angeles]"), quickAt(60, ordinary))
        assertEquals(at("2026-12-19T10:23-08:00[America/Los_Angeles]"), quickAt(15, ordinary))
        // 01:50:30 PST + 15 min falls in the skipped hour: it rings at 03:06 PDT, 15.5 min later.
        val gap = at("2026-03-08T01:50:30-08:00[America/Los_Angeles]")
        assertEquals(at("2026-03-08T03:06-07:00[America/Los_Angeles]"), quickAt(15, gap))
        assertEquals(at("2026-03-08T03:51-07:00[America/Los_Angeles]"), quickAt(60, gap))
    }

    @Test
    fun aLateNightReminderKeepsItsDate() {
        val late = at("2026-12-19T23:50:10-08:00[America/Los_Angeles]")
        val quick = quickTime(15, late, zone)
        assertEquals("00:06" to day("2026-12-20"), quick.shown())
        val timing = manualTiming(null, quick.clock, 0, late, zone, scheduledDay = quick.day)
        assertEquals(at("2026-12-20T00:06-08:00[America/Los_Angeles]"), timing.at)
    }

    @Test
    fun savedQuickRemindersRingNoSoonerThanAskedAndWithinAMinute() {
        val instants =
            listOf(
                at("2026-12-19T10:07:40-08:00[America/Los_Angeles]"),
                // One hour across the spring-forward gap: 01:30 PST + 60 min = 03:30 PDT.
                at("2026-03-08T01:30:00-08:00[America/Los_Angeles]"),
                // Clocks fall back at 02:00 PDT: 01:50 PDT + 15 min is 01:05 PST, a time that
                // already passed once tonight. It must not resolve to the earlier, past 01:05.
                at("2026-11-01T01:50:00-07:00[America/Los_Angeles]"),
                at("2026-11-01T01:15:00-08:00[America/Los_Angeles]"),
                at("2026-11-01T00:40:00-07:00[America/Los_Angeles]"),
                at("2026-11-01T01:10:40-07:00[America/Los_Angeles]"),
                at("2026-11-01T00:59:50-07:00[America/Los_Angeles]"),
                at("2026-11-01T01:30:30-08:00[America/Los_Angeles]"),
            )
        for (start in instants) for (minutes in QUICK_MINUTES) {
            val at = quickAt(minutes, start)
            assertTrue("$minutes at $start", at >= start + minutes * 60_000L)
            assertTrue("$minutes at $start", at < start + (minutes + 1) * 60_000L)
        }
        assertEquals("+15 min", quickLabel(15))
        assertEquals("+1 h", quickLabel(60))
    }
}
