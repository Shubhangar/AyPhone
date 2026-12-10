package com.droidlink.app.feature

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.droidlink.app.link.Link
import com.droidlink.app.link.msg
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Back tap: double or triple taps on the phone's back, a shake, or flipping it face down, read
 * from the motion sensor and sent to the Mac, whose Gestures rules decide what they do.
 *
 * Listens only while it's switched on here, connected, and some switched-on rule on the Mac uses
 * a gesture (the Mac sends which ones), so the sensor isn't used for nothing; and while the screen
 * is on, or (with "Also with the screen off") while the phone lies flat, as on a table.
 *
 * With the screen off the phone would sleep and the sensor's readings would stop, so AyPhone keeps
 * it awake, but only while it lies flat: in a pocket, bag or hand it lets the phone sleep, and a
 * wake-up tilt sensor (or significant motion) wakes it to look again when it's moved.
 */
object BackTap : SensorEventListener {
    private const val TAG = "AyPhone"
    private const val PREF = "backTap"
    private const val PREF_SCREEN_OFF = "backTapScreenOff"

    /** Gestures the Mac's switched-on rules use ("doubleTap", "tripleTap", "shake", "flip"). */
    @Volatile var wanted: Set<String> = emptySet()

    private var context: Context? = null
    private var listening = false

    fun enabled(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(PREF, false)
    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()
        update(ctx)
    }

    fun screenOff(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(PREF_SCREEN_OFF, false)
    fun setScreenOff(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(PREF_SCREEN_OFF, on).apply()
        update(ctx)
    }

    // ---- Screen off: awake only while lying flat.
    private var wakeLock: PowerManager.WakeLock? = null
    /** Screen off and not lying flat: asleep until the phone is moved. */
    private var resting = false
    private var screenOffMode = false
    private var notFlatSince = 0L
    private var screenOffSince = 0L
    private var watchingMoves = false

    /** Starts or stops listening to fit the current state. Call on any change. */
    @Synchronized
    fun update(ctx: Context) {
        context = ctx.applicationContext
        val interactive = ctx.getSystemService(PowerManager::class.java).isInteractive
        val base = enabled(ctx) && wanted.isNotEmpty() && Link.state.value == Link.State.Connected
        val offMode = base && !interactive && screenOff(ctx)
        if (!offMode) { resting = false; stopWatchingMoves(ctx) }
        val should = base && (interactive || (offMode && !resting))
        if (offMode != screenOffMode) {
            screenOffMode = offMode
            if (offMode) { screenOffSince = SystemClock.elapsedRealtime(); notFlatSince = 0L }
        }
        holdAwake(ctx, should && offMode)
        if (should == listening) return
        val sensors = ctx.getSystemService(SensorManager::class.java)
        if (should) {
            val accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            // 200 Hz: a tap lasts a few hundredths of a second.
            listening = sensors.registerListener(this, accel, 5_000)
            reset()
            say("back tap listening for $wanted" + if (offMode) " (screen off)" else "")
        } else {
            sensors.unregisterListener(this)
            listening = false
            say("back tap stopped" + if (resting) " (screen off, not lying flat)" else "")
        }
    }

    private fun holdAwake(ctx: Context, on: Boolean) {
        if (on && wakeLock?.isHeld != true) {
            wakeLock = ctx.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AyPhone:backTap").apply { setReferenceCounted(false); acquire() }
        } else if (!on && wakeLock?.isHeld == true) {
            wakeLock?.release()
            wakeLock = null
        }
    }

    /** Screen off, lying flat? Checked on every reading; after 3 s not flat, sleeps until moved. */
    private fun checkResting(now: Long) {
        if (!screenOffMode) return
        val g = sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2])
        // Within ~25° of flat, face up or down.
        val flat = g > 5f && abs(gravity[2]) / g > 0.9f
        if (flat) { notFlatSince = 0L; return }
        if (notFlatSince == 0L) notFlatSince = now
        // A few seconds' grace after the screen goes off, for putting the phone down.
        if (now - notFlatSince > 3_000 && now - screenOffSince > 5_000) {
            val ctx = context ?: return
            resting = true
            watchMoves(ctx)
            update(ctx)
        }
    }

    // A wake-up sensor that fires when the phone is moved: the tilt detector (when the average
    // direction of gravity changes by ~35°), else significant motion.
    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = moved()
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    private val motionListener = object : android.hardware.TriggerEventListener() {
        override fun onTrigger(event: android.hardware.TriggerEvent?) { watchingMoves = false; moved() }
    }
    private var tiltSensor: Sensor? = null

    private fun moved() {
        val ctx = context ?: return
        say("back tap: the phone moved; checking whether it lies flat")
        resting = false
        stopWatchingMoves(ctx)
        screenOffSince = SystemClock.elapsedRealtime()
        notFlatSince = 0L
        update(ctx)
    }

    private fun watchMoves(ctx: Context) {
        if (watchingMoves) return
        val sensors = ctx.getSystemService(SensorManager::class.java)
        // 22 is TYPE_TILT_DETECTOR, which the SDK doesn't name.
        tiltSensor = sensors.getDefaultSensor(22, true)
        watchingMoves = tiltSensor?.let { sensors.registerListener(tiltListener, it, SensorManager.SENSOR_DELAY_NORMAL) } == true ||
            sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sensors.requestTriggerSensor(motionListener, it) } == true
    }

    private fun stopWatchingMoves(ctx: Context) {
        if (!watchingMoves) return
        val sensors = ctx.getSystemService(SensorManager::class.java)
        sensors.unregisterListener(tiltListener)
        sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)?.let { sensors.cancelTriggerSensor(motionListener, it) }
        watchingMoves = false
    }

    // ---- Taps: short, sharp jolts through the phone's back, mostly along its Z axis.

    private val gravity = FloatArray(3)
    private var lastPeakAt = 0L
    private var taps = 0
    private var firstTapAt = 0L

    // ---- Picking the phone up jolts it too, but it also turns it. A run of taps is kept only if
    // the phone is at about the same angle (within ~20°) after the taps as just before the first.
    private val history = Array(128) { FloatArray(3) }
    private var historyAt = 0
    // ---- Putting the phone down ends in knocks too, but it was moving just before them. A run
    // counts only if it starts from a still phone: no movement longer than a tap (60 ms) in the
    // half second before, and no turning in the ~0.4 s before.
    private var movingSince = 0L
    private var lastMovedAt = 0L
    private var unsettled = false
    private val reference = FloatArray(3)
    private var moved = false
    /** A finished run of taps, sent once the phone has stayed put for half a second. */
    private var pending: String? = null
    private var pendingAt = 0L
    private val settled = FloatArray(3)
    private var movingSamples = 0

    // ---- Shake: strong back-and-forth movement, a few times in under a second.
    private var shakes = 0
    private var firstShakeAt = 0L
    private var lastShakeSign = 0

    // ---- Flip: face up, then face down and still.
    private var faceUpAt = 0L
    private var faceDownSince = 0L
    private var flipped = false

    private fun reset() {
        taps = 0; shakes = 0; lastZ = Float.NaN; lastJump = 0f; noise = 0.05f; flipped = false; faceDownSince = 0L; pending = null
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---- Test builds only: every reading and every decision, to tune detection against real
    // taps, pick-ups and put-downs. Android/data/com.droidlink.app/files/backtap-raw.csv
    private var recorder: java.io.BufferedWriter? = null
    private var recorded = 0

    private fun record(event: SensorEvent) {
        if (!com.droidlink.app.BuildConfig.DEBUG) return
        val w = recorder ?: run {
            val dir = context?.getExternalFilesDir(null) ?: return
            java.io.File(dir, "backtap-raw.csv").bufferedWriter().also { recorder = it }
        }
        w.write("${event.timestamp / 1_000_000.0},${event.values[0]},${event.values[1]},${event.values[2]}\n")
        if (++recorded % 400 == 0) w.flush()
    }

    private fun say(text: String) {
        Log.i(TAG, text)
        recorder?.apply { write("# ${SystemClock.elapsedRealtimeNanos() / 1_000_000.0} $text\n"); flush() }
    }

    override fun onSensorChanged(event: SensorEvent) {
        // The reading's own time (same clock as elapsedRealtime), so batched readings keep their spacing.
        val now = event.timestamp / 1_000_000
        record(event)
        val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
        // Gravity by a slow low-pass; what's left is the phone's own movement.
        for (i in 0..2) gravity[i] = 0.92f * gravity[i] + 0.08f * event.values[i]
        val hx = x - gravity[0]
        val hy = y - gravity[1]
        val hz = z - gravity[2]

        val strength = sqrt(hx * hx + hy * hy + hz * hz)
        if (strength > 0.8f) {
            if (movingSince == 0L) movingSince = now
            if (now - movingSince >= 60) lastMovedAt = now
        } else movingSince = 0L
        gravity.copyInto(history[historyAt])
        historyAt = (historyAt + 1) % history.size

        checkResting(now)
        if (resting) return
        detectTap(now, z)
        if ("shake" in wanted) detectShake(now, hx, hy, hz)
        if ("flip" in wanted) detectFlip(now, gravity[2])

        // A finished run waits a moment before it's sent (see `pending`).
        pending?.let { gesture ->
            val stillHere = angleCos(reference, gravity) >= 0.94f && angleCos(settled, gravity) >= 0.985f
            if (sqrt(hx * hx + hy * hy + hz * hz) > 1.5f) movingSamples++
            when {
                // Longer movement than a tap (~100 ms at 200 Hz), turning, or more knocks: picked up.
                !stillHere || movingSamples > 20 || taps > 0 -> {
                    pending = null
                    say("back tap: ignored $gesture, the phone was picked up")
                }
                now - pendingAt >= 500 -> { pending = null; fire(gesture) }
            }
        }

        // A run of taps ends after a pause: count them.
        if (taps > 0 && now - lastPeakAt > 600 && pending == null) {
            val count = taps
            taps = 0
            // Compared once the run is over and the reading has settled: during the taps each
            // jolt knocks the angle estimate about, which would reject the taps themselves.
            if (unsettled) {
                say("back tap: ignored $count taps, the phone was moving just before")
                return
            }
            moved = angleCos(reference, gravity) < 0.94f
            if (moved) {
                say("back tap: ignored $count taps, the phone moved")
                return
            }
            val gesture = when (count) { 2 -> "doubleTap"; 3 -> "tripleTap"; else -> return }
            if (gesture !in wanted) return
            // Picking the phone up starts with fingers knocking it while it's still flat, and the
            // turning comes after: so a run is sent only if the phone then stays put for 0.5 s.
            pending = gesture
            pendingAt = now
            gravity.copyInto(settled)
            movingSamples = 0
        }
    }

    // ---- Tuned on a recording of real use (Galaxy S26 Ultra, 10 Dec 2026): in-hand back taps,
    // taps on the desk, using the screen, picking up and putting down. A tap is a kick: the
    // reading jumps between two samples and snaps back. In the hand a tap wobbles the phone at
    // ~5 Hz, which looks like more taps but changes smoothly; screen taps kick the other way.
    private var lastZ = Float.NaN
    private var lastJump = 0f
    private var noise = 0.05f

    private fun detectTap(now: Long, z: Float) {
        if ("doubleTap" !in wanted && "tripleTap" !in wanted) return
        val jump = if (lastZ.isNaN()) 0f else z - lastZ
        lastZ = z
        // The background: typing on the desk or a phone in a moving hand raises it.
        if (abs(jump) < noise * 5) noise = 0.995f * noise + 0.005f * abs(jump)
        // Out and back over two samples counts as one kick, its direction set by the first half
        // (if that's a real part of it, not a wobble before).
        val paired = jump * lastJump < 0 && abs(lastJump) >= 0.3f * abs(jump)
        val kick = if (paired) abs(lastJump) + abs(jump) else abs(jump)
        val towardScreen = if (paired) lastJump > 0 else jump > 0
        lastJump = jump
        // Lying flat with the screen off (on a desk), taps are gentler and may land on either
        // side; otherwise only taps on the back count, since the screen is being used.
        val desk = screenOffMode && isFlat()
        if (kick < (if (desk) maxOf(0.9f, noise * 20) else 2.0f) || !(desk || towardScreen)) return
        if (now - lastPeakAt < 150) return
        if (taps == 0) {
            firstTapAt = now
            // The angle ~200 ms before this tap (200 Hz), before any pick-up began.
            history[(historyAt - 40 + history.size) % history.size].copyInto(reference)
            val earlier = history[historyAt]  // the oldest: ~0.64 s ago
            // Putting the phone down, or it settling after, is followed by knocks within ~1.5 s.
            unsettled = now - lastMovedAt < 1_500 || angleCos(earlier, reference) < 0.995f
        }
        taps++
        lastPeakAt = now
        if (taps > 3 || now - firstTapAt > 1_500) taps = 0
    }

    private fun isFlat(): Boolean {
        val g = sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2])
        return g > 5f && abs(gravity[2]) / g > 0.9f
    }

    /** Cosine of the angle between two gravity readings (1 = same direction). */
    private fun angleCos(a: FloatArray, b: FloatArray): Float {
        val la = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        val lb = sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
        if (la < 1f || lb < 1f) return 0f
        return (a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (la * lb)
    }

    private fun detectShake(now: Long, hx: Float, hy: Float, hz: Float) {
        val strength = sqrt(hx * hx + hy * hy + hz * hz)
        if (strength < 13f) return
        val dominant = if (abs(hx) >= abs(hy)) hx else hy
        val sign = if (dominant > 0) 1 else -1
        if (sign == lastShakeSign) return
        lastShakeSign = sign
        if (shakes == 0 || now - firstShakeAt > 900) { shakes = 0; firstShakeAt = now }
        if (++shakes >= 4) {
            shakes = 0
            taps = 0
            fire("shake")
        }
    }

    private fun detectFlip(now: Long, gz: Float) {
        when {
            gz > 7.5f -> { faceUpAt = now; faceDownSince = 0L; flipped = false }
            gz < -7.5f -> {
                if (faceDownSince == 0L) faceDownSince = now
                // Turned over within two seconds of lying face up, and settled.
                if (!flipped && now - faceDownSince > 300 && faceDownSince - faceUpAt < 2_000) {
                    flipped = true
                    taps = 0
                    fire("flip")
                }
            }
        }
    }

    private fun fire(gesture: String) {
        if (gesture !in wanted) return
        say("back tap: $gesture")
        Link.send(msg("gesture").put("action", gesture))
        // A tiny tick, so you know it registered (never worth crashing over).
        try {
            context?.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } catch (e: Exception) {
            Log.w(TAG, "back tap tick failed: $e")
        }
    }
}
