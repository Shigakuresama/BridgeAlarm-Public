package app.bridgealarm

import android.app.NotificationManager
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Real controls on disposable English phones. No changes to the user's Android settings. */
open class ToolFlow : PhoneFlow() {
    @org.junit.Before
    fun openHomeIfFresh() {
        if (
            !engine.prefs.getBoolean(SETUP_DONE, false) &&
                engine.data.value.openingPage() == OpeningPage.WELCOME
        ) {
            ready("Skip for now")
            choose("Skip for now")
        }
        readyHome()
    }

    fun reveal(matcher: SemanticsMatcher) {
        ui.waitForIdle()
        if (ui.onAllNodes(matcher).fetchSemanticsNodes().isEmpty())
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        ui.onNode(matcher).performScrollTo()
        if (shown(matcher)) return
        // A lazy list composes the item after the last visible one before it places it. That
        // node already matches but sits off screen, and scrolling "to" it does not move the
        // list, so a tap would land elsewhere. Bring each item to the top until one shows it.
        val list = ui.onNode(hasScrollToIndexAction())
        val items = list.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.CollectionInfo) { null }
        for (index in 0 until (items?.rowCount ?: 0)) {
            list.performScrollToIndex(index)
            if (ui.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()) continue
            ui.onNode(matcher).performScrollTo()
            if (shown(matcher)) return
        }
        ui.onNode(matcher).assertIsDisplayed()
    }

    private fun shown(matcher: SemanticsMatcher) =
        runCatching { ui.onNode(matcher).assertIsDisplayed() }.isSuccess

    /** Every former Tools page now has one home: Settings, or the Bubbles tab. */
    fun openTool(name: String) {
        if (name == "Bubble reminder") {
            tab("Bubbles")
            ready("Bubble reminder")
            ui.waitForIdle()
            return
        }
        tab("Settings")
        ready("Alarm setup")
        reveal(hasText(name))
        tap(name)
        ui.waitUntil(7000) {
            ui.onAllNodesWithContentDescription("Back to settings")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        ui.waitForIdle()
    }

    fun skipGuide() {
        if (ui.onAllNodesWithText("Skip").fetchSemanticsNodes().isNotEmpty()) choose("Skip")
    }
}

/** Run in the separate profile that explicitly granted display access. */
class AlarmDisplayConsentTest : ToolFlow() {
    @Test
    fun scheduledTestWarnsBeforeAskingToLockAndCanStillBeCancelled() {
        assertTrue(ui.activity.exact())
        assertFalse(ui.activity.full())
        assertTrue(engine.data.value.alarms.none { it.soundTest })
        openTool("Alarm setup")
        skipGuide()
        reveal(hasText("Test in 2 minutes"))
        try {
            tap("Test in 2 minutes")
            waitFor { engine.data.value.alarms.any { it.soundTest && it.state == State.ARMED } }
            val alarm = engine.data.value.alarms.single { it.soundTest }
            reveal(hasText("Cancel test"))
            ui.onNodeWithText("Lock your screen").assertDoesNotExist()
            reveal(hasText("Test scheduled"))
            ui.onNodeWithText(ui.activity.time(alarm.fire), substring = true).assertExists()
            reveal(hasText("Check screen access"))
            shot("test-screen-access")
            assertEquals(alarm.fire, engine.data.value.alarms.single { it.soundTest }.fire)
            reveal(hasText("Cancel test"))
            tap("Cancel test")
            waitFor { engine.data.value.alarms.none { it.soundTest } }
        } finally {
            engine.cancelSoundTest()
            waitFor { engine.data.value.alarms.none { it.soundTest } }
        }
    }

    @Test
    fun losingFullScreenAccessDoesNotPreventTurningOffInterruptions() {
        val label = "Open over other apps"
        val prefs = engine.prefs
        assertTrue(AlarmDisplay.granted(ui.activity))
        assertFalse(ui.activity.full())
        prefs.edit().putBoolean(AlarmDisplay.PREFERENCE, true).commit()
        try {
            openTool("Alarm setup")
            skipGuide()
            reveal(hasText("Allow full-screen alarms"))
            reveal(hasText(label))
            ui.onNodeWithText(label).assertIsOn().performClick()
            waitFor { !prefs.getBoolean(AlarmDisplay.PREFERENCE, false) }
            // Opening over apps needs no lock-screen access, so the choice stays available.
            ui.onNodeWithText(label).assertIsOff()
            ui.onNodeWithText("Allow full-screen alarms").assertExists()
        } finally {
            prefs.edit().remove(AlarmDisplay.PREFERENCE).commit()
        }
    }

    @Test
    fun grantedAccessStaysOffUntilTurnedOnAndCanBeTurnedOff() {
        val label = "Open over other apps"
        val prefs = engine.prefs
        prefs.edit().remove(AlarmDisplay.PREFERENCE).commit()
        assertTrue(AlarmDisplay.granted(ui.activity))
        // Android access granted for another reason, such as bubbles, never turns it on.
        assertFalse(AlarmDisplay.enabled(ui.activity))
        try {
            openTool("Alarm setup")
            skipGuide()
            reveal(hasText(label))
            awaitMainWindow(ui.activity)
            ui.onNodeWithText(label).assertIsOff()
            // With access already granted, turning it on needs no extra dialog.
            ui.onNodeWithText(label).performClick()
            waitFor { AlarmDisplay.enabled(ui.activity) }
            ui.onNodeWithText("Open settings").assertDoesNotExist()
            ui.onNodeWithText(label).assertIsOn()
            shot("alarm-interrupt-consent")
            ui.onNodeWithText(label).performClick()
            waitFor { !AlarmDisplay.enabled(ui.activity) }
            ui.onNodeWithText(label).assertIsOff()
            // An explicit choice survives recreation and is never reset by Android access.
            ui.activityRule.scenario.recreate()
            reveal(hasText(label))
            ui.onNodeWithText(label).assertIsOff()
            assertFalse(prefs.getBoolean(AlarmDisplay.PREFERENCE, true))
        } finally {
            prefs.edit().remove(AlarmDisplay.PREFERENCE).commit()
        }
    }
}

class StudioTest : ToolFlow() {
    @Test
    fun firstGuideCanBeSkippedCompletedAndReplayed() {
        engine.prefs.edit().remove("guide.v1.BUBBLES").apply()
        openTool("Bubble reminder")
        ready("Quick guide  ·  1 / 3")
        tap("Next")
        ready("Quick guide  ·  2 / 3")
        shot("tool-tip")
        tap("Skip")
        ui.onNodeWithText("Skip").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        ready("Bubble reminder")
        ui.onNodeWithText("Skip").assertDoesNotExist()
        tab("Settings")
        ready("Alarm setup")
        skipGuide()
        shot("toolbox")
        reveal(hasText("Tutorials"))
        tap("Tutorials")
        val replay = hasContentDescription("Replay Bubble reminder")
        ready("Replay a guide, then try the feature.")
        reveal(replay)
        ui.onNode(replay).performClick()
        ready("Quick guide  ·  1 / 3")
        choose("Next")
        choose("Next")
        ready("Got it")
        shot("tool-replay")
        choose("Got it")
        ui.onNodeWithText("Got it").assertDoesNotExist()
        ui.onNode(replay).performScrollTo().performClick()
        ready("Quick guide  ·  1 / 3")
        choose("Open Bubble reminder")
        ready("Bubble reminder")
        ui.onNodeWithText("Skip").assertDoesNotExist()
    }

    @Test
    fun eachCalendarsTutorialOpensTheViewItTeaches() {
        openHomeIfFresh()
        // Leave Calendars on another view first, then replay each of its three guides.
        tab("Calendars")
        ready("By event")
        choose("By event")
        ui.onNodeWithText("By event").assertIsSelected()
        for ((lesson, view) in
            listOf("Calendars" to "Categories", "Agenda" to "Agenda", "Alarms by event" to "By event")) {
            openTool("Tutorials")
            val replay = hasContentDescription("Replay $lesson")
            reveal(replay)
            ui.onNode(replay).performClick()
            choose("Open $lesson")
            ready(view)
            ui.onNode(hasText(view) and isSelectable()).assertIsSelected()
        }
        shot("tutorial-calendars")
    }

    @Test
    fun searchForAChallengeAndStartSilentPractice() {
        engine.prefs.edit().remove(Task.MEMORY.lesson().key).apply()
        openTool("Tutorials")
        val before = engine.data.value.alarms.map { it.id }
        fill("Search tutorials", "memory")
        val replay = hasContentDescription("Replay Memory")
        reveal(replay)
        ui.onNode(replay).performClick()
        choose("Next")
        ready("Got it")
        shot("tutorial-search")
        choose("Open Memory")
        ready("Match the pairs")
        ui.onNodeWithText("Skip").assertDoesNotExist()
        choose("Exit practice")
        ready("Search tutorials")
        assertEquals(before, engine.data.value.alarms.map { it.id })
    }

    @Test
    fun deviceDefaultSpanishOverrideAndReturn() {
        assertEquals("", AppLocale.selected(ui.activity))
        readyHome()
        tab("Settings")
        ready("Alarm setup")
        reveal(hasText("Español"))
        tap("Español")
        ready("Idioma")
        assertEquals("es", AppLocale.selected(ui.activity))
        tab("Alarmas")
        readyHome()
        ui.onNodeWithContentDescription("Asistente de alarmas").assertIsDisplayed()
        ui.onNodeWithContentDescription("Practicar retos").assertIsDisplayed()
        shot("spanish-alarmoment")
        tab("Ajustes")
        ready("Al sonar y retos")
        ui.activityRule.scenario.recreate()
        ready("Al sonar y retos")
        shot("spanish-utilities")
        reveal(hasText("Dispositivo"))
        tap("Dispositivo")
        ready("Language")
        assertEquals("", AppLocale.selected(ui.activity))
        tab("Alarms")
        readyHome()
    }

    @Test
    fun setupOpensSystemSoundControlsAndPreservesMode() {
        val screen = ui.activity
        val manager = screen.getSystemService(NotificationManager::class.java)
        val before = manager.currentInterruptionFilter
        openTool("Alarm setup")
        ready("Do Not Disturb")
        skipGuide()
        reveal(hasText("Open Do Not Disturb"))
        shot("do-not-disturb")
        tap("Open Do Not Disturb")
        val i = InstrumentationRegistry.getInstrumentation()
        app.bridgealarm.waitFor {
            i.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"
        }
        i.uiAutomation.waitForIdle(500, 6000)
        captureScreen("system-sounds")
        i.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ready("Do Not Disturb")
        assertEquals(before, manager.currentInterruptionFilter)
    }
}
