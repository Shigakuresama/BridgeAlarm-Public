package app.bridgealarm

import android.app.AlarmManager
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.core.net.toUri
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Pause until a date, a quick +15 min reminder and the Still awake? switch. Fictitious data. */
class PauseAndQuickTest : ToolFlow() {
    private val awakeLabel = "Check I’m awake"

    private fun rows() = engine.data.value.alarms

    private fun personal(id: String, title: String, inMinutes: Long, daily: Boolean): Alarm {
        val clock = LocalTime.now().plusMinutes(inMinutes).withSecond(0).withNano(0).toString()
        val days = if (daily) 127 else 0
        return Alarm(
            id,
            title,
            manualTiming(null, clock, days, System.currentTimeMillis()).at,
            Task.MATH,
            daily = daily,
            days = days,
            clock = clock,
        )
    }

    /** Seed personal alarms, let the engine arm them, and always remove what the test made. */
    private fun seeded(vararg seeds: Alarm, made: Set<String> = emptySet(), action: () -> Unit) {
        val db = Store.open(ui.activity.createDeviceProtectedStorageContext())
        val ids = seeds.map { it.id }.toSet()
        val before = manager().nextAlarmClock?.triggerTime
        try {
            seeds.forEach { db.records().put(it) }
            engine.refresh()
            waitFor { ids.all { id -> rows().any { it.id == id && it.state == State.ARMED } } }
            action()
        } finally {
            val created =
                rows()
                    .filter { it.id in ids || it.title in made || it.awakeRecheck }
                    .map { it.id }
                    .toSet()
            created.forEach { engine.modify(it, true) }
            waitFor { rows().none { it.id in created } }
            db.close()
        }
        // Later classes share this device without clearing it. Leave no alarm armed with Android.
        assertEquals(before, manager().nextAlarmClock?.triggerTime)
    }

    private fun manager() = ui.activity.getSystemService(AlarmManager::class.java)

    /**
     * Puts [row] in the ringing state. A real ring arrives through Android, which has already
     * delivered the armed registration and the engine cancels it, so release it here too.
     */
    private fun ring(row: Alarm) {
        manager().cancel(engine.operation(row))
        put(row.copy(state = State.RINGING))
    }

    /** A listed alarm has an Edit icon. The featured next alarm has an Edit button instead. */
    private fun openEditor(title: String) {
        val icon = hasContentDescription("Edit $title")
        ui.waitForIdle()
        val listed =
            ui.onAllNodes(icon).fetchSemanticsNodes().isNotEmpty() ||
                runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(icon) }
                    .isSuccess
        if (listed) {
            reveal(icon)
            ui.onNode(icon).performClick()
        }
        else {
            reveal(hasText("Edit"))
            tap("Edit")
        }
    }

    private fun save() {
        val action = hasText("Save") and isEnabled()
        waitFor { ui.onAllNodes(action).fetchSemanticsNodes().size == 1 }
        ui.onNode(action).performClick()
    }

    @Test
    fun pauseShowsTheDateAndResumeRestoresTheNextAlarm() {
        skipGuide()
        val first = personal("test-pause-first", "Morning train", 30, daily = false)
        val water = personal("test-pause-water", "Bring the water", 150, daily = true)
        seeded(first, water) {
            val armed = rows().single { it.id == water.id }
            val row = hasText("Bring the water", substring = true) and hasClickAction()
            reveal(row)
            ui.onNode(row).performClick()
            reveal(hasText("Pause until…"))
            tap("Pause until…")
            // Android's date picker opens a week ahead. Accept that date.
            onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
            val day = LocalDate.now().plusDays(DEFAULT_PAUSE_DAYS).toEpochDay()
            waitFor {
                rows().singleOrNull { it.id == water.id }?.let {
                    it.pausedUntil == day && it.state == State.ARMED
                } == true
            }
            val paused = rows().single { it.id == water.id }
            assertEquals(day, paused.fire.localDay())
            assertEquals(armed.clock, paused.clock)
            reveal(hasText("Paused until " + pauseDateLabel(day)))
            ui.onNodeWithText("Skip next alarm").assertDoesNotExist()
            reveal(hasText("Change pause date"))
            shot("pause-until")
            reveal(hasText("Resume now"))
            tap("Resume now")
            waitFor {
                rows().singleOrNull { it.id == water.id }?.let {
                    it.pausedUntil == 0L && it.state == State.ARMED
                } == true
            }
            assertEquals(armed.fire, rows().single { it.id == water.id }.fire)
            ui.waitForIdle()
            ui.onNodeWithText("Paused until", substring = true).assertDoesNotExist()
            reveal(hasText("Pause until…"))
        }
    }

    @Test
    fun quickFifteenMinutesCreatesAOneTimeAlarm() {
        skipGuide()
        val title = "Move the laundry"
        seeded(made = setOf(title)) {
            ui.onNodeWithContentDescription("Add alarm").performClick()
            ready("Manual alarm")
            reveal(hasText("+15 min"))
            shot("quick-reminders")
            val before = System.currentTimeMillis()
            tap("+15 min")
            val after = System.currentTimeMillis()
            fill("Label", title)
            save()
            waitFor { rows().singleOrNull { it.title == title }?.state == State.ARMED }
            val saved = rows().single { it.title == title }
            fun expected(now: Long): Long {
                val quick = quickTime(15, now)
                return manualTiming(null, quick.clock, 0, now, scheduledDay = quick.day).at
            }
            assertFalse(saved.daily)
            assertEquals(0, saved.days)
            assertTrue("${saved.fire} < ${expected(before)}", saved.fire >= expected(before))
            assertTrue("${saved.fire} > ${expected(after)}", saved.fire <= expected(after))
            assertTrue(saved.fire >= before + 15 * 60_000L)
            reveal(hasText(title, substring = true))
        }
    }

    @Test
    fun stillAwakeSwitchPersistsAndImUpCancelsTheCheck() {
        skipGuide()
        val title = "Stretch break"
        seeded(made = setOf(title)) {
            ui.onNodeWithContentDescription("Add alarm").performClick()
            ready("Manual alarm")
            fill("Label", title)
            // Daily, so the alarm stays editable after it is stopped below.
            choose("Daily")
            reveal(hasText(awakeLabel))
            ui.onNode(hasText(awakeLabel) and isToggleable()).assertIsOff().performClick()
            ui.onNode(hasText(awakeLabel) and isToggleable()).assertIsOn()
            shot("awake-switch")
            save()
            waitFor { rows().singleOrNull { it.title == title }?.awakeCheck == true }
            val saved = rows().single { it.title == title }
            // Reopening the alarm shows the switch still on.
            openEditor(title)
            ready("Manual alarm")
            reveal(hasText(awakeLabel))
            ui.onNode(hasText(awakeLabel) and isToggleable()).assertIsOn()
            tap("Cancel")
            // Back on Alarms. Home keeps its scroll, so its header may be above the fold.
            waitFor {
                ui.onAllNodesWithText("Manual alarm").fetchSemanticsNodes().isEmpty() &&
                    ui.onAllNodes(hasText("Alarms") and isSelected()).fetchSemanticsNodes().isNotEmpty()
            }
            // Stop it as the ringing screen would: one check is waiting, quietly, 5 minutes later.
            ring(rows().single { it.id == saved.id })
            val stopped = System.currentTimeMillis()
            engine.complete(saved.id)
            val checkId = awakeIdFor(saved.id)
            waitFor { rows().singleOrNull { it.id == checkId }?.state == State.ARMED }
            val check = rows().single { it.id == checkId }
            assertTrue(check.fire - stopped in (AWAKE_DELAY_MS - 5_000)..(AWAKE_DELAY_MS + 5_000))
            assertEquals(AWAKE_WINDOW_MS, check.start - check.fire)
            assertEquals(1, rows().count { it.awakeRecheck })
            reveal(hasText("Still awake?"))
            shot("awake-check")
            reveal(hasText("I’m up"))
            tap("I’m up")
            waitFor { rows().none { it.awakeRecheck } }
            assertTrue(rows().single { it.id == saved.id }.awakeCheck)
        }
    }

    private fun put(row: Alarm) {
        val db = Store.open(ui.activity.createDeviceProtectedStorageContext())
        try {
            db.records().put(row)
        } finally {
            db.close()
        }
    }

    /** Confirms on the engine's writer and waits until it has been handled. */
    private fun confirm(id: String, round: Long) {
        val handled = CountDownLatch(1)
        engine.confirmAwake(id, round) { handled.countDown() }
        assertTrue(handled.await(10, TimeUnit.SECONDS))
    }

    private fun stop(alarm: Alarm): Alarm {
        ring(rows().single { it.id == alarm.id })
        val before = rows().singleOrNull { it.id == awakeIdFor(alarm.id) }?.detected
        engine.complete(alarm.id)
        waitFor {
            rows().singleOrNull { it.id == awakeIdFor(alarm.id) }
                ?.let { it.state == State.ARMED && it.detected != before } == true
        }
        return rows().single { it.id == awakeIdFor(alarm.id) }
    }

    @Test
    fun onlyThisAppsCurrentPromptOrAWaitingCheckCanBeConfirmed() {
        skipGuide()
        val parent =
            personal("test-awake-parent", "Water the plants", 120, daily = true)
                .copy(awakeCheck = true)
        seeded(parent) {
            val first = stop(parent)
            // The notification's targets cannot be reached by other apps.
            val pm = ui.activity.packageManager
            val c = ui.activity
            val trampoline = ComponentName(c, AwakeConfirmActivity::class.java)
            assertFalse(pm.getActivityInfo(trampoline, 0).exported)
            assertFalse(pm.getReceiverInfo(ComponentName(c, AwakeReceiver::class.java), 0).exported)
            // The exported main screen no longer confirms anything, whatever it is sent.
            c.startActivity(
                Intent(c, MainActivity::class.java)
                    .setAction("app.bridgealarm.AWAKE_CONFIRM")
                    .putExtra("awakeId", first.id)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            c.startActivity(
                Intent(c, MainActivity::class.java)
                    .setAction(AwakeNotice.OPEN)
                    .setData(awakeLink(first).toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            readyHome()
            confirm(first.id, first.detected - 1)
            assertEquals(first, rows().single { it.id == first.id })
            // Stopping again replaces the check. The earlier prompt's link no longer withdraws it.
            Thread.sleep(5)
            val second = stop(parent)
            assertEquals(1, rows().count { it.awakeRecheck })
            confirm(second.id, first.detected)
            assertEquals(second.id, rows().single { it.awakeRecheck }.id)
            // Tapping the current prompt confirms it and opens Alarms.
            c.startActivity(
                Intent(c, AwakeConfirmActivity::class.java).setData(awakeLink(second).toUri()),
            )
            waitFor { rows().none { it.awakeRecheck } }
            readyHome()
            val third = stop(parent)
            // A check that has rung and was snoozed keeps its challenge: no I'm up.
            put(third.copy(state = State.DETECTED, snoozes = 1, armed = 0))
            engine.refresh()
            waitFor {
                rows().single { it.awakeRecheck }.let { it.snoozes == 1 && it.state == State.ARMED }
            }
            val snoozed = rows().single { it.awakeRecheck }
            confirm(snoozed.id, snoozed.detected)
            assertTrue(rows().any { it.id == snoozed.id })
            reveal(hasText("Still awake?"))
            ui.waitForIdle()
            assertTrue(ui.onAllNodes(hasText("I’m up")).fetchSemanticsNodes().isEmpty())
            // A waiting check is withdrawn when its alarm is switched off.
            put(snoozed.copy(snoozes = 0, state = State.DETECTED, armed = 0))
            engine.refresh()
            waitFor {
                rows().single { it.awakeRecheck }.let { it.snoozes == 0 && it.state == State.ARMED }
            }
            engine.enabled(parent.id, false)
            waitFor { rows().none { it.awakeRecheck } }
            assertEquals(State.PAUSED, rows().single { it.id == parent.id }.state)
        }
    }
}
