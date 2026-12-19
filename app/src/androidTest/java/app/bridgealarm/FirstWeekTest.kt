package app.bridgealarm

import android.animation.ValueAnimator
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

/**
 * First-week check-in, the Home mascot line and the memory sparkle. Seeds only fictitious
 * alarms on this disposable phone, through the same completion writer as the ringing screen.
 */
class FirstWeekTest : ToolFlow() {
    private val zone = ZoneId.systemDefault()
    private val lang
        get() = if (BridgeLanguage.spanish) "es" else "en"

    private fun shell(cmd: String) =
        ParcelFileDescriptor.AutoCloseInputStream(
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd),
            )
            .bufferedReader()
            .use { it.readText().trim() }

    private fun row(id: String) = engine.data.value.alarms.singleOrNull { it.id == id }

    /** Start each case without check-in history, as a new install would. */
    private fun freshFirstWeek() {
        val prefs = engine.prefs
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("firstWeek.") }.forEach(::remove) }
            .commit()
        ui.activityRule.scenario.recreate()
        readyHome()
        skipGuide()
    }

    private fun relaunch() {
        ui.activityRule.scenario.recreate()
        readyHome()
    }

    /** A real one-time alarm that rang and was stopped a moment ago. */
    private fun stopped(id: String, body: (Alarm) -> Unit) {
        val db = Store.open(ui.activity.createDeviceProtectedStorageContext())
        val dao = db.records()
        val clock = LocalTime.now().withSecond(0).withNano(0).toString()
        // Keep the seconds: the question must still show only hours and minutes.
        val now = System.currentTimeMillis() / 60_000L * 60_000L + 39_000L
        val original =
            Alarm(id, "Morning walk", now, Task.MEMORY, state = State.RINGING, clock = clock)
        try {
            check(row(id) == null)
            dao.put(original)
            engine.complete(id)
            waitFor { row(id)?.state == State.DONE }
            body(original)
        } finally {
            dao.get(id)?.let(dao::remove)
            engine.refresh()
            waitFor { row(id) == null }
            db.close()
        }
    }

    private fun question(alarm: Alarm): String {
        val time = ui.activity.time(alarm.fire / 60_000L * 60_000L)
        assertFalse("No seconds in $time", Regex("\\d:\\d\\d:\\d\\d").containsMatchIn(time))
        return tr(
            "Did your $time alarm ring the way you expected?",
            "¿Tu alarma de las $time sonó como esperabas?",
        )
    }

    /** Waits for a Home item, scrolling to it: at 200% text it can start below the fold. */
    private fun appear(text: String) {
        waitFor {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text)) }
                .isSuccess
        }
        ui.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }

    private fun gone(text: String) =
        waitFor { ui.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    /**
     * Earlier cases leave their own alarms behind (in the full emulator check, the synthetic
     * calendar's 1:15 AM "Focus" alarms). Any that would ring before [fire] are set aside the way a
     * person would: a personal alarm is switched off, a calendar one skipped. Returns them as they
     * were, for [restore].
     */
    private fun setAside(fire: Long, own: String, dao: Records): List<Alarm> {
        val others =
            engine.data.value.alarms.filter {
                it.id != own && it.active && !it.awakeRecheck && it.fire <= fire
            }
        for (other in others) {
            when {
                other.manual -> engine.enabled(other.id, false)
                other.shared -> dao.put(other.copy(state = State.SKIP))
                else -> engine.modify(other.id, skip = true)
            }
        }
        if (others.any { it.shared }) engine.refresh()
        waitFor { others.none { row(it.id)?.active == true } }
        return others
    }

    /** Puts the set-aside rows back as they were; the engine arms them again. */
    private fun restore(rows: List<Alarm>, dao: Records) {
        if (rows.isEmpty()) return
        rows.forEach {
            dao.put(if (it.state == State.ARMED) it.copy(state = State.DETECTED, armed = 0) else it)
        }
        engine.refresh()
        waitFor {
            rows.all { original ->
                row(original.id).let { it?.active == original.active && it.fire == original.fire }
            }
        }
    }

    @Test
    fun yesHidesTheCheckInForGoodAndSuggestsBubblesOnce() {
        freshFirstWeek()
        stopped("test-first-week-yes") { alarm ->
            val ask = question(alarm)
            reveal(hasText(ask))
            ui.onNode(hasText(ask) and isHeading()).assertIsDisplayed()
            ui.onNodeWithText("Yes, it worked").assertHeightIsAtLeast(48.dp)
            ui.onNodeWithText("Something went wrong").assertHeightIsAtLeast(48.dp)
            shot("check-in-en")
            tap("Yes, it worked")
            gone(ask)
            val tip = "Try bubbles"
            reveal(hasText(tip))
            shot("check-in-tip")
            assertTrue(engine.prefs.getBoolean("firstWeek.closed", false))
            relaunch()
            ui.onNodeWithText(ask).assertDoesNotExist()
            // The suggestion is still offered once, and opens the Bubbles tab.
            reveal(hasText(tip))
            tap(tip)
            ready("Bubble reminder")
            tab("Alarms")
            readyHome()
            ui.onNodeWithText(tip).assertDoesNotExist()
            ui.onNodeWithText(ask).assertDoesNotExist()
            relaunch()
            ui.onNodeWithText(tip).assertDoesNotExist()
            ui.onNodeWithText(ask).assertDoesNotExist()
        }
    }

    @Test
    fun somethingWentWrongOpensAlarmSetupAndOffersAnEmailOnReturn() {
        freshFirstWeek()
        stopped("test-first-week-problem") { alarm ->
            val ask = question(alarm)
            reveal(hasText(ask))
            tap("Something went wrong")
            ui.waitUntil(7000) {
                ui.onAllNodes(hasText("Alarm setup") and isHeading())
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            ui.onNodeWithContentDescription("Back to Alarms").performClick()
            readyHome()
            ui.onNodeWithText(ask).assertDoesNotExist()
            reveal(hasText("Email us"))
            ui.onNodeWithText("Nothing is attached automatically.", substring = true)
                .assertIsDisplayed()
            shot("check-in-report")
            // Dismissing the suggestion hides it after a relaunch too.
            ui.onNodeWithContentDescription("Not now").performClick()
            gone("Email us")
            relaunch()
            ui.onNodeWithText("Email us").assertDoesNotExist()
            ui.onNodeWithText(ask).assertDoesNotExist()
            assertFalse(engine.prefs.getBoolean("firstWeek.closed", true))
        }
    }

    /** Runs in English with the full class and again in Spanish at 200% on a 360 dp screen. */
    @Test
    fun mascotFollowsTheClockAndAlarmState() {
        freshFirstWeek()
        val id = "test-first-week-wake"
        val db = Store.open(ui.activity.createDeviceProtectedStorageContext())
        val dao = db.records()
        var aside = emptyList<Alarm>()
        try {
            // A real 7:00 AM alarm armed for its next morning.
            val seven = LocalTime.of(7, 0)
            var date = LocalDate.now(zone)
            if (!LocalTime.now(zone).isBefore(seven.minusMinutes(1))) date = date.plusDays(1)
            val fire = date.atTime(seven).atZone(zone).toInstant().toEpochMilli()
            dao.put(Alarm(id, "Morning walk", fire, Task.MATH, clock = "07:00", scheduledDay = date.toEpochDay()))
            engine.refresh()
            waitFor { row(id)?.state == State.ARMED }
            aside = setAside(fire, id, dao)
            val armed = checkNotNull(row(id)).fire
            // The card features this alarm, so the greeting must count down to it.
            assertEquals(id, homeSchedule(engine.data.value.alarms).next?.id)
            // 11:40 PM the night before, as the Home clock.
            ui.runOnUiThread { homeClockOverride = armed - (7 * 60 + 20) * 60_000L }
            val evening =
                tr("All set · 7 h 20 min until wake-up", "Todo listo · 7 h 20 min para despertar")
            appear(evening)
            // The card's own countdown, from the same alarm and clock, says the same.
            ui.onNodeWithText(tr("In 7 h 20 min", "En 7 h 20 min"), substring = true)
                .assertIsDisplayed()
            shot("mascot-evening-$lang")
            // In the afternoon, Home looks as it always did.
            val afternoon = LocalDate.now(zone).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
            ui.runOnUiThread { homeClockOverride = afternoon }
            gone(evening)

            // After a real alarm is cleared, the morning greeting and the check-in appear.
            stopped("test-first-week-morning") { alarm ->
                val nine = LocalDate.now(zone).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
                ui.runOnUiThread { homeClockOverride = nine }
                val morning = tr("Good morning — challenge cleared!", "¡Buenos días, reto superado!")
                appear(morning)
                shot("mascot-morning-$lang")
                val ask = question(alarm)
                appear(ask)
                shot("check-in-$lang")
            }
        } finally {
            ui.runOnUiThread { homeClockOverride = null }
            dao.get(id)?.let(dao::remove)
            engine.refresh()
            waitFor { row(id) == null }
            restore(aside, dao)
            db.close()
        }
    }

    private fun turn(index: Int): String {
        val label = "Card $index · "
        ui.onNodeWithContentDescription(label + "Face down").performScrollTo().performClick()
        val node = ui.onNodeWithContentDescription(label, substring = true).fetchSemanticsNode()
        val name = node.config[SemanticsProperties.ContentDescription].single().removePrefix(label)
        assertNotEquals("Face down", name)
        return name
    }

    private fun practiceMemory() {
        val before = engine.data.value.alarms.associate { it.id to it.fire }
        openTool("Challenge library")
        skipGuide()
        val control = hasContentDescription("Practice Memory")
        reveal(control)
        ui.onNode(control).performClick()
        ready("Exit practice")
        skipGuide()
        ready("Match the pairs")
        matchVisiblePairs(
            ::turn,
            { last ->
                ui.onNodeWithContentDescription("Card $last · Face down")
                    .performScrollTo()
                    .performClick()
            },
        ) { first, matched, count ->
            ui.mainClock.advanceTimeBy(1400)
            if (matched) ready("$count / 3")
            else ui.onNodeWithContentDescription("Card $first · Face down").assertIsEnabled()
        }
        // The sparkle never holds the board open for long, and never changes the result.
        ready("Challenge solved", timeout = 4000)
        ui.onNodeWithText("Exit practice").assertDoesNotExist()
        assertEquals(before, engine.data.value.alarms.associate { it.id to it.fire })
    }

    @Test
    fun memoryPracticeFinishesWithAndWithoutAnimations() {
        assertTrue(SPARKLE_MS <= 600)
        val before = shell("settings get global animator_duration_scale")
        fun restore() {
            if (before == "null") shell("settings delete global animator_duration_scale")
            else shell("settings put global animator_duration_scale " + before.toFloat())
        }
        try {
            shell("settings put global animator_duration_scale 1.0")
            waitFor { ValueAnimator.areAnimatorsEnabled() }
            practiceMemory()
            tab("Alarms")
            readyHome()
            shell("settings put global animator_duration_scale 0")
            waitFor { !ValueAnimator.areAnimatorsEnabled() }
            practiceMemory()
        } finally {
            // Re-enable through WindowManager before restoring an unset key.
            shell("settings put global animator_duration_scale 1.0")
            restore()
        }
    }
}
