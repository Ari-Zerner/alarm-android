package com.arizerner.alarm

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** The ringing screen. It stays up, brightening like a sunrise, through the quiet between unanswered stages. */
class RingActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))      // light icons: the sky is never pale up there
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val store = Store(this)
        RingService.onChange = { tick++ }
        RingService.onClose = { finishAndRemoveTask() }
        if (store.session == null) return finishAndRemoveTask()
        setContent {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
            val s = remember(tick, now / 5000) { store.session }
            val a = remember(tick) { s?.let { store.alarm(it.alarmId) } }
            LaunchedEffect(s == null) { if (s == null) finishAndRemoveTask() }
            if (s != null) {
                val start = s.upBy - Logic.LAST * (a?.gapSec ?: 900) * 1000L
                val f = if (s.stage == Logic.LAST) 1f else ((now - start).toFloat() / (s.upBy - start)).coerceIn(0f, 1f)
                LaunchedEffect((f * 100).toInt()) {
                    window.attributes = window.attributes.apply { screenBrightness = .03f + .97f * f * f }
                }
                Screen(a, s, f, now)
            }
            BackHandler { }                                  // only the buttons answer an alarm
        }
    }

    override fun onResume() { super.onResume(); showing = true }
    override fun onPause() { showing = false; super.onPause() }
    companion object { @Volatile var showing = false }

    override fun onDestroy() {
        RingService.onChange = null
        RingService.onClose = null
        super.onDestroy()
    }

    /** A half-asleep squeeze mustn't turn the alarm down. */
    override fun onKeyDown(code: Int, e: KeyEvent?) =
        code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP || super.onKeyDown(code, e)

    @Composable
    private fun Screen(a: Alarm?, s: Session, f: Float, now: Long) {
        val ctx = this@RingActivity
        val sky = listOf(
            lerp(Color(0xFF05060F), Color(0xFF3B6EA8), f),
            lerp(Color(0xFF0B0A18), Color(0xFFE88A4A), f),
            lerp(Color(0xFF1C0E14), Color(0xFFFFD48A), f))
        Column(
            Modifier.fillMaxSize().background(Brush.verticalGradient(sky)).safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Text(Notes.time(ctx, now), color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.Light, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(a?.label?.ifBlank { null } ?: "Good morning", color = Color.White, fontSize = 22.sp, textAlign = TextAlign.Center)
            Text("Up by ${Notes.time(ctx, s.upBy)}", color = Color.White.copy(alpha = .85f), fontSize = 17.sp)
            Spacer(Modifier.weight(1.4f))
            Button(
                { RingService.snooze(ctx) }, Modifier.fillMaxWidth().height(96.dp),
                colors = ButtonDefaults.buttonColors(Color(0xCC101018), Color.White),
            ) { Text(Notes.snoozeText(ctx, a, s), fontSize = 22.sp) }
            Spacer(Modifier.height(28.dp))
            OutlinedButton(
                { RingService.imUp(ctx, "I'm up") }, Modifier.fillMaxWidth().height(64.dp),
                colors = ButtonDefaults.outlinedButtonColors(Color(0x55101018), Color.White),
            ) { Text("I'm up", fontSize = 20.sp) }
        }
    }
}
