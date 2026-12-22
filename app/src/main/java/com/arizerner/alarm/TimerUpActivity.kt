package com.arizerner.alarm

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** "Time's up", over the lock screen: each timer that's up with its overtime, Stop and +1 min. */
class TimerUpActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        TimerService.onChange = { tick++ }
        setContent {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) { while (true) { delay(250); now = System.currentTimeMillis() } }
            val up = remember(tick, now / 500) { Timers.all(this).filter { it.state == TimerLogic.RING } }
            LaunchedEffect(up.isEmpty()) { if (up.isEmpty()) finishAndRemoveTask() }
            Column(
                Modifier.fillMaxSize().background(Color(0xFF0B0A18)).safeDrawingPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            ) {
                Text("Time's up", color = Color(0xFFFFB27A), fontSize = 22.sp)
                for (t in up.take(4)) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(Timers.title(t), color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center)
                    Timers.sub(t)?.let { Text(it, color = Color.White.copy(alpha = .7f), fontSize = 15.sp, textAlign = TextAlign.Center) }
                    Text(TimerLogic.text(TimerLogic.left(t, now)), color = Color.White, fontSize = if (up.size > 1) 44.sp else 72.sp, fontWeight = FontWeight.Light)
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        OutlinedButton({ Timers.act(this@TimerUpActivity, t.id, "add"); tick++ }, Modifier.height(64.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)) { Text("+1 min", fontSize = 18.sp) }
                        Button({ Timers.act(this@TimerUpActivity, t.id, "stop"); tick++ }, Modifier.height(64.dp).widthIn(min = 140.dp),
                            colors = ButtonDefaults.buttonColors(Color(0xFFFFB27A), Color(0xFF4A2300))) { Text("Stop", fontSize = 20.sp) }
                    }
                    Timers.openIntent(t)?.let { i -> TextButton({ openOver(i) }) { Text(Timers.openLabel(t), color = Color(0xFFFFB27A), fontSize = 16.sp) } }
                }
                if (up.size > 4) Text("and ${up.size - 4} more", color = Color.White)
            }
        }
    }

    /** Opens the recipe, asking to unlock first if the phone is locked; the timer keeps ringing until Stop. */
    private fun openOver(i: android.content.Intent) {
        val km = getSystemService(android.app.KeyguardManager::class.java)
        if (!km.isKeyguardLocked) { runCatching { startActivity(i) }; return }
        km.requestDismissKeyguard(this, object : android.app.KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { runCatching { startActivity(i) } }
        })
    }

    override fun onResume() { super.onResume(); showing = true }
    override fun onPause() { showing = false; super.onPause() }
    override fun onDestroy() { if (TimerService.onChange != null) TimerService.onChange = null; super.onDestroy() }
    companion object { @Volatile var showing = false }
}

/**
 * Android's standard "set a timer" request (AlarmClock.ACTION_SET_TIMER), from an assistant or another app, as the Clock app
 * handles it: with a length it starts one at once; without SKIP_UI it also shows the timers; without a length, the keypad.
 */
class SetTimerActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        runCatching {
            val secs = intent.getIntExtra(AlarmClock.EXTRA_LENGTH, -1)
            val skip = intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false)
            if (secs in 1..86_400) {
                val t = Timers.start(this, secs * 1000L, intent.getStringExtra(AlarmClock.EXTRA_MESSAGE).orEmpty(), "app", once = skip)
                if (skip) setResult(RESULT_OK, Intent().putExtra("id", t.id))
            }
            if (!skip || secs !in 1..86_400) startActivity(Intent(this, MainActivity::class.java).putExtra("tab", 1)
                .putExtra("keypad", secs !in 1..86_400).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Store(this).log("set-timer request: $it") }
        finish()
    }
}
