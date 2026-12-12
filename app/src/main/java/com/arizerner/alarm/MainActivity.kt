@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.arizerner.alarm

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spotify.android.appremote.api.SpotifyAppRemote
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private class Problem(val what: String, val fix: String, val go: () -> Unit)

    private val store by lazy { Store(this) }
    private var tick by mutableIntStateOf(0)
    private var draft by mutableStateOf<Alarm?>(null)
    private var spotifyNote by mutableStateOf("")
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        tick++
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        Scheduler.rearm(this, "opened")
        take(intent)
        setContent { MaterialTheme(if (isSystemInDarkTheme()) DARK else LIGHT) { App() } }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }
    override fun onResume() { super.onResume(); tick++ }

    private fun take(i: Intent?) {
        val s = i?.getStringExtra("draft") ?: return
        draft = runCatching { Store.read(JSONObject(s)) }.getOrNull()
        i.removeExtra("draft")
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

    private fun connectSpotify() {
        spotifyNote = "Connecting…"
        Spotify.connect(this, true) { r, err ->
            if (r != null) store.spotify = true
            spotifyNote = if (r != null) "Connected" else "Couldn't connect. The built-in alarm plays instead."
            store.log("Spotify setup: ${err ?: "ok"}")
            r?.let { SpotifyAppRemote.disconnect(it) }
            tick++
        }
    }

    private fun test() {
        Scheduler.save(this, Alarm(Scheduler.TEST, "Test alarm", at = System.currentTimeMillis() + 50_000, gapSec = 20), "test")
        tick++
    }

    private fun day(t: Long): String {
        val d = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()
        return when (d.toEpochDay() - LocalDate.now().toEpochDay()) {
            0L -> "Today"
            1L -> "Tomorrow"
            in 2L..6L -> d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
            else -> DateFormat.getMediumDateFormat(this).format(Date(t))
        }
    }

    private fun clock(a: Alarm, minusSec: Int = 0): String {
        val t = if (a.at > 0) a.at
            else LocalDate.now().atTime(a.hour, a.minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return Notes.time(this, t - minusSec * 1000L)
    }

    @Composable
    private fun App() {
        var page by remember { mutableStateOf("list") }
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
            else -> ListPage { page = "settings" }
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
        val bad = remember(tick, now) { problems() }
        Scaffold(
            topBar = { TopAppBar({ Text("Alarms") }, actions = { TextButton(settings) { Text("Settings") } }) },
            floatingActionButton = { ExtendedFloatingActionButton({ draft = Alarm(newId()) }) { Text("New alarm") } },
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
                            "First sound: ${day(first)} at ${Notes.time(this@MainActivity, first)}, in $wait"
                        },
                        Modifier.padding(4.dp), style = MaterialTheme.typography.titleMedium)
                }
                if (Jots.available(this@MainActivity)) item { AskKeel(now) }
                items(alarms, key = { it.id }) { AlarmCard(it, now) }
            }
        }
    }

    @Composable
    private fun AskKeel(now: Long) {
        var text by rememberSaveable { mutableStateOf("") }
        val jots = remember(tick, now) { store.jots.filter { now - it.sentAt < 12 * 3600_000L }.takeLast(3) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(text, { text = it.take(500) }, Modifier.fillMaxWidth(), label = { Text("Ask Keel") },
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

    @Composable
    private fun AlarmCard(a: Alarm, now: Long) {
        val up = if (a.enabled) Logic.next(a, now, ZoneId.systemDefault()).upBy else null
        Card(Modifier.fillMaxWidth().clickable { draft = a }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val c = LocalContentColor.current.copy(alpha = if (a.enabled) 1f else .55f)
                    val whenText = if (a.days.isEmpty()) up?.let(::day) ?: "Off" else Logic.dayNames(a.days)
                    Text(clock(a), fontSize = 36.sp, color = c)
                    Text(listOf(a.label, whenText).filter { it.isNotBlank() }.joinToString(" · "), color = c)
                    Text("Starts gently at ${clock(a, 2 * a.gapSec)}", color = c, style = MaterialTheme.typography.bodyMedium)
                    val skips = a.skip.filter { it >= LocalDate.now().toEpochDay() }.sorted().map(LocalDate::ofEpochDay)
                    if (skips.isNotEmpty()) Text("Skipping " + skips.joinToString {
                        "${it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${it.dayOfMonth}" }, color = c)
                }
                Switch(a.enabled, { on ->
                    if (on && a.at in 1..System.currentTimeMillis()) draft = a.copy(at = 0)      // its moment has passed: pick a new time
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
        var gap by remember { mutableIntStateOf(a0.gapSec) }
        // A commitment's fixed instant stays only while its time is untouched.
        val keepsAt = a0.at > 0 && time.hour == a0.hour && time.minute == a0.minute && days.isEmpty()
        val a = a0.copy(
            label = label.trim(), hour = time.hour, minute = time.minute, days = days, gapSec = gap, enabled = true,
            at = if (keepsAt) a0.at else 0, skip = if (days == a0.days) a0.skip else emptySet())
        Scaffold(topBar = {
            TopAppBar({ Text(if (known) "Edit alarm" else "New alarm") },
                navigationIcon = { TextButton({ draft = null }) { Text("Cancel") } },
                actions = {
                    TextButton({ Scheduler.save(this@MainActivity, a, "saved"); draft = null; tick++ }) { Text("Save", fontWeight = FontWeight.Bold) }
                })
        }) { p ->
            Column(
                Modifier.fillMaxSize().padding(p).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text("Up by", style = MaterialTheme.typography.titleMedium)
                TimePicker(time, Modifier.align(Alignment.CenterHorizontally))
                Text("Gentle at ${clock(a, 2 * gap)}, clearer at ${clock(a, gap)}, then ${if (store.spotify) "a song" else "the loud alarm"} at ${clock(a)}.")
                Column {
                    Text("Repeat", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (d in 1..7) FilterChip(d in days, { days = if (d in days) days - d else days + d }, { Text(Logic.dayNames(setOf(d))) })
                    }
                }
                Column {
                    Text("Minutes between stages", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (m in listOf(5, 10, 15, 20)) FilterChip(gap == m * 60, { gap = m * 60 }, { Text("$m") })
                    }
                }
                OutlinedTextField(label, { label = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Label") }, singleLine = true)
                if (known) TextButton({ Scheduler.delete(this@MainActivity, a0.id, "deleted"); draft = null; tick++ }) {
                    Text("Delete alarm", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    @Composable
    private fun SettingsPage(back: () -> Unit, history: () -> Unit) = Page("Settings", back) { p ->
        var vol by remember { mutableFloatStateOf(store.volume.toFloat()) }
        val on = remember(tick) { store.spotify }
        val title = MaterialTheme.typography.titleMedium
        Column(
            Modifier.fillMaxSize().padding(p).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column {
                Text("Last stage", style = title)
                Text(if (on) "A random song from Everyday Shuffle. If Spotify isn't playing within 8 seconds, the built-in alarm rings."
                    else "The built-in loud alarm. Connect Spotify to wake up to a random song from Everyday Shuffle.")
                if (spotifyNote.isNotEmpty()) Text(spotifyNote, color = MaterialTheme.colorScheme.primary)
                Row {
                    if (Spotify.installed(this@MainActivity)) Button({ connectSpotify() }) { Text(if (on) "Reconnect Spotify" else "Connect Spotify") }
                    else Text("Spotify isn't installed on this phone.")
                    if (on) TextButton({ store.spotify = false; spotifyNote = ""; tick++ }) { Text("Use built-in alarm") }
                }
            }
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
