@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.arizerner.alarm

import android.Manifest
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

class MainActivity : ComponentActivity() {
    private class Problem(val what: String, val fix: String, val go: () -> Unit)

    private val store by lazy { Store(this) }
    private var tick by mutableIntStateOf(0)
    private var draft by mutableStateOf<Alarm?>(null)
    private var tab by mutableIntStateOf(0)               // Alarms, Timer, Stopwatch
    private var page by mutableStateOf("list")
    private var timerView by mutableStateOf<Boolean?>(null)   // a request to show the keypad (true) or the timers (false)
    private var picked: ((String) -> Unit)? = null      // where a sound chosen in another app's picker goes
    private var soundNote by mutableStateOf("")
    private val pickTone = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)?.let(::keep)
    }
    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::keep) }

    /** Copies the chosen sound into the app, so the alarm doesn't depend on the file staying put. */
    private fun keep(u: Uri) {
        soundNote = "Copying the sound…"
        Thread {
            val r = runCatching { Sounds.add(this, u) }.onFailure { store.log("add sound: $it") }
            runOnUiThread {
                soundNote = if (r.isSuccess) "" else "That sound couldn't be used. The alarm keeps the one it had."
                r.getOrNull()?.let { picked?.invoke(it) }
            }
        }.start()
    }

    private val preview by lazy { Sounds.Preview(this) }
    override fun onPause() { preview.stop(); super.onPause() }
    override fun onStop() { super.onStop(); Timers.diagSoon(this) }       // the chip readout, out of the foreground

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        tick++
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        Scheduler.rearm(this, "opened")
        runCatching { Timers.sync(this, "opened") }.onFailure { store.log("timers: $it") }
        if (b == null) Sounds.tidy(this, store.alarms + store.template)
        take(intent)
        setContent { MaterialTheme(if (isSystemInDarkTheme()) DARK else LIGHT) { App() } }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }
    override fun onResume() { super.onResume(); tick++ }

    private fun take(i: Intent?) {
        if (i == null) return
        if (i.action == "android.intent.action.SHOW_TIMERS") { tab = 1; timerView = false; page = "list"; i.action = null }
        if (i.hasExtra("tab")) {
            tab = i.getIntExtra("tab", 0); page = "list"
            if (tab == 1) timerView = i.getBooleanExtra("keypad", false)
            i.removeExtra("tab")
        }
        val s = i.getStringExtra("draft") ?: return
        draft = runCatching { Store.read(JSONObject(s)) }.getOrNull()
        i.removeExtra("draft")
        tab = 0
    }

    /** What would stop an alarm from doing its job, each with the one tap that fixes it. */
    private fun problems(): List<Problem> = buildList {
        val nm = getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled())
            add(Problem("Alarms can't show on screen: notifications are off", "Allow") { ask.launch(Manifest.permission.POST_NOTIFICATIONS) })
        if (!nm.canUseFullScreenIntent())
            add(Problem("Alarms can't open over the lock screen", "Allow") {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            })
        if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE)
            add(Problem("Do Not Disturb is set to total silence, which mutes alarms", "Open") {
                startActivity(Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS))
            })
    }

    private fun addTile() = getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(this, NextAlarmTile::class.java), "Alarm", Icon.createWithResource(this, R.drawable.ic_note), mainExecutor) { }

    private fun test() {
        Scheduler.save(this, Alarm(Scheduler.TEST, "Test alarm", at = System.currentTimeMillis() + 50_000, gapSec = 20), "test")
        tick++
    }

    private fun clock(a: Alarm, minusSec: Int = 0): String {
        val t = if (a.at > 0) a.at
            else LocalDate.now().atTime(a.hour, a.minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return Notes.time(this, t - minusSec * 1000L)
    }

    @Composable
    private fun App() {
        val d = draft
        BackHandler(d != null || page != "list") {
            if (d != null) draft = null else page = if (page == "history") "settings" else "list"
        }
        when {
            d != null -> key(d.id) { Editor(d) }
            page == "settings" -> SettingsPage({ page = "list" }, { page = "history" })
            page == "history" -> Page("History", { page = "settings" }) { p ->
                val lines = remember { store.history() }
                LazyColumn(contentPadding = p) {
                    items(lines) { Text(it.replaceFirst('T', ' '), Modifier.padding(16.dp, 4.dp), fontSize = 13.sp) }
                }
            }
            else -> Tabs()
        }
    }

    /** Alarms, Timer and Stopwatch along the bottom, like the Clock app (Ari, #alarm 8745, 2026-12-21). */
    @Composable
    private fun Tabs() = Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars)) {
            when (tab) {
                1 -> TimerPage(timerView) { timerView = null }
                2 -> StopwatchPage()
                else -> ListPage { page = "settings" }
            }
        }
        NavigationBar {
            for ((i, name) in listOf("Alarms", "Timer", "Stopwatch").withIndex())
                NavigationBarItem(tab == i, { tab = i }, { Icon(painterResource(listOf(R.drawable.ic_note, R.drawable.ic_timer, R.drawable.ic_stopwatch)[i]), null) },
                    label = { Text(name) })
        }
    }

    @Composable
    private fun Page(title: String, back: () -> Unit, body: @Composable (PaddingValues) -> Unit) = Scaffold(
        topBar = { TopAppBar({ Text(title) }, navigationIcon = { TextButton(back) { Text("Back") } }) },
    ) { body(it) }

    @Composable
    private fun ListPage(settings: () -> Unit) {
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) { while (true) { delay(5_000); now = System.currentTimeMillis() } }
        val alarms = remember(tick, now) { store.alarms.sortedBy { it.hour * 60 + it.minute } }
        val watches = remember(tick, now) { store.watches }
        val bad = remember(tick, now) { problems() }
        Scaffold(
            topBar = { TopAppBar({ Text("Alarms") }, actions = { TextButton(settings) { Text("Settings") } }) },
            floatingActionButton = { ExtendedFloatingActionButton({ draft = store.template.run { Alarm(newId(), hour = hour, minute = minute, gapSec = gapSec, one = one, sounds = sounds, vibrate = vibrate, snoozeMin = snoozeMin) } }) { Text("New alarm") } },
        ) { p ->
            LazyColumn(
                Modifier.fillMaxSize().padding(p), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(bad) { x ->
                    Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer)) {
                        Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(x.what, Modifier.weight(1f))
                            TextButton(x.go) { Text(x.fix) }
                        }
                    }
                }
                item {
                    val first = alarms.mapNotNull { Scheduler.firstSound(it, now) }.minOrNull()
                    Text(
                        if (first == null) "No alarm set" else {
                            val m = (first - now + 59_999) / 60_000
                            val wait = if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
                            "Next: ${Notes.day(this@MainActivity, first)} at ${Notes.time(this@MainActivity, first)}, in $wait"
                        },
                        Modifier.padding(4.dp), style = MaterialTheme.typography.titleMedium)
                }
                if (Jots.available(this@MainActivity)) item { AskKeel(now) }
                items(watches, key = { "watch:" + it.id }) { WatchCard(it) }
                items(alarms, key = { it.id }) { AlarmCard(it, now) }
            }
        }
    }

    @Composable
    private fun AskKeel(now: Long) {
        var text by rememberSaveable { mutableStateOf("") }
        val jots = remember(tick, now) { store.jots.filter { now - it.sentAt < 12 * 3600_000L }.takeLast(3) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(text, { text = it.take(300) }, Modifier.fillMaxWidth(), label = { Text("Ask Keel") },
                placeholder = { Text("Up by 7 tomorrow") }, trailingIcon = {
                    TextButton({ Jots.send(this@MainActivity, text) { tick++ }; text = "" }, enabled = text.isNotBlank()) { Text("Send") }
                })
            for (j in jots) Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val late = j.ok == null && now - j.sentAt > Jots.PATIENCE
                Column(Modifier.weight(1f)) {
                    Text(j.text)
                    Text(when {
                        j.ok == true -> j.message
                        j.ok == false -> "Not set. ${j.message}"
                        late -> "Not set yet. Keel hasn't answered, so set it by hand."
                        else -> "Not set yet. Asking Keel…"
                    }, color = if (j.ok == false || late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (j.ok != null || late) TextButton({ Jots.dismiss(this@MainActivity, j.id); tick++ }) { Text("Clear") }
            }
        }
    }

    /** A conditional alarm Keel is waiting on: no time or switch, since it rings only when Keel sees the thing happen. */
    @Composable
    private fun WatchCard(w: Watch) {
        var asking by remember { mutableStateOf(false) }
        if (asking) AlertDialog({ asking = false },
            title = { Text("Cancel this alarm?") },
            text = { Text("\"${w.label}\" won't ring. Keel stops waiting for it.") },
            confirmButton = { TextButton({
                asking = false
                store.watches = Watches.drop(store.watches, w.id)
                store.note("watch_cancel", w.id, w.label)
                store.log("cancelled conditional alarm ${w.id}")
                tick++
            }) { Text("Cancel it") } },
            dismissButton = { TextButton({ asking = false }) { Text("Keep") } })
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(w.label, fontSize = 22.sp)
                    val day = Notes.day(this@MainActivity, w.until).let { if (it == "Today" || it == "Tomorrow") it.lowercase() else it }
                    Text("Rings when it happens, until $day ${Notes.time(this@MainActivity, w.until)}", style = MaterialTheme.typography.bodyMedium)
                }
                TextButton({ asking = true }) { Text("Cancel") }
            }
        }
    }

    @Composable
    private fun AlarmCard(a: Alarm, now: Long) {
        val up = if (a.enabled) Logic.next(a, now, ZoneId.systemDefault()).upBy else null
        Card(Modifier.fillMaxWidth().clickable { draft = a }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val c = LocalContentColor.current.copy(alpha = if (a.enabled) 1f else .55f)
                    val whenText = if (a.days.isEmpty()) up?.let { Notes.day(this@MainActivity, it) } ?: "Off" else Logic.dayNames(a.days)
                    Text(if (a.one) clock(a) else "${clock(a, Logic.LAST * a.gapSec)} – ${clock(a)}", fontSize = 36.sp, color = c)
                    Text(listOf(a.label, whenText).filter { it.isNotBlank() }.joinToString(" · "), color = c)
                    Text(if (a.one) Sounds.describe(a) else "Three stages, ${a.gapSec / 60} min apart", color = c, style = MaterialTheme.typography.bodyMedium)
                    val skips = a.skip.filter { it >= LocalDate.now().toEpochDay() }.sorted().map(LocalDate::ofEpochDay)
                    if (a.days.isNotEmpty() && a.pause > LocalDate.now().toEpochDay())
                        Text("Paused until ${dayText(a.pause)}", color = MaterialTheme.colorScheme.error)
                    if (skips.isNotEmpty()) Text("Skipping " + skips.joinToString {
                        "${it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${it.dayOfMonth}" }, color = c)
                    if (a.enabled && a.days.isNotEmpty()) {
                        fun set(x: Alarm, why: String) { Scheduler.save(this@MainActivity, x, why); tick++ }
                        val flat = Modifier.offset(x = (-12).dp)
                        if (a.pause > LocalDate.now().toEpochDay()) TextButton({ set(a.copy(pause = 0), "resumed ${a.id}") }, flat) { Text("Resume now") }
                        else if (skips.isNotEmpty()) TextButton({ set(a.copy(skip = emptySet()), "unskipped ${a.id}") }, flat) { Text("Don't skip") }
                        else if (up != null) TextButton({ Scheduler.skipNext(this@MainActivity, a.id); tick++ }, flat) { Text("Skip ${Notes.day(this@MainActivity, up).replaceFirstChar { if (it == 'T') 't' else it }}") }
                    }
                }
                Switch(a.enabled, { on ->
                    if (on && Logic.next(a.copy(handled = System.currentTimeMillis()), System.currentTimeMillis(), ZoneId.systemDefault()).upBy == null) draft = a.copy(at = 0, date = 0)      // its moment has passed: pick a new time
                    else Scheduler.save(this@MainActivity, a.copy(enabled = on), if (on) "on" else "off")
                    tick++
                })
            }
        }
    }

    @Composable
    private fun Editor(a0: Alarm) {
        val known = remember { store.alarm(a0.id) != null }
        val time = rememberTimePickerState(a0.hour, a0.minute, DateFormat.is24HourFormat(this))
        var label by remember { mutableStateOf(a0.label) }
        var days by remember { mutableStateOf(a0.days) }
        var date by remember { mutableLongStateOf(a0.date) }
        var dating by remember { mutableStateOf(false) }
        var gap by remember { mutableIntStateOf(a0.gapSec) }
        var one by remember { mutableStateOf(a0.one) }
        var sounds by remember { mutableStateOf(a0.sounds) }
        var vibrate by remember { mutableStateOf(a0.vibrate) }
        var snooze by remember { mutableIntStateOf(a0.snoozeMin) }
        var choosing by remember { mutableStateOf<Int?>(null) }
        DisposableEffect(Unit) { soundNote = ""; onDispose { picked = null; preview.stop() } }
        // A commitment's fixed instant stays only while its time is untouched.
        val keepsAt = a0.at > 0 && time.hour == a0.hour && time.minute == a0.minute && days.isEmpty() && date == 0L
        val a = a0.copy(
            label = label.trim(), hour = time.hour, minute = time.minute, days = days, gapSec = gap, enabled = true,
            date = if (days.isEmpty()) date else 0, one = one, sounds = sounds, vibrate = vibrate, snoozeMin = snooze,
            at = if (keepsAt) a0.at else 0, skip = if (days == a0.days) a0.skip else emptySet())
        val gone = Logic.next(a.copy(handled = System.currentTimeMillis()), System.currentTimeMillis(), ZoneId.systemDefault()).upBy == null
        if (dating) DayDialog("Set", { date = it; days = emptySet() }) { dating = false }
        choosing?.let { i ->
            SoundDialog(a.sound(i), { k -> sounds = List(3) { if (it == i) k else a.sound(it) } }) { choosing = null }
        }
        Scaffold(topBar = {
            TopAppBar({ Text(if (known) "Edit alarm" else "New alarm") },
                navigationIcon = { TextButton({ draft = null }) { Text("Cancel") } },
                actions = {
                    TextButton({ Scheduler.save(this@MainActivity, a, "saved"); store.template = a; draft = null; tick++ }, enabled = !gone) { Text("Save", fontWeight = FontWeight.Bold) }
                })
        }) { p ->
            Column(
                Modifier.fillMaxSize().padding(p).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text("Up by", style = MaterialTheme.typography.titleMedium)
                TimePicker(time, Modifier.align(Alignment.CenterHorizontally))
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(one, { one = true }, { Text("One sound") })
                        FilterChip(!one, { one = false }, { Text("Three stages") })
                    }
                    for (i in (if (one) Logic.LAST else 0)..Logic.LAST)
                        Row(Modifier.fillMaxWidth().clickable { choosing = i }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (one) "Sound" else clock(a, (Logic.LAST - i) * gap), Modifier.weight(1f))
                            Text(Sounds.name(a.sound(i)), color = MaterialTheme.colorScheme.primary)
                        }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Vibrate", Modifier.weight(1f)); Switch(vibrate, { vibrate = it })
                    }
                    if (a.sound(Logic.LAST) == Sounds.SILENT && !vibrate)
                        Text("This alarm only lights up the screen. It won't wake you.", color = MaterialTheme.colorScheme.error)
                    if (soundNote.isNotEmpty()) Text(soundNote, color = MaterialTheme.colorScheme.error)
                }
                Column {
                    Text("Repeat", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (d in 1..7) FilterChip(d in days, { days = if (d in days) days - d else days + d; date = 0 }, { Text(Logic.dayNames(setOf(d))) })
                        FilterChip(date > 0 && days.isEmpty(), { if (date > 0) date = 0 else dating = true }, { Text(if (date > 0) "Once, ${dayText(date)}" else "Pick a date") })
                    }
                    if (gone) Text("That time has already passed.", color = MaterialTheme.colorScheme.error)
                }
                if (!one) Column {
                    Text("Minutes between stages", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (m in listOf(5, 10, 15, 20)) FilterChip(gap == m * 60, { gap = m * 60 }, { Text("$m") })
                    }
                }
                Column {
                    Text(if (one) "Snooze minutes" else "Snooze minutes, last stage", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (n in listOf(5, 10, 15, 20)) FilterChip(snooze == n, { snooze = n }, { Text("$n") })
                    }
                }
                OutlinedTextField(label, { label = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Label") }, singleLine = true)
                if (known) TextButton({ Scheduler.delete(this@MainActivity, a0.id, "deleted"); draft = null; tick++ }) {
                    Text("Delete alarm", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    private fun dayText(d: Long) = LocalDate.ofEpochDay(d).let {
        "${it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())}, ${it.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${it.dayOfMonth}" }

    /** Picks a day from today on. The calendar works in UTC midnights, which are epoch days exactly. */
    @Composable
    private fun DayDialog(ok: String, pick: (Long) -> Unit, close: () -> Unit) {
        val today = LocalDate.now().toEpochDay()
        val st = rememberDatePickerState(selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis / 86_400_000L >= today
        })
        DatePickerDialog(close, confirmButton = {
            TextButton({ st.selectedDateMillis?.let { pick(it / 86_400_000L) }; close() }, enabled = st.selectedDateMillis != null) { Text(ok) }
        }, dismissButton = { TextButton(close) { Text("Cancel") } }) { DatePicker(st) }
    }

    /** Tapping a sound picks it and plays it, so choosing never means guessing. */
    @Composable
    private fun SoundDialog(now: String, pick: (String) -> Unit, close: () -> Unit) {
        val shut = { preview.stop(); close() }
        fun elsewhere(open: () -> Unit) { picked = pick; shut(); soundNote = ""; runCatching(open).onFailure { soundNote = "No app on this phone can pick that." } }
        AlertDialog(shut, confirmButton = { TextButton(shut) { Text("Done") } }, title = { Text("Sound") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val own = if (now.startsWith("file:")) listOf(now) else emptyList()
                for (k in own + Sounds.BUILT_IN.keys + Sounds.SILENT)
                    Row(Modifier.fillMaxWidth().clickable { pick(k); preview.play(k) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(k == now, null, Modifier.padding(end = 12.dp, top = 12.dp, bottom = 12.dp)); Text(Sounds.name(k))
                    }
                TextButton({ elsewhere { pickTone.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false).putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)) } }) { Text("Phone's alarm sounds…") }
                TextButton({ elsewhere { pickFile.launch(arrayOf("audio/*")) } }) { Text("Audio file…") }
            }
        })
    }

    @Composable
    private fun SettingsPage(back: () -> Unit, history: () -> Unit) = Page("Settings", back) { p ->
        var vol by remember { mutableFloatStateOf(store.volume.toFloat()) }
        val title = MaterialTheme.typography.titleMedium
        Column(
            Modifier.fillMaxSize().padding(p).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column {
                Text("Loudest volume: ${vol.toInt()}%", style = title)
                Slider(vol, { vol = it }, valueRange = 40f..100f, onValueChangeFinished = { store.volume = vol.toInt() })
                Text("The last stage reaches this. Earlier stages stay quieter. Your phone's own alarm volume comes back afterwards.")
            }
            Column {
                Text("Test", style = title)
                Text("Runs all three stages in under a minute: in 10, 30 and 50 seconds. Lock your phone after tapping.")
                Button({ test() }) { Text("Start test alarm") }
            }
            Column {
                var pausing by remember { mutableStateOf(false) }
                val repeating = remember(tick) { store.alarms.filter { it.enabled && it.days.isNotEmpty() } }
                Text("Pause", style = title)
                Text("Quiets every repeating alarm until the day you pick. They ring again that day. One-time alarms still ring.")
                Button({ pausing = true }, enabled = repeating.isNotEmpty()) { Text(if (repeating.isEmpty()) "No repeating alarms" else "Pause until…") }
                if (pausing) DayDialog("Pause", { d -> repeating.forEach { Scheduler.save(this@MainActivity, it.copy(pause = d), "paused ${it.id}") }; tick++; back() }) { pausing = false }
            }
            Column {
                Text("Quick settings", style = title)
                Text("A button in your swipe-down panel that shows your next alarm and opens this app.")
                Button({ addTile() }) { Text("Add button") }
            }
            TextButton(history) { Text("History") }
            Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
        }
    }

    private companion object {
        val DARK = darkColorScheme(primary = Color(0xFFFFB27A), onPrimary = Color(0xFF4A2300), primaryContainer = Color(0xFF6A3A12),
            onPrimaryContainer = Color(0xFFFFDCC2), secondaryContainer = Color(0xFF5A4232), onSecondaryContainer = Color(0xFFFFDCC2))
        val LIGHT = lightColorScheme(primary = Color(0xFFA84E00), primaryContainer = Color(0xFFFFDCC2), onPrimaryContainer = Color(0xFF351000),
            secondaryContainer = Color(0xFFFFDCC2), onSecondaryContainer = Color(0xFF351000))
    }
}
