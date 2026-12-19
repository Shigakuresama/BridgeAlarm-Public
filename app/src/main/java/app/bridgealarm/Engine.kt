package app.bridgealarm

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import java.util.*
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow

fun tr(en: String, es: String) = if (BridgeLanguage.spanish) es else en

fun Task.label() =
    when (this) {
        Task.PHRASE -> tr("Phrase", "Frase")
        Task.CODE -> tr("Code", "Código")
        Task.MATH -> tr("Math", "Cálculo")
        Task.MEMORY -> tr("Memory", "Memoria")
        Task.PHOTO -> tr("Photo", "Foto")
        Task.QR -> tr("Scan QR", "Escanear QR")
        Task.RANDOM -> tr("Random", "Aleatorio")
        Task.COMBO -> tr("Code + math", "Código + cálculo")
    }

fun Context.has(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun Context.exact() =
    Build.VERSION.SDK_INT < 31 ||
        getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

fun Context.full() =
    Build.VERSION.SDK_INT < 34 ||
        getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

fun Context.time(at: Long): String {
    if (at / 1000L % 60L == 0L)
        return android.text.format.DateFormat.getTimeFormat(this).format(Date(at))
    val locale = BridgeLanguage.locale
    val skeleton = if (android.text.format.DateFormat.is24HourFormat(this)) "Hms" else "hms"
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
    return java.text.SimpleDateFormat(pattern, locale).format(Date(at))
}

fun Context.unlocked() = getSystemService(UserManager::class.java).isUserUnlocked

fun Context.engine() = (applicationContext as BridgeApp).engine

data class ViewData(
    val alarms: List<Alarm> = emptyList(),
    val sources: List<Source> = emptyList(),
    val choices: List<CalendarChoice> = emptyList(),
    val checked: Long = 0,
    val error: String = "",
    val ready: Boolean = false,
    val reports: Map<String, CalendarReport> = emptyMap(),
    val automaticSync: Boolean? = null,
    val calendarReady: Boolean = false,
    val categories: List<Category> = emptyList(),
    val links: Map<String, String> = emptyMap(),
) {
    internal val calendarLabels by lazy { calendarLabelsFor(choices) }

    internal fun labelFor(choice: CalendarChoice) =
        calendarLabels[choice.id] ?: CalendarLabel(choice.name)

    fun category(source: String): Category? =
        links[source]?.let { key -> categories.firstOrNull { it.id == key } }

    fun category(alarm: Alarm): Category? =
        if (alarm.manual) categories.firstOrNull { it.id == alarm.categoryId }
        else category(alarm.source)

    val ringing
        get() = alarms.filter { it.state == State.RINGING }
}

class Engine internal constructor(private val app: Context) {
    private var reconciled = false
    private val device = app.createDeviceProtectedStorageContext()
    val prefs = device.getSharedPreferences("wake", Context.MODE_PRIVATE)
    val options = OptionStore(prefs)
    val sounds = SoundLibrary(device)
    val importing = MutableStateFlow(false)
    val imported = MutableStateFlow<ImportResult?>(null)
    private val soundIO by lazy { Executors.newSingleThreadExecutor() }

    fun importSound(uri: Uri) {
        if (!importing.compareAndSet(false, true)) return
        imported.value = null
        soundIO.execute {
            try {
                imported.value = sounds.importAudio(uri)
            } finally {
                importing.value = false
            }
        }
    }

    val smart = SmartText { app.assets.open(it) }
    val audio = AudioSession()
    internal val delivery = BackupAlert(app)
    private val db by lazy { Store.open(device) }
    private val dao by lazy { db.records() }
    private val reader = CalendarReader(app, CalendarFeed(app.contentResolver), prefs, smart)
    private val calendarIO = Executors.newSingleThreadExecutor()
    private val inbox = CalendarInbox()
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val clock = app.getSystemService(AlarmManager::class.java)
    val data = MutableStateFlow(ViewData())
    val access =
        MutableStateFlow(
            if (BuildConfig.PRO_PREVIEW && prefs.getBoolean("betaPro", false)) Access.TEST
            else Access.FREE,
        )

    fun preview(on: Boolean) {
        if (!BuildConfig.PRO_PREVIEW) return
        prefs.edit { putBoolean("betaPro", on) }
        access.value = if (on) Access.TEST else Access.FREE
    }

    val phrase
        get() =
            prefs.getString("phrase", null)?.let(TypedPhrase::custom)
                ?: tr("I am awake", "Estoy despierto")

    val defaultTask: Task
        get() {
            val saved = prefs.getString("task", null)
            return Task.entries.firstOrNull { it.name == saved } ?: Task.PHRASE
        }

    private var error = ""
    private var choices = emptyList<CalendarChoice>()
    private var automaticSync: Boolean? = null
    private var calendarReady = false
    private var reports = emptyMap<String, CalendarReport>()
    val checking = MutableStateFlow(false)
    val inspections = MutableStateFlow(0)

    private fun work(done: () -> Unit = {}, action: () -> Unit) {
        executor.execute {
            try {
                action()
                publish()
            } catch (e: Exception) {
                Log.e("Alarmoment", "Operation failed: " + e.javaClass.simpleName)
                if (BuildConfig.DEBUG) e.printStackTrace()
                data.value =
                    data.value.copy(
                        error =
                            tr("Could not save changes. Retry.", "No se pudo guardar. Reintenta."),
                    )
            } finally {
                done()
            }
        }
    }

    private fun publish() {
        data.value =
            ViewData(
                dao.alarms(),
                dao.sources(),
                choices,
                prefs.getLong("checked", 0),
                error,
                true,
                reports,
                automaticSync,
                calendarReady,
                dao.categories(),
                dao.links().associate { it.source to it.category },
            )
        // The home-screen widget redraws only if what it shows changed.
        AlarmWidget.refresh(app)
    }

    fun refresh(
        reset: Boolean = false,
        zone: Boolean = false,
        askAdapter: Boolean = false,
        done: () -> Unit = {},
    ) =
        beforeScan(ScanRequest(askAdapter = askAdapter || reset, completions = listOf(done))) {
            val now = System.currentTimeMillis()
            if (reset || zone || !reconciled) {
                reconciled = true
                for (a in dao.alarms()) {
                    if (
                        zone &&
                            a.manual &&
                            !a.soundTest &&
                            a.snoozes == 0 &&
                            a.active &&
                            a.clock.isNotEmpty()
                    ) {
                        save(a.refreshedLocally(now))
                    } else if (a.state == State.ARMED) dao.put(a.copy(state = State.DETECTED))
                    else if (reset && a.state == State.RINGING) {
                        // Re-enter via an exact alarm, never start media playback directly at boot.
                        dao.put(a.recoveredRing(now))
                    }
                    // A restart clears notifications. A check between its prompt and its ring
                    // asks again, so I'm up stays available.
                    if (reset && a.awakePromptShowing(now)) AwakeNotice.show(app, a)
                }
            }
            schedule()
            // Existing alarms are armed before any optional text work. Android's
            // alarm receiver only loads the finished answer and never runs inference.
            upgradePrompts(now)
        }

    private fun upgradePrompts(now: Long) {
        val spanish = BridgeLanguage.spanish
        val revision = if (spanish) "3-es" else "3-en"
        if (prefs.getString("smartPrompts", null) == revision) return
        val sources = dao.sources().associateBy { it.id }
        val changes =
            dao.alarms().mapNotNull { alarm ->
                StoredPrompt.repair(alarm, sources[alarm.source], now, spanish, smart).takeUnless {
                    it === alarm
                }
            }
        if (changes.isNotEmpty()) db.runInTransaction { changes.forEach { dao.put(it) } }
        prefs.edit { putString("smartPrompts", revision) }
    }

    private fun beforeScan(request: ScanRequest, initial: () -> Unit = {}) {
        var queued = false
        work(done = { if (!queued) request.finish() }) {
            initial()
            if (app.unlocked()) {
                enqueue(request)
                queued = true
            }
        }
    }

    private fun enqueue(request: ScanRequest) {
        inbox.add(request)
        startScan()
    }

    private fun startScan() {
        val request = inbox.next() ?: return
        val sources = dao.sources()
        val snapshot = dao.alarms()
        calendarIO.execute {
            var retry = false
            val batch = runCatching {
                reader.fetch(request, sources, snapshot)
            }
                .getOrElse {
                    Log.w("Alarmoment", "Calendar worker failed: " + it.javaClass.simpleName)
                    CalendarBatch(
                        0,
                        error =
                            tr(
                                "Calendar unavailable. Alarms kept.",
                                "Calendario no disponible. Se conservan las alarmas.",
                            ),
                    )
                }
            work(
                done = {
                    inbox.finished()
                    if (!retry) request.finish()
                    startScan()
                },
            ) {
                if (dao.sources() != sources || !batch.matches(dao.alarms())) {
                    // Another command won. Re-read against its committed state.
                    if (
                        request.selection == null ||
                            dao.sources().any { it.id == request.selection.source }
                    ) {
                        inbox.retry(request.copy(askAdapter = false, manual = false))
                        retry = true
                    }
                    return@work
                }
                applyBatch(
                    if (app.has(Manifest.permission.READ_CALENDAR)) batch
                    else reader.noPermission(sources),
                )
            }
        }
    }

    private fun applyBatch(batch: CalendarBatch) {
        calendarReady = true
        choices = batch.choices
        error = batch.error
        reports = batch.reports
        automaticSync = batch.automatic
        if (batch.changes.isNotEmpty()) {
            db.runInTransaction { batch.changes.forEach { dao.put(it.next) } }
            for ((old, next) in batch.changes) {
                if (old != null && old.active && (old.fire != next.fire || !next.active))
                    cancel(old)
            }
        }
        if (
            dao.alarms().any {
                it.missingSince > 0 &&
                    batch.checked - it.missingSince in 0..4999 &&
                    (it.active || it.state == State.SKIP)
            }
        )
            runCatching { FeedJob.verify(app) }
        if (error.isEmpty() && batch.checked > 0) prefs.edit { putLong("checked", batch.checked) }
        if (batch.changes.isNotEmpty()) publish()
        schedule()
        if (app.unlocked() && batch.reports.isNotEmpty()) {
            publish()
            app.groups().refresh()
        }
    }

    fun inspect() {
        if (!checking.compareAndSet(false, true)) return
        beforeScan(
            ScanRequest(
                askAdapter = true,
                manual = true,
                completions =
                    listOf({
                        checking.value = false
                        inspections.value++
                    }),
            ),
        )
    }

    // Re-query before accepting. An item can be cancelled while the list is open.
    fun include(sourceId: String, item: Occurrence) =
        beforeScan(ScanRequest(selection = EventSelection(sourceId, item.eventKey())))

    fun saveCategory(entry: Category, selected: Set<String>) = work {
        if (
            !validText(entry.name, 28) ||
                dao.categories().any { it.id != entry.id && it.name.equals(entry.name, true) }
        )
            return@work
        db.runInTransaction {
            dao.put(entry)
            dao.detachCategory(entry.id)
            selected.forEach { dao.put(CategoryLink(it, entry.id)) }
        }
    }

    fun removeCategory(id: String) = work {
        db.runInTransaction {
            dao.detachCategory(id)
            dao.ungroupAlarms(id)
            dao.deleteCategory(id)
        }
        if (id.isNotEmpty()) {
            options.setFaceOverride(id, null)
            PersonalScene.remove(app, id)
        }
    }

    fun connect(s: Source, expected: Source? = null) = work {
        if (s.leadSeconds !in 0..MAX_ADVANCE_SECONDS) return@work
        val existing = dao.sources().firstOrNull { it.id == s.id }
        if (expected != null && existing != expected) return@work
        if (!Policy.canConfigure(access.value, s, existing)) return@work
        val name = data.value.choices.firstOrNull { it.id == s.id }?.name.orEmpty()
        // Resolve text on the serialized worker before taking the Room write lock.
        val answers =
            if (s.phraseStyle != existing?.phraseStyle || s.customPhrase != existing.customPhrase) {
                val spanish = BridgeLanguage.spanish
                dao.alarms().mapNotNull { old ->
                    StoredPrompt.applyRule(old, s, name, spanish, smart).takeUnless { it === old }
                }
            } else emptyList()
        db.runInTransaction {
            dao.put(s)
            answers.forEach { dao.put(it) }
        }
        if (s.phraseStyle != PhraseStyle.SMART) smart.clear()
        enqueue(ScanRequest(askAdapter = true))
    }

    fun disconnect(s: Source) = work {
        val removed = dao.alarms().filter { it.source == s.id && it.state != State.RINGING }
        db.runInTransaction {
            dao.remove(s)
            removed.forEach { dao.remove(it) }
        }
        removed.filter { it.active }.forEach(::cancel)
        smart.clear()
        enqueue(ScanRequest())
    }

    fun forgetSound(id: String) = work {
        if (!SoundFiles.valid(id)) return@work
        db.runInTransaction {
            dao.sources()
                .filter { it.sound == id }
                .forEach { dao.put(it.copy(sound = DEFAULT_SOUND)) }
            dao.alarms()
                .filter { it.sound == id }
                .forEach { dao.put(it.copy(sound = DEFAULT_SOUND)) }
        }
        sounds.remove(id)
    }

    internal val manualSave = MutableStateFlow<ManualSave?>(null)

    internal fun manual(
        request: String,
        title: String,
        time: String,
        days: Int,
        task: Task,
        id: String?,
        sound: String,
        mode: ManualPhrase,
        answer: String,
        scheduledDay: Long = 0,
        reuseFire: Long? = null,
        categoryId: String = "",
        leadSeconds: Int = 0,
        awakeCheck: Boolean = false,
        notBefore: Long = 0L,
    ) {
        if (manualSave.value?.pending == true) return
        val saving = ManualSave(request)
        manualSave.value = saving
        var stored = false
        work(
            done = {
                manualSave.value = saving.copy(pending = false, stored = stored)
            },
        ) {
            val existing = id?.let { dao.get(it) }
            // A stale editor must never re-arm an alarm that just rang or was removed.
            if (id != null && existing?.editableFor(reuseFire) != true) return@work
            if (id == null && reuseFire != null) return@work
            val updated =
                manualRow(
                    id ?: request,
                    existing,
                    title,
                    time,
                    days,
                    task,
                    sound,
                    mode,
                    answer,
                    scheduledDay,
                    categoryId,
                    leadSeconds,
                    System.currentTimeMillis(),
                    awakeCheck,
                    notBefore,
                ) ?: return@work
            save(updated)
            // Editing the alarm shows the person is up: a waiting check is withdrawn.
            dropAwakeCheck(updated.id)
            stored = true
            schedule()
        }
    }

    /** The one place a personal alarm from the editor or the assistant becomes a row. */
    private fun manualRow(
        id: String,
        existing: Alarm?,
        title: String,
        time: String,
        days: Int,
        task: Task,
        sound: String,
        mode: ManualPhrase,
        answer: String,
        scheduledDay: Long,
        categoryId: String,
        leadSeconds: Int,
        now: Long,
        awakeCheck: Boolean = false,
        notBefore: Long = 0L,
    ): Alarm? {
        val text = answer.trim()
        if (!validText(text, 60) && !(text == existing?.phrase && text.isNotBlank())) return null
        if (scheduledDay != 0L && days != 0) return null
        if (leadSeconds !in 0..MAX_ADVANCE_SECONDS) return null
        val timing =
            manualTiming(
                existing,
                time,
                days,
                now,
                scheduledDay = scheduledDay,
                leadSeconds = leadSeconds,
                notBefore = notBefore,
            )
        if (timing.at <= now) return null
        val draft =
            Alarm(
                id,
                title.trim().ifEmpty { "Alarmoment" },
                if (timing.snoozes > 0) checkNotNull(existing).start
                else timing.at + leadSeconds * 1_000L,
                task,
                leadSeconds = leadSeconds,
                daily = days > 0,
                days = days,
                clock = time,
                sound = sound,
                phrase = text,
                phraseMode = mode,
                scheduledDay = scheduledDay,
                categoryId =
                    categoryId
                        .takeIf { id -> id.isNotBlank() && dao.categories().any { it.id == id } }
                        .orEmpty(),
                completedAt = existing?.completedAt ?: 0L,
                awakeCheck = awakeCheck,
            )
        return timing.applyTo(draft, paused = existing?.state == State.PAUSED)
    }

    /**
     * Save several assistant drafts as new personal alarms, all or none. Each one is built like a
     * new alarm saved from the editor with its default sound and phrase. A batch that would not
     * fit in the phone's [MAX_PHONE_ALARMS] slots is refused, with the room that is left.
     */
    internal val batchSave = MutableStateFlow<BatchProgress?>(null)

    /**
     * The result stays here, not in a screen's callback, so a rotation or recreation during the
     * save still navigates and offers Undo. A second tap while saving is ignored.
     */
    internal fun manualBatch(drafts: List<AlarmIdea>) {
        if (batchSave.value?.pending == true) return
        batchSave.value = BatchProgress(pending = true)
        var result: BatchSave = BatchSave.Failed
        work(done = { batchSave.value = BatchProgress(pending = false, result = result) }) {
            val now = System.currentTimeMillis()
            val room = batchRoom(dao.alarms(), now)
            if (drafts.isEmpty()) return@work
            if (drafts.size > room) {
                result = BatchSave.NoRoom(room)
                return@work
            }
            val spanish = BridgeLanguage.spanish
            val rows =
                drafts.map { idea ->
                    val usesPhrase = idea.task == Task.PHRASE || idea.task == Task.RANDOM
                    val mode = if (usesPhrase) ManualPhrase.SMART else ManualPhrase.FIXED
                    val answer =
                        if (usesPhrase) mode.resolve(idea.title, phrase, null, smart, spanish)
                        else phrase
                    manualRow(
                        UUID.randomUUID().toString(),
                        null,
                        idea.title,
                        idea.clock,
                        idea.days,
                        idea.task,
                        "",
                        mode,
                        answer ?: return@work,
                        idea.scheduledDay,
                        "",
                        idea.leadSeconds,
                        now,
                    ) ?: return@work
                }
            db.runInTransaction { rows.forEach(::save) }
            schedule()
            result = BatchSave.Created(rows.map { it.id })
        }
    }

    /** Forget a finished result once the screen has shown or used it. */
    internal fun clearBatchResult(onlyProblems: Boolean = false) {
        val current = batchSave.value ?: return
        if (current.pending || (onlyProblems && current.result is BatchSave.Created)) return
        batchSave.compareAndSet(current, null)
    }

    /** Undo a batch: remove exactly these personal alarms unless one is ringing now. */
    internal fun removeBatch(ids: Collection<String>) = work {
        val rows =
            dao.alarms().filter {
                it.id in ids && it.manual && !it.shared && it.state != State.RINGING
            }
        db.runInTransaction { rows.forEach { dao.remove(it) } }
        rows.filter { it.active }.forEach(::cancel)
        schedule()
    }

    /**
     * Re-check stable identities on the serialized writer. A restore never arms or replaces rows.
     */
    internal fun restorePaused(items: RestoreSet, done: (RestoreReport?) -> Unit) {
        var result: RestoreReport? = null
        work(done = { Handler(Looper.getMainLooper()).post { done(result) } }) {
            if (!app.unlocked() || !app.groups().access.allowed) return@work
            var count = 0
            db.runInTransaction {
                val known = dao.alarms().mapTo(hashSetOf()) { archiveId(it.id) }
                for (row in items.alarms) {
                    require(row.canExport() && row.state == State.PAUSED)
                    if (known.add(archiveId(row.id))) {
                        dao.put(row)
                        count++
                    }
                }
            }
            val reminders =
                (app.applicationContext as BridgeApp).bubbles.restorePaused(items.reminders)
            result = RestoreReport(count, reminders)
        }
    }

    internal fun startSoundTest(delayMs: Long = SOUND_TEST_QUICK_MS) = work {
        if (!app.exact() || dao.get(TEST_ALARM_ID) != null) return@work
        val at = System.currentTimeMillis() + delayMs.coerceIn(SOUND_TEST_QUICK_MS, SOUND_TEST_DEEP_MS)
        prefs.edit {
            remove("lastSoundTest")
            remove("audioStartFailed")
        }
        save(
            Alarm(
                TEST_ALARM_ID,
                tr("Sound check", "Prueba de sonido"),
                at,
                Task.PHRASE,
                phrase = tr("I am awake", "Estoy despierto"),
            ),
        )
        schedule()
    }

    /**
     * Save a copy of a personal alarm, then report its ID (or null if nothing was saved) on the main
     * thread.
     */
    internal fun duplicate(id: String, opened: (String?) -> Unit) {
        var copy: String? = null
        work(done = { Handler(Looper.getMainLooper()).post { opened(copy) } }) {
            val original = dao.get(id) ?: return@work
            val row =
                original.duplicate(UUID.randomUUID().toString(), System.currentTimeMillis())
                    ?: return@work
            save(row)
            schedule()
            copy = row.id
        }
    }

    internal fun cancelSoundTest() = work {
        val row = dao.get(TEST_ALARM_ID)?.takeIf { it.active } ?: return@work
        cancel(row)
        dao.remove(row)
        schedule()
    }

    internal fun finishSoundTest(heard: Boolean) = work {
        val row = dao.get(TEST_ALARM_ID) ?: return@work
        if (row.state != State.DONE && row.state != State.MISSED) return@work
        prefs.edit { putString("lastSoundTest", if (heard) "heard" else "missed") }
        dao.remove(row)
    }

    fun enabled(id: String, enabled: Boolean) = work {
        val alarm = dao.get(id) ?: return@work
        if (!alarm.manual) return@work
        when {
            enabled &&
                alarm.state == State.PAUSED &&
                !alarm.expiredDate(System.currentTimeMillis()) ->
                save(alarm.resumed(System.currentTimeMillis()))
            !enabled && alarm.active -> save(alarm.switchedOff())
            else -> return@work
        }
        dropAwakeCheck(id)
        schedule()
    }

    fun skipNext(id: String) = work {
        val current = dao.get(id) ?: return@work
        val updated = current.skipOnce(System.currentTimeMillis()) ?: return@work
        save(updated)
        dropAwakeCheck(id)
        schedule()
    }

    fun pauseUntil(id: String, day: Long) = work {
        val updated = dao.get(id)?.pauseUntil(day, System.currentTimeMillis()) ?: return@work
        save(updated)
        dropAwakeCheck(id)
        schedule()
    }

    fun resumeNow(id: String) = work {
        val updated = dao.get(id)?.resumeNow(System.currentTimeMillis()) ?: return@work
        save(updated)
        dropAwakeCheck(id)
        schedule()
    }

    /**
     * "I'm up": withdraw a waiting check, only for the exact round [round] (its detected time) it
     * was shown for. Once it has rung, even if snoozed since, only its challenge stops it.
     */
    fun confirmAwake(id: String, round: Long, done: () -> Unit = {}) =
        work(done) {
            val row = dao.get(id)?.takeIf { it.awakeConfirmable && it.detected == round }
            if (row == null) return@work
            dropAwakeCheck(row.id.removePrefix(AWAKE_PREFIX))
            schedule()
        }

    /** Withdraws [alarmId]'s waiting check. A check that has rung keeps its challenge. */
    private fun dropAwakeCheck(alarmId: String) {
        val row = dao.get(awakeIdFor(alarmId))?.takeIf { it.awakeConfirmable } ?: return
        dao.remove(row)
        cancel(row)
        AwakeNotice.clear(app, row.id)
    }

    fun editEvent(expected: Alarm, leadSeconds: Int, task: Task, finished: (Boolean) -> Unit) {
        var saved = false
        work(done = { Handler(Looper.getMainLooper()).post { finished(saved) } }) {
            val change =
                dao.get(expected.id)
                    ?.editEventRule(expected, leadSeconds, task, System.currentTimeMillis())
                    ?: return@work
            save(change)
            schedule()
            saved = true
        }
    }

    internal fun editGroupReminder(expected: Alarm, seconds: Int?, finished: (Boolean) -> Unit) {
        var saved = false
        work(done = { Handler(Looper.getMainLooper()).post { finished(saved) } }) {
            val service = app.groups()
            if (!app.unlocked() || !service.access.allowed) return@work
            val view = service.state.value.view ?: return@work
            val now = System.currentTimeMillis()
            val change =
                dao.get(expected.id)?.withGroupReminder(expected, view, seconds, now) ?: return@work
            save(change)
            schedule()
            saved = true
        }
    }

    fun modify(id: String, skip: Boolean) = work {
        val a =
            dao.alarms().find {
                it.id == id && (it.active || it.state == State.SKIP || it.state == State.PAUSED)
            } ?: return@work
        if (a.shared) return@work
        if (a.manual) {
            dao.remove(a)
            cancel(a)
            if (a.awakeRecheck) AwakeNotice.clear(app, a.id) else dropAwakeCheck(a.id)
        } else {
            val fire = CalendarTiming.alertAt(a.start, a.leadSeconds, System.currentTimeMillis())
            save(
                a.copy(
                    custom = true,
                    snoozes = 0,
                    fire = fire,
                    armed = 0,
                    detected = System.currentTimeMillis(),
                    state =
                        if (skip) State.SKIP
                        else if (fire <= System.currentTimeMillis()) State.MISSED
                        else State.DETECTED,
                ),
            )
        }
        schedule()
    }

    /** The registration [arm] makes for [a]. Tests cancel it as a real ring would. */
    internal fun operation(a: Alarm): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            0,
            Intent(app, FireReceiver::class.java)
                .setData("bridge://alarm/${a.id}/${a.fire}".toUri()),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun cancel(a: Alarm) {
        clock.cancel(operation(a))
        Notices.clearConfirmation(app, a.id)
    }

    private fun save(a: Alarm) {
        val old = dao.get(a.id)
        dao.put(a)
        if (old != null && old.active && (old.fire != a.fire || old.task != a.task || !a.active))
            cancel(old)
    }

    private fun arm(a: Alarm, now: Long): Alarm {
        val show =
            PendingIntent.getActivity(
                app,
                0,
                Intent(app, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        clock.setAlarmClock(
            AlarmManager.AlarmClockInfo(maxOf(a.fire, now + 200), show),
            operation(a),
        )
        val result = a.copy(state = State.ARMED, armed = System.currentTimeMillis())
        dao.put(result)
        return result
    }

    fun snooze(id: String, failed: () -> Unit) = work {
        val a = dao.get(id) ?: return@work
        val now = System.currentTimeMillis()
        val next = options.read().defer(a, now) ?: return@work
        try {
            check(app.exact())
            val queue = selectPhoneAlarms(dao.alarms() + next, now)
            // Never silence a ringing alarm for a snooze Android cannot immediately arm.
            check(queue.selected.any { it.id == id })
            db.runInTransaction {
                dao.put(next)
                arm(next, now)
                Unit
            }
        } catch (e: Exception) {
            Handler(Looper.getMainLooper()).post(failed)
            return@work
        }
        advancePlayback()
        schedule()
        Notices.confirm(app, listOf(next.copy(state = State.ARMED)))
        if (app.unlocked()) app.groups().refresh()
    }

    private fun schedule(returningReceipts: Boolean = false) {
        val now = System.currentTimeMillis()
        dao.expireHistory(now)
        val active =
            dao.alarms()
                .filter { it.active }
                .mapNotNull { row ->
                    if (row.fire >= now - MISSED_AFTER_MS) return@mapNotNull row
                    if (row.awakeRecheck) {
                        // A check delayed this long (phone off) is no longer a wake-up check.
                        dao.remove(row)
                        cancel(row)
                        AwakeNotice.clear(app, row.id)
                        return@mapNotNull null
                    }
                    if (!row.daily) {
                        save(row.copy(state = State.MISSED))
                        return@mapNotNull null
                    }
                    val at = row.nextLocal(now)
                    row.rearmedAt(at).also { save(it) }
                }
        val queue = selectPhoneAlarms(active, now)
        val confirmed = mutableListOf<Alarm>()
        val allowed = app.exact()
        var receiptsChanged = false
        fun hold(row: Alarm, state: State) {
            if (row.state == state) return
            // Release displaced registrations before filling slots, even on a full device.
            cancel(row)
            dao.put(row.copy(state = state, armed = 0))
            receiptsChanged = true
        }
        queue.waiting.forEach { hold(it, if (allowed) State.QUEUED else State.ERROR) }
        for (a in queue.selected) {
            when {
                !allowed -> hold(a, State.ERROR)
                a.state != State.ARMED -> {
                    try {
                        val armed = arm(a, now)
                        receiptsChanged = true
                        if (!a.awakeRecheck && (a.armed == 0L || a.detected > a.armed)) {
                            confirmed.add(armed)
                            Log.i("Alarmoment", "armed local_ms=" + (armed.armed - a.detected))
                        }
                    } catch (_: RuntimeException) {
                        hold(a, State.ERROR)
                    }
                }
            }
        }
        if (confirmed.isNotEmpty()) Notices.confirm(app, confirmed)
        // A personal alarm can displace a shared alarm or free its slot. Never block on sync.
        if (receiptsChanged && app.unlocked() && app.groups().state.value.view != null)
            app.groups().refresh(scheduleChanged = !returningReceipts)
    }

    fun fire(id: String?, revision: Long?, done: () -> Unit) =
        work(done) {
            val rows = dao.alarms()
            val now = System.currentTimeMillis()
            if (
                rows.none {
                    it.id == id && it.fire == revision && it.active && it.fire <= now + 1000
                }
            )
                return@work
            val due =
                rows.filter {
                    it.active && it.fire <= now + 500 && it.fire >= now - MISSED_AFTER_MS
                }
            // A wake-up check first asks quietly. The same row rings a minute later if ignored.
            val (prompts, ringers) = due.partition { it.awakePromptDue }
            prompts.forEach {
                cancel(it)
                val waiting = it.afterAwakePrompt(now)
                dao.put(waiting)
                AwakeNotice.show(app, waiting)
            }
            ringers.forEach {
                dao.put(it.ringing())
                cancel(it)
                if (it.awakeRecheck) AwakeNotice.clear(app, it.id)
            }
            publish()
            if (data.value.ringing.isNotEmpty()) delivery.start()
            schedule()
        }

    fun complete(id: String) = work {
        val a = dao.alarms().find { it.id == id && it.state == State.RINGING } ?: return@work
        val now = System.currentTimeMillis()
        if (a.awakeRecheck) {
            // Clearing the check's challenge ends it. It never schedules another check, and it
            // is not a first-week alarm of its own.
            dao.remove(a)
            AwakeNotice.clear(app, a.id)
        } else {
            val finished =
                if (a.daily) a.rearmedAt(a.nextLocal(maxOf(now, a.fire)))
                else a.copy(state = State.DONE)
            // A real alarm (never the sound test) can earn one first-week check-in on Home.
            if (!a.soundTest) FirstWeek.recordStop(prefs, AlarmStop(a.id, a.fire, now))
            dao.put(finished.copy(completedAt = if (a.soundTest) 0L else now))
        }
        // The stop is committed. The optional check must never keep the stopped alarm sounding.
        afterStop(
            followUp = {
                // One check per alarm. A newer stop replaces a waiting one and its notification;
                // a check that has already rung keeps going until its own challenge is cleared.
                val previous = if (a.awakeRecheck) null else dao.get(awakeIdFor(a.id))
                if (!a.awakeRecheck && (previous == null || previous.awakeConfirmable)) {
                    dropAwakeCheck(a.id)
                    a.awakeFollowUp(now)?.let(::save)
                }
            },
            report = { Log.e("Alarmoment", "Still awake? not set: " + it.javaClass.simpleName) },
        ) {
            advancePlayback()
            schedule()
            if (app.unlocked()) app.groups().refresh()
        }
    }

    private fun advancePlayback() {
        // The next player's sound is selected from the newly committed queue.
        // Publish before handing the next occurrence to the main thread.
        publish()
        if (data.value.ringing.isEmpty()) {
            delivery.clear()
            app.stopService(Intent(app, SoundService::class.java))
        } else
            Handler(Looper.getMainLooper()).post {
                data.value.ringing.firstOrNull()?.let { audio.advance(it.id) }
            }
    }

    // Run all schedule changes on the same serial queue as local edits and alarm broadcasts.
    // Callers wait on their own network worker. Ringing never waits for the network.
    internal fun useGroups(
        view: SharedView?,
    ): java.util.concurrent.CompletableFuture<org.json.JSONArray> {
        val result = java.util.concurrent.CompletableFuture<org.json.JSONArray>()
        work(
            done = {
                if (!result.isDone)
                    result.completeExceptionally(IllegalStateException("Schedule not saved"))
            },
        ) {
            val stored = dao.alarms()
            val plan =
                SharedPlan.forPhone(view, stored, System.currentTimeMillis(), defaultTask, phrase)
            if (plan.withdraw.isNotEmpty() || plan.write.isNotEmpty()) {
                db.runInTransaction {
                    plan.withdraw.forEach { dao.remove(it) }
                    plan.write.forEach { dao.put(it) }
                }
                plan.withdraw.forEach { cancel(it) }
                plan.write.forEach { row ->
                    val old = stored.firstOrNull { it.id == row.id }
                    if (old != null && old.active && (old.fire != row.fire || !row.active))
                        cancel(old)
                }
                // The ongoing sync reads its own receipts immediately below.
                schedule(returningReceipts = true)
                publish()
            }
            result.complete(plan.receipts(dao.alarms(), System.currentTimeMillis(), app.exact()))
        }
        return result
    }

    fun load(done: () -> Unit = {}) = work(done) {
        // A retry should return to the loading state only until the first successful read.
        val previous = data.value
        if (!previous.ready && previous.error.isNotBlank()) data.value = previous.copy(error = "")
    }

    fun recoverPlayback(done: () -> Unit) =
        work(done) {
            if (dao.alarms().none { it.state == State.RINGING })
                app.stopService(Intent(app, SoundService::class.java))
        }
}
