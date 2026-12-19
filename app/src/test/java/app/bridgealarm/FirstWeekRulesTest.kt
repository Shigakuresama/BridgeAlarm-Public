package app.bridgealarm

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class FirstWeekRulesTest {
    private val zone = ZoneId.of("America/Mexico_City")
    private val hour = 3_600_000L
    private val day = 24 * hour

    private fun at(d: Int, h: Int, m: Int = 0) =
        LocalDateTime.of(2026, 3, d, h, m).atZone(zone).toInstant().toEpochMilli()

    private fun stop(n: Int, stoppedAt: Long = at(10, 7, 2)) =
        AlarmStop("walk-$n", stoppedAt - 2 * 60_000L, stoppedAt, ordinal = n)

    // Check-in eligibility

    @Test
    fun aFreshRealStopAsksOnceAndCountsTowardTheLimit() {
        val first = stop(1)
        val now = first.at + hour
        assertEquals(first, CheckIn().ask(first, now, ringing = false))
        val shown = CheckIn().shown(first, now)
        assertEquals(now, shown.since)
        assertEquals(setOf(first.key), shown.asked)
        // Reopening the app shows the same card again without counting it twice.
        assertEquals(shown, shown.shown(first, now + hour))
        assertEquals(first, shown.ask(first, now + hour, ringing = false))
    }

    @Test
    fun nothingWithoutAStopWhileRingingOrForAnOldStop() {
        val first = stop(1)
        assertNull(CheckIn().ask(null, first.at, ringing = false))
        assertNull(CheckIn().ask(first, first.at + hour, ringing = true))
        assertNull(CheckIn().ask(first, first.at + CHECK_IN_FRESH_MS + 1, ringing = false))
    }

    @Test
    fun atMostThreeAlarmsAreAsked() {
        var state = CheckIn()
        for (n in 1..3) {
            val s = stop(n, at(10 + n, 7))
            assertEquals(s, state.ask(s, s.at + 1, false))
            state = state.shown(s, s.at + 1).dismissed(s)
        }
        val fourth = stop(4, at(14, 7))
        assertNull(state.ask(fourth, fourth.at + 1, false))
    }

    @Test
    fun theLimitCountsStopsEvenWhenHomeWasNeverOpened() {
        val prefs = MemoryPrefs()
        // Four real alarms stopped before Home is opened: the fourth is past the limit.
        val stops = (1..4).map { FirstWeek.recordStop(prefs, stop(0, at(10 + it, 7))) }
        assertEquals(listOf(1, 2, 3, 4), stops.map { it.ordinal })
        val week = FirstWeek(prefs)
        assertEquals(stops.last(), week.lastStop())
        assertNull(week.checkIn.ask(week.lastStop(), stops.last().at + 1, false))
    }

    @Test
    fun reopeningAnEligibleCardTakesNoSlotAndKeepsTheWeek() {
        val first = stop(1, at(10, 7))
        val shown = CheckIn().shown(first, first.at + 1)
        val again = shown.shown(first, first.at + day)
        assertEquals(shown, again)
        assertEquals(first.at + 1, again.since)
        // The third real stop is still asked about.
        val third = stop(3, at(12, 7))
        assertEquals(third, again.ask(third, third.at + 1, false))
    }

    @Test
    fun onlyTheFirstWeekCounts() {
        val first = stop(1, at(10, 7))
        val state = CheckIn().shown(first, first.at).dismissed(first)
        val sixDays = stop(2, at(16, 7))
        assertEquals(sixDays, state.ask(sixDays, sixDays.at + 1, false))
        val eightDays = stop(3, at(18, 7))
        assertNull(state.ask(eightDays, eightDays.at + 1, false))
    }

    @Test
    fun yesEndsCheckInsAndOffersBubblesOnce() {
        val first = stop(1)
        val yes = CheckIn().shown(first, first.at).worked(first)
        assertTrue(yes.closed)
        assertNull(yes.ask(first, first.at + 1, false))
        val later = stop(2, at(11, 7))
        assertNull(yes.ask(later, later.at + 1, false))
        assertEquals(FollowUp.BUBBLES, yes.followUp(ringing = false))
        assertEquals(FollowUp.NONE, yes.followUp(ringing = true))
        assertEquals(FollowUp.NONE, yes.followUpDone().followUp(false))
    }

    @Test
    fun somethingWrongOffersAReportAndAsksAgainNextAlarm() {
        val first = stop(1)
        val wrong = CheckIn().shown(first, first.at).wentWrong(first)
        assertFalse(wrong.closed)
        assertNull(wrong.ask(first, first.at + 1, false))
        assertEquals(FollowUp.REPORT, wrong.followUp(false))
        val later = stop(2, at(11, 7))
        assertEquals(later, wrong.ask(later, later.at + 1, false))
    }

    @Test
    fun dismissingHidesOnlyThatAlarm() {
        val first = stop(1)
        val dismissed = CheckIn().shown(first, first.at).dismissed(first)
        assertNull(dismissed.ask(first, first.at + 1, false))
        assertEquals(FollowUp.NONE, dismissed.followUp(false))
        // A daily alarm keeps its id: the next morning is a new stop.
        val tomorrow = AlarmStop(first.id, first.fire + day, first.at + day, ordinal = 2)
        assertEquals(tomorrow, dismissed.ask(tomorrow, tomorrow.at + 1, false))
    }

    @Test
    fun stateAndLastStopSurviveARestart() {
        val prefs = MemoryPrefs()
        val first = stop(1)
        assertEquals(first, FirstWeek.recordStop(prefs, first.copy(ordinal = 0)))
        val week = FirstWeek(prefs)
        assertEquals(first, week.lastStop())
        week.update { it.shown(first, first.at).worked(first) }
        val reopened = FirstWeek(prefs)
        assertEquals(week.checkIn, reopened.checkIn)
        assertTrue(reopened.checkIn.closed)
        assertEquals(FollowUp.BUBBLES, reopened.checkIn.followUp)
        assertNull(reopened.checkIn.ask(reopened.lastStop(), first.at + 1, false))
    }

    @Test
    fun aDamagedStopIsIgnored() {
        assertNull(AlarmStop.decode(null))
        assertNull(AlarmStop.decode("walk"))
        assertNull(AlarmStop.decode("walk\nlater\n1"))
        assertNull(AlarmStop.decode("\n1\n2\n1"))
        assertNull(AlarmStop.decode("walk\n1\n2\nfirst"))
        val s = stop(1)
        assertEquals(s, AlarmStop.decode(s.encode()))
    }

    // Mascot selection

    private fun armed(fire: Long, id: String = "walk") =
        Alarm(id, "Morning walk", fire, Task.MATH, state = State.ARMED, clock = "07:00")

    @Test
    fun eveningWithAMorningAlarmShowsTheCapybara() {
        val fire = at(11, 7)
        val next = armed(fire)
        val now = at(10, 23, 40)
        val mascot = mascotFor(listOf(next), next, now, zone)
        assertEquals(Mascot(MascotMood.EVENING, fire, now), mascot)
        assertEquals(Artwork.NAP, mascot!!.mood.art)
        assertEquals("All set · 7 h 20 min until wake-up", mascot.text)
        // Still evening after midnight, and from 6 PM on.
        assertNotNull(mascotFor(listOf(next), next, at(11, 1), zone))
        assertNotNull(mascotFor(listOf(next), next, at(10, 18), zone))
    }

    @Test
    fun noCapybaraOutsideTheEveningOrWithoutAnArmedWakeUp() {
        val next = armed(at(11, 7))
        assertNull(mascotFor(listOf(next), next, at(10, 17, 59), zone))
        assertNull(mascotFor(listOf(next), next, at(10, 13), zone))
        assertNull(mascotFor(emptyList(), null, at(10, 22), zone))
        val paused = next.copy(state = State.PAUSED)
        assertNull(mascotFor(listOf(paused), paused, at(10, 22), zone))
        val test = armed(at(11, 7), TEST_ALARM_ID)
        assertNull(mascotFor(listOf(test), test, at(10, 22), zone))
        // An evening alarm is not a wake-up, and neither is one two days away.
        val late = armed(at(10, 22, 30))
        assertNull(mascotFor(listOf(late), late, at(10, 20), zone))
        val far = armed(at(12, 7))
        assertNull(mascotFor(listOf(far), far, at(10, 20), zone))
        val ringing = next.copy(id = "other", state = State.RINGING)
        assertNull(mascotFor(listOf(next, ringing), next, at(10, 22), zone))
    }

    @Test
    fun morningAfterAClearedAlarmShowsTheRedPanda() {
        val done =
            Alarm(
                "walk",
                "Morning walk",
                at(10, 7),
                Task.MEMORY,
                state = State.DONE,
                completedAt = at(10, 7, 3),
            )
        val mascot = mascotFor(listOf(done), null, at(10, 8), zone)
        assertEquals(Mascot(MascotMood.MORNING), mascot)
        assertEquals(Artwork.LOCK, mascot!!.mood.art)
        assertEquals("Good morning — challenge cleared!", mascot.text)
        assertNotNull(mascotFor(listOf(done), null, at(10, 11, 59), zone))
        assertNull(mascotFor(listOf(done), null, at(10, 12), zone))
        // Yesterday's alarm, or none at all, earns nothing.
        assertNull(mascotFor(listOf(done), null, at(11, 8), zone))
        assertNull(mascotFor(emptyList(), null, at(10, 8), zone))
        val test = done.copy(id = TEST_ALARM_ID)
        assertNull(mascotFor(listOf(test), null, at(10, 8), zone))
    }

    /** The greeting and the hero's "In X" line come from the same alarm, clock and formatter. */
    @Test
    fun theGreetingCountdownMatchesTheCardCountdown() {
        val fire = at(11, 7)
        val next = armed(fire)
        for (now in listOf(at(10, 18), at(10, 23, 40), at(11, 0, 1) + 30_000L, at(11, 3, 59))) {
            val mascot = checkNotNull(mascotFor(listOf(next), next, now, zone))
            val card = remainingText(next.fire, now)
            assertTrue(card.startsWith("In "))
            val span = card.removePrefix("In ")
            assertEquals("All set · $span until wake-up", mascot.text)
        }
        // Under a minute the card says "Under 1 min" and the greeting steps aside.
        assertNull(mascotFor(listOf(next), next, fire - 30_000L, zone))
    }

    @Test
    fun spanishLines() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("es"))
            assertEquals(
                "Todo listo · 7 h 20 min para despertar",
                Mascot(MascotMood.EVENING, at(11, 7), at(10, 23, 40)).text,
            )
            assertEquals("En 7 h 20 min", remainingText(at(11, 7), at(10, 23, 40)))
            assertEquals("¡Buenos días, reto superado!", Mascot(MascotMood.MORNING).text)
        } finally {
            Locale.setDefault(saved)
        }
    }
}
