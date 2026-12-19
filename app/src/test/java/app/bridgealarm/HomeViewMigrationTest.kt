package app.bridgealarm

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test

/** A plain map standing in for Android's preferences, with the same typed reads. */
internal class MemoryPrefs(val values: MutableMap<String, Any?> = mutableMapOf()) :
    SharedPreferences {
    var writes = 0

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun getString(key: String, defValue: String?) =
        values[key] as? String ?: defValue

    override fun getStringSet(key: String, defValues: MutableSet<String>?) =
        @Suppress("UNCHECKED_CAST") (values[key] as? MutableSet<String> ?: defValues)

    override fun getInt(key: String, defValue: Int) = values[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float) = values[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean) =
        values[key] as? Boolean ?: defValue

    override fun contains(key: String) = key in values

    override fun edit(): SharedPreferences.Editor =
        object : SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()

            override fun putString(key: String, value: String?) = apply { pending[key] = value }

            override fun putStringSet(key: String, values: MutableSet<String>?) = apply {
                pending[key] = values
            }

            override fun putInt(key: String, value: Int) = apply { pending[key] = value }

            override fun putLong(key: String, value: Long) = apply { pending[key] = value }

            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }

            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }

            override fun remove(key: String) = apply { pending[key] = null }

            override fun clear() = apply { values.clear() }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                writes++
                for ((key, value) in pending) if (value == null) values.remove(key)
                else values[key] = value
            }
        }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) = Unit
}

class HomeViewMigrationTest {
    // Unrelated home preferences that the migration must never touch.
    private val others =
        mapOf<String, Any?>(
            "home.foldedCategoryIds" to mutableSetOf("qa-travel", ""),
            "guide.v1.ALARMS" to true,
            "hiddenCalendars" to mutableSetOf("studio"),
        )

    private fun saved(layout: String?, byName: Boolean = false): MemoryPrefs =
        MemoryPrefs(
            (others +
                    listOfNotNull(
                        layout?.let { "home.layout" to it },
                        "home.sortName" to byName,
                    ))
                .toMutableMap(),
        )

    @Test
    fun cardsAndCompactAreKeptAsTheyWere() {
        for (layout in listOf("CARDS", "COMPACT")) {
            for (byName in listOf(false, true)) {
                val prefs = saved(layout, byName)
                val before = prefs.values.toMap()
                val options = readHomeView(prefs)
                assertEquals(AlarmLayout.valueOf(layout), options.layout)
                assertEquals(byName, options.byName)
                assertFalse(options.grouped)
                assertEquals("Nothing is rewritten", before, prefs.values)
                assertEquals(0, prefs.writes)
            }
        }
    }

    @Test
    fun byCategoryBecomesCompactRowsUnderCategoryHeadings() {
        for (byName in listOf(false, true)) {
            val prefs = saved("CATEGORY", byName)
            val options = readHomeView(prefs)
            assertEquals(HomeOptions(AlarmLayout.COMPACT, byName, grouped = true), options)
            assertEquals("COMPACT", prefs.values["home.layout"])
            assertEquals(true, prefs.values["home.groupByCategory"])
            assertFalse(prefs.contains(EVENTS_MOVED))
            for ((key, value) in others) assertEquals(key, value, prefs.values[key])
        }
    }

    @Test
    fun byEventSortsByRingTimeAndShowsTheNoticeOnce() {
        val prefs = saved("EVENT")
        val options = readHomeView(prefs)
        assertEquals(HomeOptions(AlarmLayout.COMPACT, byName = false, grouped = false), options)
        assertTrue(prefs.getBoolean(EVENTS_MOVED, false))
        for ((key, value) in others) assertEquals(key, value, prefs.values[key])
        // Dismissing the notice and launching again never brings it back.
        prefs.edit().putBoolean(EVENTS_MOVED, false).apply()
        assertEquals(options, readHomeView(prefs))
        assertFalse(prefs.getBoolean(EVENTS_MOVED, true))
    }

    @Test
    fun theNoticeSurvivesWhicheverReaderRunsFirst() {
        // The notice may be read before the view options (or the options may come back from
        // saved instance state and skip the stored view). Either way the stored By event view
        // is migrated once and leaves the notice behind.
        val prefs = saved("EVENT", byName = true)
        assertTrue(eventsMovedNotice(prefs))
        assertEquals("COMPACT", prefs.values["home.layout"])
        assertEquals(HomeOptions(AlarmLayout.COMPACT, byName = true), readHomeView(prefs))
        assertTrue(eventsMovedNotice(prefs))
        for ((key, value) in others) assertEquals(key, value, prefs.values[key])
        // Once dismissed, neither reader brings it back.
        prefs.edit().putBoolean(EVENTS_MOVED, false).apply()
        val writes = prefs.writes
        assertFalse(eventsMovedNotice(prefs))
        readHomeView(prefs)
        assertFalse(eventsMovedNotice(prefs))
        assertEquals(writes, prefs.writes)
    }

    @Test
    fun aFreshInstallHasNoNotice() {
        val prefs = saved(null)
        assertFalse(eventsMovedNotice(prefs))
        assertEquals(0, prefs.writes)
    }

    @Test
    fun aNameSortChosenWithByEventIsKept() {
        val prefs = saved("EVENT", byName = true)
        assertEquals(
            HomeOptions(AlarmLayout.COMPACT, byName = true, grouped = false),
            readHomeView(prefs),
        )
    }

    @Test
    fun migrationIsIdempotent() {
        for (layout in listOf("CARDS", "COMPACT", "CATEGORY", "EVENT", null, "UNKNOWN")) {
            val prefs = saved(layout, byName = true)
            val first = readHomeView(prefs)
            val after = prefs.values.toMap()
            val writes = prefs.writes
            assertEquals(layout.toString(), first, readHomeView(prefs))
            assertEquals(layout.toString(), after, prefs.values)
            assertEquals(layout.toString(), writes, prefs.writes)
            assertTrue(layout.toString(), writes <= 1)
        }
    }

    @Test
    fun aFreshInstallStartsWithCardsSortedByRingTime() {
        val prefs = MemoryPrefs()
        assertEquals(HomeOptions(), readHomeView(prefs))
        assertTrue(prefs.values.isEmpty())
    }

    @Test
    fun thePureMappingCoversEveryOldLayout() {
        assertNull(migrateHomeView("CARDS", false, false))
        assertNull(migrateHomeView("COMPACT", true, true))
        assertNull(migrateHomeView(null, false, false))
        assertEquals(
            SavedHomeView(AlarmLayout.COMPACT, byName = false, grouped = true),
            migrateHomeView("CATEGORY", false, false),
        )
        assertEquals(
            SavedHomeView(AlarmLayout.COMPACT, byName = false, grouped = false, eventsMoved = true),
            migrateHomeView("EVENT", false, false),
        )
    }
}
