package app.bridgealarm

import android.app.*
import android.content.*
import android.os.*
import android.provider.Settings
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    internal val groupDraft by viewModels<GroupDraft>()
    val bubbles
        get() = (application as BridgeApp).bubbles

    var tick by mutableIntStateOf(0)
    internal var destination by mutableStateOf<Destination?>(null)
    /** Set by the widget's + button: open a blank personal alarm editor. */
    internal var newAlarm by mutableStateOf(false)
    var receipt by mutableStateOf<List<String>>(emptyList())

    internal val tips by lazy { TipStore(engine().prefs) }
    internal var tipLaunch by mutableStateOf(false)

    private fun route(intent: Intent) {
        tipLaunch =
            intent.action == Intent.ACTION_MAIN &&
                intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
                intent.data == null &&
                intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        when (intent.action) {
            Notices.OPEN_RECEIPT -> {
                receipt =
                    intent
                        .getStringArrayListExtra(Notices.RECEIPT_ROWS)
                        .orEmpty()
                        .take(MAX_PHONE_ALARMS)
                        .filter { it.length in 1..128 }
                        .distinct()
                destination = Destination.ALARMS
            }
            GroupNotices.OPEN -> destination = Destination.GROUPS
            BubbleAccess.OPEN -> destination = Destination.BUBBLES
            AlarmWidget.NEW_ALARM -> newAlarm = true
            // "Still awake?" was already confirmed by AwakeConfirmActivity; this only navigates.
            AwakeNotice.OPEN -> destination = Destination.ALARMS
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route(intent)
    }

    var powerRevision by mutableIntStateOf(0)
        private set

    var wallTime by mutableLongStateOf(System.currentTimeMillis())
        private set

    // A minute tick can miss a draft that rings partway through the minute. Refresh only
    // while the editor is on screen. This callback never schedules an Android alarm.
    @Composable
    internal fun RefreshDraftAt(at: Long) {
        val observed = wallTime
        if (at <= observed) return
        DisposableEffect(at, observed) {
            val view = window.decorView
            val refresh = Runnable { wallTime = System.currentTimeMillis() }
            view.postDelayed(refresh, (at - System.currentTimeMillis()).coerceAtLeast(0L))
            onDispose { view.removeCallbacks(refresh) }
        }
    }

    internal val alarmLevel by lazy { VisibleAlarmLevel(applicationContext) }
    private val changes by lazy { VisibleCalendarChanges(applicationContext) }
    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            tick++
            changes.attach()
            engine().refresh(askAdapter = true)
        }

    fun needsSettings(p: String) =
        engine().prefs.getBoolean("requested:$p", false) && !shouldShowRequestPermissionRationale(p)

    fun ask(p: String) {
        val key = "requested:$p"
        if (needsSettings(p)) settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        else {
            engine().prefs.edit { putBoolean(key, true) }
            permission.launch(p)
        }
    }

    fun settings(action: String) {
        val uri = "package:$packageName".toUri()
        runCatching {
            startActivity(
                Intent(
                    action,
                    if (
                        action == Settings.ACTION_ADD_ACCOUNT ||
                            action == Settings.ACTION_SYNC_SETTINGS ||
                            action == Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS ||
                            action == Settings.ACTION_SOUND_SETTINGS ||
                            action == Settings.ACTION_DATE_SETTINGS
                    )
                        null
                    else uri,
                ),
            )
        }
            .onFailure { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) }
    }

    override fun attachBaseContext(base: android.content.Context) =
        super.attachBaseContext(AppLocale.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // On Android 9 the default light scrim hides white controls on the dark setup and practice
        // screens.
        val transparent = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(transparent, transparent))
        Notices.channels(this)
        // A banner is not a substitute for the challenge when this activity is already open.
        // Observe on every resume, including a return from an Android settings or picker screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                engine()
                    .data
                    .map { it.ringing.firstOrNull()?.id }
                    .distinctUntilChanged()
                    .collect { id ->
                        if (id != null && engine().data.value.ringing.firstOrNull()?.id == id)
                            startActivity(RingActivity.intent(this@MainActivity, direct = true))
                    }
            }
        }
        if (savedInstanceState == null) route(intent)
        else receipt = savedInstanceState.getStringArrayList(Notices.RECEIPT_ROWS).orEmpty()
        setContent { BridgeTheme { Box(Modifier.fillMaxSize()) { App(this@MainActivity) } } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(Notices.RECEIPT_ROWS, ArrayList(receipt))
        super.onSaveInstanceState(outState)
    }

    private val deviceChanges =
        object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                if (intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                    powerRevision++
                    if (!getSystemService(PowerManager::class.java).isPowerSaveMode)
                        changes.checkIfStale(System.currentTimeMillis())
                    return
                }
                // Includes Do Not Disturb changes and a minute fallback on devices
                // that do not notify observers of every volume adjustment.
                alarmLevel.read()
                wallTime = System.currentTimeMillis()
                if (intent.action == Intent.ACTION_TIME_TICK) {
                    changes.checkIfStale(wallTime)
                    return
                }
                tick++
            }
        }

    override fun onStart() {
        super.onStart()
        alarmLevel.attach()
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            deviceChanges,
            android.content.IntentFilter().apply {
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_TICK)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStop() {
        alarmLevel.detach()
        changes.detach()
        unregisterReceiver(deviceChanges)
        super.onStop()
    }

    override fun onPause() {
        engine().delivery.mainResumed = false
        bubbles.inBridge = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        engine().delivery.mainResumed = true
        alarmLevel.read()
        groups().restoreOnLaunch()
        bubbles.inBridge = true
        // Never replay a cue that fell due while Alarmoment was in the background.
        bubbles.tick(eligible = false)
        bubbles.syncService()
        BridgeLanguage.refresh(this)
        wallTime = System.currentTimeMillis()
        tick++
        changes.attach()
        engine().refresh(askAdapter = true)
    }
}

@Composable
fun App(a: MainActivity) {
    val e = a.engine()
    val view by e.data.collectAsStateWithLifecycle()
    var showRepeats by rememberSaveable { mutableStateOf(false) }
    var options by rememberHomeOptions(e.prefs, view)
    var eventsMoved by rememberEventsMovedNotice(e.prefs)
    val firstWeek = remember { FirstWeek(e.prefs) }
    val home =
        remember(view, options, showRepeats, a.wallTime / 60_000L, BridgeLanguage.locale) {
            presentHome(view, options, showRepeats, a.wallTime, BridgeLanguage.locale)
        }
    val folds = rememberCategoryFolds(e.prefs, view, home.options)
    var hiddenCalendars by remember {
        mutableStateOf(e.prefs.getStringSet(HIDDEN_CALENDARS, emptySet()).orEmpty().toSet())
    }
    var calendarView by rememberSaveable { mutableStateOf(CalendarView.CATEGORIES) }
    var page by rememberSaveable { mutableStateOf(Destination.ALARMS) }
    var trail by rememberSaveable { mutableStateOf(emptyList<Destination>()) }
    var backwards by remember { mutableStateOf(false) }
    fun navigate(target: Destination) {
        if (target == page) return
        backwards =
            if (target == target.tab) {
                target == page.tab ||
                    Destination.tabs.indexOf(target) < Destination.tabs.indexOf(page.tab)
            } else target in trail
        trail =
            when {
                target == target.tab -> emptyList()
                target in trail -> trail.takeWhile { it != target }
                else -> trail + page
            }
        page = target
    }
    fun goBack() {
        backwards = true
        page = trail.lastOrNull() ?: if (page.tab != page) page.tab else Destination.ALARMS
        trail = trail.dropLast(1)
    }
    val sharing by a.groups().state.collectAsStateWithLifecycle()
    // A real alarm can temporarily take the whole window while a draft or the guide is open.
    val retained = rememberSaveableStateHolder()
    var guide by rememberSaveable { mutableStateOf<SetupStep?>(null) }
    var startPending by rememberSaveable { mutableStateOf(!e.prefs.getBoolean(SETUP_DONE, false)) }
    fun endGuide() {
        retained.removeState("setup")
        guide = null
        startPending = false
        e.prefs.edit { putBoolean(SETUP_DONE, true) }
    }
    LaunchedEffect(a.destination) {
        a.destination?.let {
            endGuide()
            navigate(it)
            a.destination = null
        }
    }
    WhileVisible(a, page == Destination.GROUPS && guide == null)
    var practice by rememberSaveable { mutableStateOf<Task?>(null) }
    var rehearsal by rememberSaveable { mutableStateOf<String?>(null) }
    var suggestion by rememberSaveable { mutableStateOf<AlarmIdea?>(null) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var reuseFire by rememberSaveable { mutableStateOf<Long?>(null) }
    // A fold moves the calendar card to another column or off screen. The event
    // browser belongs to the destination, not to a transient lazy-list item.
    var eventSource by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(a.newAlarm) {
        if (!a.newAlarm) return@LaunchedEffect
        endGuide()
        navigate(Destination.ALARMS)
        // Silent practice would otherwise cover the editor that + asked for. A real ringing
        // alarm still comes first: it is drawn before both.
        practice = null
        rehearsal = null
        // Never replace a draft that is already open.
        if (!showAdd) {
            suggestion = null
            editId = null
            reuseFire = null
            showAdd = true
        }
        a.newAlarm = false
    }
    val snackbar = remember { SnackbarHostState() }
    var success by remember { mutableIntStateOf(0) }
    LaunchedEffect(success) {
        if (success > 0) snackbar.showSnackbar(tr("Challenge solved", "Reto superado"))
    }
    // Alarms created together from the assistant. Undo removes exactly that batch. The engine
    // holds the result, so a save that finishes during a rotation still lands here.
    var createdBatch by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    val batchProgress by e.batchSave.collectAsStateWithLifecycle()
    LaunchedEffect(batchProgress) {
        val done = batchProgress?.result as? BatchSave.Created ?: return@LaunchedEffect
        e.clearBatchResult()
        navigate(Destination.ALARMS)
        createdBatch = ArrayList(done.ids)
    }
    LaunchedEffect(createdBatch) {
        val ids = createdBatch
        if (ids.isEmpty()) return@LaunchedEffect
        val result =
            snackbar.showSnackbar(
                createdAlarmsLabel(ids.size),
                actionLabel = tr("Undo", "Deshacer"),
                duration = SnackbarDuration.Long,
            )
        if (result == SnackbarResult.ActionPerformed) e.removeBatch(ids)
        createdBatch = ArrayList()
    }
    val device =
        remember(a, a.tick, a.powerRevision, a.alarmLevel.level.muted) { a.readDeviceStatus() }
    OpeningTips(
        a,
        view,
        device,
        homeVisible =
            page == Destination.ALARMS &&
                !startPending &&
                guide == null &&
                practice == null &&
                rehearsal == null &&
                !showAdd &&
                eventSource == null &&
                a.receipt.isEmpty() &&
                a.destination == null &&
                snackbar.currentSnackbarData == null,
        open = ::navigate,
    )
    if (view.ringing.isNotEmpty()) {
        LaunchedEffect(view.ringing.first().id) {
            rehearsal = null
            practice = null
        }
        Box(Modifier.fillMaxSize().background(Ink), Alignment.Center) {
            Button({ a.startActivity(RingActivity.intent(a, direct = true)) }) {
                Text(tr("Open challenge", "Abrir reto"))
            }
        }
        return
    }
    // The selected alarm can change position or be cancelled during practice.
    // Resolve the saved row again without scheduling, silencing or solving it.
    if (view.ready)
        rehearsal?.let { id ->
            val saved = view.alarms.firstOrNull { it.id == id && it.active }
            if (saved == null) LaunchedEffect(id) { rehearsal = null }
            else
                key(saved.id, saved.start, saved.challenge(), saved.phrase) {
                    ChallengePreview(
                        a,
                        saved.phrase,
                        saved.challenge(),
                        view.category(saved)?.id.orEmpty(),
                    ) {
                        rehearsal = null
                    }
                }
        }
    val testing = practice
    if (testing != null) {
        BackHandler { practice = null }
        Challenge(
            testing,
            e.phrase,
            a.time(System.currentTimeMillis()),
            exit = { practice = null },
            practiceGuide = { GuideCard(a, testing.lesson()) },
        ) {
            practice = null
            success++
        }
        return
    }
    val opening =
        if (startPending && a.receipt.isEmpty() && a.destination == null) view.openingPage()
        else null
    when (opening) {
        OpeningPage.LOADING -> {
            OpeningMark()
            return
        }
        // Render the destination immediately. Persist the decision only after this frame commits.
        OpeningPage.WELCOME ->
            SideEffect {
                guide = SetupStep.WELCOME
                startPending = false
            }
        OpeningPage.ALARMS -> SideEffect { endGuide() }
        OpeningPage.READ_ERROR -> SideEffect { startPending = false }
        null -> Unit
    }
    val currentGuide = if (opening == OpeningPage.WELCOME) SetupStep.WELCOME else guide
    currentGuide?.let { start ->
        retained.SaveableStateProvider("setup") {
            Setup(
                a,
                view,
                device,
                start,
                page.tab,
                add = {
                    endGuide()
                    showAdd = true
                    editId = null
                },
            ) { destination ->
                endGuide()
                if (destination != null) navigate(destination)
            }
        }
        return
    }
    BackHandler(page != Destination.ALARMS) { goBack() }
    if (a.receipt.isNotEmpty() && view.ready)
        ScheduleReceipt(a, a.receipt, view) { a.receipt = emptyList() }
    val browse: (String) -> Unit = { eventSource = it }
    if (view.ready && view.calendarReady) {
        eventSource?.let { id ->
            val source = view.sources.find { it.id == id }
            val calendar = view.choices.find { it.id == id }
            if (device.calendar && source != null && calendar != null) {
                EventsSheet(a, view, calendar, source, device.background) { eventSource = null }
            } else {
                LaunchedEffect(id) { eventSource = null }
            }
        }
    }
    if (showAdd && view.ready) {
        val edit =
            view.alarms.find {
                it.id == editId && it.editableFor(reuseFire)
            }
        if (editId == null || edit != null) {
            retained.SaveableStateProvider("manual") {
                ManualAlarmEditor(
                    a,
                    edit,
                    suggestion,
                    onSaved = { savedId ->
                        val saved = e.data.value.alarms.find { it.id == savedId }
                        if (options.grouped && saved != null)
                            folds.reveal(saved.categoryId)
                        if (options.filtered) {
                            options =
                                if (saved == null) options.clearFilter()
                                else options.afterPersonalEdit(saved, System.currentTimeMillis())
                        }
                        if (suggestion != null) navigate(Destination.ALARMS)
                    },
                ) {
                    suggestion = null
                    retained.removeState("manual")
                    showAdd = false
                    editId = null
                }
            }
        } else
            // Re-check when the collected view changes: a new copy can reach the engine a frame
            // before this view, and it may stop being editable before the view catches up.
            LaunchedEffect(editId, reuseFire, view) {
                if (e.data.value.alarms.any { it.id == editId && it.editableFor(reuseFire) })
                    return@LaunchedEffect
                retained.removeState("manual")
                showAdd = false
                editId = null
            }
    }
    retained.SaveableStateProvider("main") {
        AlarmScaffold(
            page,
            backwards,
            snackbar,
            sharing.view?.pending() ?: 0,
            ::navigate,
            groups = {
                GroupPage(a, view, device) { navigate(Destination.ALARMS) }
            },
        ) { p, large, list ->
            when (p) {
                Destination.ALARMS ->
                    home(
                        a,
                        view,
                        large,
                        device,
                        { alarm ->
                            showAdd = true
                            editId = alarm?.id
                            reuseFire = alarm?.takeIf { it.reusable }?.fire
                        },
                        {
                            calendarView = CalendarView.CATEGORIES
                            navigate(Destination.CALENDARS)
                        },
                        browse,
                        { practice = e.defaultTask },
                        { rehearsal = it },
                        home,
                        folds,
                        list,
                        { options = it },
                        { showRepeats = !showRepeats },
                        ::navigate,
                        {
                            calendarView = CalendarView.EVENTS
                            navigate(Destination.CALENDARS)
                        },
                        eventsMoved,
                        {
                            eventsMoved = false
                            e.prefs.edit { putBoolean(EVENTS_MOVED, false) }
                        },
                        firstWeek,
                    )
                Destination.CALENDARS ->
                    calendars(
                        a,
                        view,
                        device,
                        browse,
                        calendarView,
                        hiddenCalendars,
                        { hidden ->
                            hiddenCalendars = hidden
                            e.prefs.edit { putStringSet(HIDDEN_CALENDARS, hidden) }
                        },
                    ) {
                        calendarView = it
                    }
                Destination.SETTINGS -> preferences(a, device, ::navigate)
                Destination.BUBBLES -> bubbleReminders(a)
                Destination.GROUPS -> Unit
                else ->
                    settingsPage(
                        p,
                        a,
                        view,
                        device,
                        ::navigate,
                        { guide = it },
                        trail.lastOrNull() ?: p.tab,
                        ::goBack,
                        { draft ->
                            suggestion = draft
                            editId = null
                            showAdd = true
                        },
                        {
                            editId = null
                            suggestion = null
                            showAdd = true
                        },
                        { view ->
                            calendarView = view
                            navigate(Destination.CALENDARS)
                        },
                    ) {
                        practice = it
                    }
            }
        }
    }
    if (!showAdd && rehearsal == null && eventSource == null) BubbleHost(a)
}
