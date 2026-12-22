@file:OptIn(ExperimentalMaterial3Api::class)

package com.arizerner.alarm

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Steady digits, so a running time doesn't jitter sideways. */
private val digits @Composable get() = LocalTextStyle.current.merge(TextStyle(fontFeatureSettings = "tnum"))

/** Timers, like the Clock app's: the keypad when there are none (or Add timer), otherwise a card per timer. */
@Composable
fun TimerPage(request: Boolean?, done: () -> Unit) {
    val c = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(250); now = System.currentTimeMillis() } }
    val timers = remember(tick, now) { Timers.all(c) }
    var adding by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(request) { request?.let { adding = it; done() } }
    fun act(id: String, a: String) { Timers.act(c, id, a); tick++ }
    if (timers.isEmpty() || adding) return Keypad(if (timers.isEmpty()) null else ({ adding = false })) { ms, label ->
        Timers.start(c, ms, label, "alarm", once = false); adding = false; tick++
    }
    Scaffold(
        topBar = { TopAppBar({ Text("Timers") }) },
        floatingActionButton = { ExtendedFloatingActionButton({ adding = true }) { Text("Add timer") } },
    ) { p ->
        LazyColumn(
            Modifier.fillMaxSize().padding(p), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { items(timers, key = { it.id }) { TimerCard(it, now, ::act) } }
    }
}

@Composable
private fun TimerCard(t: Timer, now: Long, act: (String, String) -> Unit) {
    val ring = t.state == TimerLogic.RING
    val cs = MaterialTheme.colorScheme
    Card(Modifier.fillMaxWidth(), colors = if (ring) CardDefaults.cardColors(cs.primaryContainer) else CardDefaults.cardColors()) {
        Column(Modifier.padding(16.dp, 8.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    // The recipes app's labels are "Simmer · Beef stroganoff, step 5": the name, then the recipe smaller.
                    Text(Timers.title(t), style = MaterialTheme.typography.titleMedium)
                    Timers.sub(t)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = .7f)) }
                    Text(if (ring) "Time's up" else "${TimerLogic.text(t.length)} timer", style = MaterialTheme.typography.bodyMedium)
                }
                val c = androidx.compose.ui.platform.LocalContext.current
                Timers.openIntent(t)?.let { i -> TextButton({ runCatching { c.startActivity(i) } }) { Text(Timers.openLabel(t)) } }
                TextButton({ act(t.id, "cancel") }) { Text("Delete") }
            }
            Text(TimerLogic.text(TimerLogic.left(t, now)), fontSize = 56.sp, fontWeight = FontWeight.Light, style = digits,
                color = if (t.state == TimerLogic.PAUSE) LocalContentColor.current.copy(alpha = .6f) else LocalContentColor.current)
            LinearProgressIndicator({ TimerLogic.progress(t, now) }, Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (t.state) {
                    TimerLogic.RUN -> Button({ act(t.id, "pause") }) { Text("Pause") }
                    TimerLogic.PAUSE -> Button({ act(t.id, "resume") }) { Text(if (TimerLogic.atStart(t)) "Start" else "Resume") }
                    else -> Button({ act(t.id, "stop") }) { Text("Stop") }
                }
                OutlinedButton({ act(t.id, "add") }) { Text("+1:00") }
                if (t.state != TimerLogic.RING && !TimerLogic.atStart(t)) OutlinedButton({ act(t.id, "reset") }) { Text("Reset") }
            }
        }
    }
}

/** Digits shift in from the right: 1, 3, 0 is 1 min 30 s. */
@Composable
private fun Keypad(cancel: (() -> Unit)?, start: (Long, String) -> Unit) {
    var keys by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    val on = MaterialTheme.colorScheme.primary
    val off = LocalContentColor.current.copy(alpha = .45f)
    Scaffold(topBar = {
        TopAppBar({ Text("Timer") }, navigationIcon = { if (cancel != null) TextButton(cancel) { Text("Cancel") } })
    }) { p ->
        Column(
            Modifier.fillMaxSize().padding(p).verticalScroll(rememberScrollState()).padding(20.dp, 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val parts = TimerLogic.keypadParts(keys)
            Text(buildAnnotatedString {
                fun lit(pos: Int) = SpanStyle(color = if (pos >= 6 - keys.length) on else off)
                for ((i, u) in listOf("h", "m", "s").withIndex()) {
                    withStyle(lit(2 * i)) { append(parts[i][0]) }
                    withStyle(lit(2 * i + 1)) { append(parts[i][1]) }
                    withStyle(lit(2 * i + 1).copy(fontSize = 22.sp)) { append(u) }
                    if (i < 2) append(" ")
                }
            }, fontSize = 52.sp, style = digits, modifier = Modifier.semantics { contentDescription = "Timer length" })
            OutlinedTextField(label, { label = it.take(140) }, Modifier.fillMaxWidth(), label = { Text("Label") }, singleLine = true)
            for (row in listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("00", "0", "back")))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (k in row) FilledTonalButton({ keys = TimerLogic.key(keys, k) }, Modifier.size(84.dp, 60.dp),
                        enabled = k != "back" || keys.isNotEmpty()) {
                        if (k == "back") Text("⌫", fontSize = 24.sp, modifier = Modifier.semantics { contentDescription = "Delete digit" })
                        else Text(k, fontSize = 26.sp)
                    }
                }
            Button({ start(TimerLogic.keyed(keys), label) }, Modifier.height(56.dp).widthIn(min = 180.dp), enabled = keys.isNotEmpty()) {
                Text("Start", fontSize = 18.sp)
            }
        }
    }
}

/** The stopwatch: start, pause, lap, reset; centiseconds; laps newest first with each lap's time and the total. */
@Composable
fun StopwatchPage() {
    val c = LocalContext.current
    var sw by remember { mutableStateOf(Timers.stopwatch(c)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sw.running) { while (sw.running) { withFrameMillis { }; now = System.currentTimeMillis() } }
    LaunchedEffect(Unit) { while (true) { delay(500); Timers.stopwatch(c).let { if (it != sw) sw = it } } }    // the notification's buttons
    fun op(o: String) { sw = Timers.sw(c, o); now = System.currentTimeMillis() }
    Scaffold(topBar = { TopAppBar({ Text("Stopwatch") }) }) { p ->
        Column(Modifier.fillMaxSize().padding(p).padding(20.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(24.dp))
            Text(Stopwatch.text(sw.elapsed(now)), fontSize = 64.sp, fontWeight = FontWeight.Light, style = digits)
            if (sw.laps.isNotEmpty()) Text("Lap ${sw.laps.size + 1} · ${Stopwatch.text(sw.currentLap(now))}", style = digits,
                color = LocalContentColor.current.copy(alpha = .7f))
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val big = Modifier.height(60.dp).widthIn(min = 132.dp)
                when {
                    sw.running -> { OutlinedButton({ op("lap") }, big) { Text("Lap", fontSize = 18.sp) }; Button({ op("pause") }, big) { Text("Pause", fontSize = 18.sp) } }
                    sw.elapsed(now) > 0 -> { OutlinedButton({ op("reset") }, big) { Text("Reset", fontSize = 18.sp) }; Button({ op("start") }, big) { Text("Resume", fontSize = 18.sp) } }
                    else -> Button({ op("start") }, big) { Text("Start", fontSize = 18.sp) }
                }
            }
            Spacer(Modifier.height(16.dp))
            val laps = sw.lapTimes()
            if (laps.isNotEmpty()) {
                val dim = LocalContentColor.current.copy(alpha = .6f)
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text("Lap", Modifier.weight(1f), color = dim); Text("Lap time", Modifier.weight(1f), color = dim, textAlign = TextAlign.End)
                    Text("Total", Modifier.weight(1f), color = dim, textAlign = TextAlign.End)
                }
                HorizontalDivider()
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(laps.indices.reversed().toList()) { i ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text("Lap ${i + 1}", Modifier.weight(1f))
                        Text(Stopwatch.text(laps[i]), Modifier.weight(1f), style = digits, textAlign = TextAlign.End)
                        Text(Stopwatch.text(sw.laps[i]), Modifier.weight(1f), style = digits, textAlign = TextAlign.End)
                    }
                }
            }
        }
    }
}
