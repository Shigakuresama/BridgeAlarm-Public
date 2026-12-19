package app.bridgealarm

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.*
import org.junit.Assert.*

open class PhoneFlow {
    // Queue background Room updates for the next test frame, so they cannot re-enter
    // Compose's measure pass on the publishing thread.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val ui = createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())
    val engine
        get() = ui.activity.engine()

    private val filming
        get() = InstrumentationRegistry.getArguments().getString("tour") == "yes"

    fun viewFor(ms: Long = 650L) {
        if (filming) {
            ui.waitForIdle()
            Thread.sleep(ms)
        }
    }

    fun tap(text: String) = ui.onNodeWithText(text).performClick()

    fun tab(text: String) =
        ui.onNode(
                hasText(text) and
                    SemanticsMatcher.expectValue(
                        androidx.compose.ui.semantics.SemanticsProperties.Role,
                        androidx.compose.ui.semantics.Role.Tab,
                    ),
            )
            .performClick()

    fun choose(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()

    fun fill(label: String, value: String) {
        val field = hasSetTextAction() and hasText(label)
        ui.waitUntil("Editable field $label", 5000) {
            ui.onAllNodes(field).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(field).performScrollTo().performTextReplacement(value)
        if (filming) {
            viewFor(450)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val keyboard =
                android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        instrumentation.uiAutomation.executeShellCommand(
                            "dumpsys input_method | grep mInputShown",
                        ),
                    )
                    .bufferedReader()
                    .use { it.readText() }
            if ("mInputShown=true" in keyboard) {
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                viewFor(300)
            }
        }
    }

    // Keep the Compose test clock moving while wall-clock work (Room, alarms,
    // calendar reads) finishes. A result may need another UI frame to be applied.
    fun waitFor(timeout: Long = 10000, match: () -> Boolean) {
        ui.waitUntil(timeout, match)
    }

    fun ready(what: String, timeout: Long = 10000) {
        ui.waitUntil(timeout) { ui.onAllNodesWithText(what).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The Alarms tab is showing: its header always has the add button. */
    fun readyHome(timeout: Long = 10000) {
        val add = tr("Add alarm", "Añadir alarma")
        ui.waitUntil("Alarms header with $add", timeout) {
            ui.onAllNodesWithContentDescription(add).fetchSemanticsNodes().isNotEmpty()
        }
    }

    protected fun awaitMainWindow(activity: MainActivity) {
        try {
            ui.waitUntil("Alarmoment activity is visible and focused", 20000L) {
                ui.runOnUiThread {
                    activity.hasWindowFocus() && activity.window.decorView.isShown
                }
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            // Same limit as before. Name the window in front so a CI failure says what took focus.
            throw AssertionError("${timeout.message}\n${focusedWindows()}", timeout)
        }
    }

    private fun focusedWindows(): String {
        val dump =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    InstrumentationRegistry.getInstrumentation()
                        .uiAutomation
                        .executeShellCommand("dumpsys window displays"),
                )
                .bufferedReader()
                .use { it.readText() }
        return dump.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("mCurrentFocus") || it.startsWith("mFocusedApp") }
            .distinct()
            .joinToString("\n")
            .ifEmpty { "No focus line in dumpsys window" }
    }

    fun shot(name: String) {
        ui.waitForIdle()
        Thread.sleep(380)
        captureScreen(name)
        viewFor(1100)
    }

    @Before
    fun onlyIsolatedTests() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("isolated") == "yes")
        waitFor { engine.data.value.ready }
    }
}

/** Use a disposable emulator with the six synthetic events in the beta verification script. */
class BridgeFlowsTest : PhoneFlow() {
    @Test
    fun calendar() {
        waitFor { engine.data.value.choices.any { it.name == "Studio" } }
        viewFor(850)
        tab("Calendars")
        ready("Categories")
        viewFor()
        if (engine.data.value.categories.none { it.name == "Projects" }) {
            ui.onNodeWithContentDescription("Add category").performClick()
            viewFor()
            fill("Category name", "Projects")
            ui.onNodeWithContentDescription("Leaf").performScrollTo().performClick()
            ui.onNodeWithContentDescription("Mint").performScrollTo().performClick()
            ui.onNode(hasText("Studio") and isToggleable()).performScrollTo().performClick()
            shot("category")
            tap("Save category")
            waitFor { engine.data.value.links.isNotEmpty() }
        }
        val id = engine.data.value.choices.single { it.name == "Studio" }.id
        assertEquals("Projects", engine.data.value.category(id)?.name)
        if (engine.data.value.sources.none { it.id == id }) {
            ready("Studio")
            viewFor()
            choose("Studio")
            viewFor()
            choose("Prefix")
            ready("3 matching alarms")
            choose("Phrase")
            ui.onNodeWithText("Event title").performScrollTo().assertIsSelected()
            choose("Private")
            ui.onNodeWithText("I am ready for today").performScrollTo().assertIsDisplayed()
            choose("Event title")
            ui.onNode(hasText("Alarmoment Morning run") and hasAnySibling(hasText("Next event")))
                .performScrollTo()
                .assertIsDisplayed()
            shot("calendar-title")
            viewFor(720)
            choose("Connect calendar")
            ui.onNodeWithText("Add · 3").assertExists()
            ui.onNode(
                    hasText(PhraseStyle.EVENT_TITLE.lockScreenNotice()) and
                        hasAnyAncestor(isDialog()),
                )
                .assertIsDisplayed()
            viewFor()
            tap("Confirm rule")
            waitFor { engine.data.value.alarms.count { it.source == id && it.active } == 3 }
        }
        if (engine.data.value.sources.single { it.id == id }.prefix == null) {
            ready("Edit rules")
            viewFor(780)
            choose("Edit rules")
            fill("Event title prefix", "Focus")
            fill("Test an event title", "Focusing today")
            ui.onNodeWithText("Doesn’t match").performScrollTo().assertIsDisplayed()
            shot("prefix")
            choose("Save rules")
            ui.onNodeWithText("Add · 2").assertExists()
            ui.onNodeWithText("Remove · 3").assertExists()
            shot("confirm")
            tap("Cancel")
            assertEquals(3, engine.data.value.alarms.count { it.source == id && it.active })
            choose("Save rules")
            tap("Confirm rule")
        }
        waitFor { engine.data.value.alarms.count { it.source == id && it.active } == 2 }
        assertEquals(
            PhraseStyle.EVENT_TITLE,
            engine.data.value.sources.single { it.id == id }.phraseStyle,
        )
        assertTrue(
            engine.data.value.alarms
                .filter { it.source == id && it.active }
                .all { it.title.startsWith("Focus ") && it.phrase == it.title },
        )
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        shot("calendars")
        tap("Agenda")
        shot("agenda")
        ui.onNodeWithText("Focus Design review", substring = true).assertIsDisplayed()
    }

    @Test
    fun phrases() {
        viewFor(900)
        ui.onNodeWithContentDescription("Add alarm").performClick()
        viewFor(750)
        fill("Label", "Call Mom")
        choose("Phrase")
        viewFor(600)
        choose("Smart phrase")
        ready("Time to call my mom")
        ui.onNodeWithText("Practice phrase").performScrollTo()
        shot("smart")
        choose("Practice phrase")
        ready("Time to call my mom")
        viewFor(1000)
        tap("Exit practice")
        viewFor(400)
        choose("Fixed phrase")
        fill("Your exact phrase", "   ")
        ui.onNodeWithText("Save").assertIsNotEnabled()
        viewFor(420)
        fill("Your exact phrase", "  Passport, wallet, keys  ")
        ui.onNodeWithText("Passport, wallet, keys").performScrollTo()
        shot("fixed")
        tap("Save")
        waitFor {
            engine.data.value.alarms.any {
                it.title == "Call Mom" &&
                    it.phrase == "Passport, wallet, keys" &&
                    it.phraseMode == ManualPhrase.FIXED
            }
        }
        viewFor(1200)
        shot("personal-home")
    }

    @Test
    fun restoreDefaultsAndCancel() {
        waitFor { engine.data.value.choices.any { it.name == "Studio" } }
        val id = engine.data.value.choices.single { it.name == "Studio" }.id
        assertEquals("Focus", engine.data.value.sources.single { it.id == id }.prefix)
        val before =
            engine.data.value.alarms.filter { it.source == id && it.active }.map { it.id }.toSet()
        assertEquals(2, before.size)
        tab("Calendars")
        ready("Edit rules")
        choose("Edit rules")
        choose("Use defaults")
        ready("3 matching alarms")
        choose("Save rules")
        ui.onNodeWithText("Add · 3").assertExists()
        ui.onNodeWithText("Remove · 2").assertExists()
        shot("defaults-confirm")
        tap("Cancel")
        assertEquals("Focus", engine.data.value.sources.single { it.id == id }.prefix)
        assertEquals(
            before,
            engine.data.value.alarms.filter { it.source == id && it.active }.map { it.id }.toSet(),
        )
    }
}
