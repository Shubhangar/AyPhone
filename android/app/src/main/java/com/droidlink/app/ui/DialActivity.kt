package com.droidlink.app.ui

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.droidlink.app.link.Link
import com.droidlink.app.link.msg
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** What the Mac says the dial does now (see Dial.swift). */
object MacDial {
    data class Mode(val key: String, val title: String, val app: String?, val press: String?, val degreesPerStep: Double)
    val mode = MutableStateFlow(Mode("scroll", "Scroll", null, null, 3.0))
}

/**
 * The phone as a dial: lay it flat and turn it, or turn the knob with a finger. Every
 * `degreesPerStep` sends a step to the Mac and ticks; tapping the middle plays or pauses.
 */
class DialActivity : ComponentActivity(), SensorEventListener {
    private var lastYaw: Double? = null
    private val pending = mutableFloatStateOf(0f)
    /** The knob's drawn angle (degrees), from the phone's turning and the finger alike. */
    private val angle = mutableFloatStateOf(0f)
    private var flat by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AyPhoneTheme {
                Box(Modifier.fillMaxSize().background(BackdropBrush)) {
                    DialScreen(::finish, angle.floatValue, flat, ::turn, ::press)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val sensors = getSystemService(SensorManager::class.java)
        sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onPause() {
        super.onPause()
        getSystemService(SensorManager::class.java).unregisterListener(this)
        lastYaw = null
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        val r = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(r, event.values)
        // r[8] is how much the screen faces up: only a phone lying flat turns the dial.
        flat = r[8] > 0.9f
        if (!flat) { lastYaw = null; return }
        val yaw = Math.toDegrees(atan2(r[1].toDouble(), r[4].toDouble()))
        val previous = lastYaw
        lastYaw = yaw
        if (previous == null) return
        var delta = yaw - previous
        if (delta > 180) delta -= 360
        if (delta < -180) delta += 360
        // Turning the phone clockwise (seen from above) turns the dial clockwise.
        turn(-delta.toFloat())
    }

    /** `degrees` of turn (positive clockwise): whole steps go to the Mac, each with a tick. */
    private fun turn(degrees: Float) {
        angle.floatValue += degrees
        val per = MacDial.mode.value.degreesPerStep.toFloat()
        pending.floatValue += degrees
        val steps = (pending.floatValue / per).toInt()
        if (steps == 0) return
        pending.floatValue -= steps * per
        Link.send(msg("dial").put("action", "turn").put("x", steps))
        tick()
    }

    private fun press() {
        if (MacDial.mode.value.press == null) return
        Link.send(msg("dial").put("action", "press"))
        tick()
    }

    private fun tick() {
        try {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } catch (_: Exception) {}
    }
}

@Composable
private fun DialScreen(close: () -> Unit, angle: Float, flat: Boolean, turn: (Float) -> Unit, press: () -> Unit) {
    val mode by MacDial.mode.collectAsStateWithLifecycle()
    val state by Link.state.collectAsStateWithLifecycle()
    val connected = state == Link.State.Connected

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Text("Dial", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
        }
        Spacer(Modifier.height(24.dp))
        Text(if (connected) mode.title else "Not connected", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White)
        Text(
            if (!connected) "Connect to your Mac to use the dial" else mode.app?.let { "in $it" } ?: "on your Mac",
            style = MaterialTheme.typography.bodyLarge, color = Secondary
        )
        Spacer(Modifier.weight(1f))

        // The knob: drag around it with a finger, or turn the phone lying flat.
        Box(
            Modifier.fillMaxWidth(0.86f).aspectRatio(1f)
                .pointerInput(Unit) {
                    var last: Float? = null
                    detectDragGestures(
                        onDragStart = { p -> last = Math.toDegrees(atan2((p.y - size.height / 2f).toDouble(), (p.x - size.width / 2f).toDouble())).toFloat() },
                        onDragEnd = { last = null },
                    ) { change, _ ->
                        val p = change.position
                        val now = Math.toDegrees(atan2((p.y - size.height / 2f).toDouble(), (p.x - size.width / 2f).toDouble())).toFloat()
                        last?.let { before ->
                            var d = now - before
                            if (d > 180) d -= 360
                            if (d < -180) d += 360
                            turn(d)
                        }
                        last = now
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { p ->
                        val dx = p.x - size.width / 2f
                        val dy = p.y - size.height / 2f
                        if (dx * dx + dy * dy < (size.width * 0.22f) * (size.width * 0.22f)) press()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = size.minDimension / 2
                drawCircle(Brush.radialGradient(listOf(Color(0xFF2A2547), Color(0xFF15122A)), c, r), r, c)
                drawCircle(Color.White.copy(alpha = 0.12f), r, c, style = Stroke(2.dp.toPx()))
                rotate(angle, c) {
                    // Notches around the edge, and one bright marker to see it turn.
                    for (i in 0 until 48) {
                        val a = (i * 7.5 - 90) * PI / 180
                        val outer = Offset(c.x + (r - 10.dp.toPx()) * cos(a).toFloat(), c.y + (r - 10.dp.toPx()) * sin(a).toFloat())
                        val inner = Offset(c.x + (r - (if (i % 4 == 0) 26 else 18).dp.toPx()) * cos(a).toFloat(), c.y + (r - (if (i % 4 == 0) 26 else 18).dp.toPx()) * sin(a).toFloat())
                        drawLine(Color.White.copy(alpha = if (i % 4 == 0) 0.5f else 0.2f), inner, outer, 2.dp.toPx(), StrokeCap.Round)
                    }
                    drawCircle(Cyan, 9.dp.toPx(), Offset(c.x, c.y - r + 42.dp.toPx()))
                }
                drawCircle(Indigo.copy(alpha = 0.35f), r * 0.22f, c)
            }
            mode.press?.let {
                Text(it, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 8.dp))
            }
        }
        Spacer(Modifier.weight(1f))
        Text(
            if (flat) "Turn the phone on the desk, or the knob with your finger."
            else "Lay the phone flat and turn it like a knob, or turn the knob with your finger.",
            style = MaterialTheme.typography.bodyMedium, color = Secondary, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Figma: zoom · Keynote, PowerPoint: slides · Video: skip · Music: volume · Otherwise: scroll",
            style = MaterialTheme.typography.bodySmall, color = Secondary.copy(alpha = 0.7f), textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(12.dp))
    }
}
