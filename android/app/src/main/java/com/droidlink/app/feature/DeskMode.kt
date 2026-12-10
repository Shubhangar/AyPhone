package com.droidlink.app.feature

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.droidlink.app.link.Link
import kotlin.math.abs

/**
 * Desk mode, with two switches (Settings → Desk mode, both off by default):
 * - When charging: plugging the phone in while it's connected to the Mac opens the desk display.
 * - When not charging: waking a locked phone that stands sideways and still opens it over the
 *   lock screen (never over an app you're using); unplugging no longer closes it.
 * Like StandBy it stays on while it's up; off the charger it dims when untouched for a minute and
 * lets the screen sleep at 15% battery (see DeskActivity).
 * It can also be opened by hand from the Control tab. "Display over other apps" lets AyPhone open
 * it from the background.
 */
object DeskMode {
    private const val TAG = "AyPhone"
    private const val CHARGING = "deskMode"
    private const val UNPLUGGED = "deskModeUnplugged"
    @Volatile var showing = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun whenCharging(ctx: Context) = prefs(ctx).getBoolean(CHARGING, false)
    fun setWhenCharging(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(CHARGING, on).apply()
    fun whenUnplugged(ctx: Context) = prefs(ctx).getBoolean(UNPLUGGED, false)
    fun setWhenUnplugged(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(UNPLUGGED, on).apply()

    /** What Desk mode shows; swiping sideways in it changes this too. */
    enum class Layout(val key: String, val title: String) {
        Dashboard("dashboard", "Dashboard"),
        Clock("clock", "Big clock"),
        Analog("analog", "Analog"),
        Music("music", "Music"),
        Photos("photos", "Photos"),
    }
    fun layout(ctx: Context) = prefs(ctx).getString("deskLayout", null).let { k -> Layout.entries.firstOrNull { it.key == k } } ?: Layout.Dashboard
    fun setLayout(ctx: Context, layout: Layout) = prefs(ctx).edit().putString("deskLayout", layout.key).apply()

    /** On a charger. Not "charging": Samsung's battery protection stops charging at 80-85% while
     *  the cable is still in, and that must still count as plugged in. */
    fun charging(ctx: Context): Boolean =
        (ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    fun batteryLevel(ctx: Context) = ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    fun open(ctx: Context, fromLockScreen: Boolean = false) {
        ctx.startActivity(
            Intent(ctx, com.droidlink.app.ui.DeskActivity::class.java)
                .putExtra(com.droidlink.app.ui.DeskActivity.EXTRA_FROM_LOCK, fromLockScreen)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** The phone was plugged in. */
    fun pluggedIn(ctx: Context) {
        if (!whenCharging(ctx) || showing || Link.state.value != Link.State.Connected) return
        Log.i(TAG, "charging next to the Mac: desk mode")
        tryOpen(ctx, fromLockScreen = false)
    }

    /** The screen came on: a locked phone standing sideways and still (and not charging) gets Desk mode. */
    fun screenOn(ctx: Context) {
        if (!whenUnplugged(ctx) || showing || charging(ctx) || Link.state.value != Link.State.Connected) return
        if (!ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        checkPosture(ctx.applicationContext)
    }

    /** About a second of motion readings: sideways (gravity along the long side) and still. */
    private fun checkPosture(ctx: Context) {
        val sensors = ctx.getSystemService(SensorManager::class.java)
        val accel = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val samples = ArrayList<FloatArray>()
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            override fun onSensorChanged(event: SensorEvent) { samples.add(event.values.clone()) }
        }
        sensors.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
        Handler(Looper.getMainLooper()).postDelayed({
            sensors.unregisterListener(listener)
            if (samples.size < 10) return@postDelayed
            val x = samples.map { it[0] }
            val z = samples.map { it[2] }
            val sideways = abs(x.average()) > 7.0 && abs(z.average()) < 5.0
            val still = (x.maxOrNull()!! - x.minOrNull()!!) < 0.8f
            Log.i(TAG, "desk mode check: sideways=$sideways still=$still")
            if (sideways && still && !showing) tryOpen(ctx, fromLockScreen = true)
        }, 1_000)
    }

    private fun tryOpen(ctx: Context, fromLockScreen: Boolean) {
        try {
            open(ctx, fromLockScreen)
        } catch (e: Exception) {
            Log.w(TAG, "couldn't open desk mode: $e")
        }
    }
}
