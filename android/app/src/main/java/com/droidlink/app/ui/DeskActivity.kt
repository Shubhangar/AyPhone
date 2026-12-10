package com.droidlink.app.ui

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.droidlink.app.feature.DeskMode
import com.droidlink.app.feature.MacControl
import com.droidlink.app.link.Link
import com.droidlink.app.service.PhoneNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Desk mode: a glanceable desk display, like iPhone's StandBy, in one of several layouts (swipe
 * sideways to change; Settings → Desk mode picks too). It shows over the lock screen, so nothing
 * private: messages appear as app and count only.
 *
 * The screen stays on while it's up. Off the charger it dims after a minute untouched and lets
 * the screen sleep at 15% battery. Short power blips (a loose cable) are ignored. Unplugging
 * closes it unless "When not charging" is on; unlocking closes it when it opened over the lock.
 */
class DeskActivity : ComponentActivity() {
    companion object {
        /** Opened by waking a locked phone standing sideways: unlocking it closes Desk mode. */
        const val EXTRA_FROM_LOCK = "fromLock"
    }

    private var fromLock = false
    private val handler = Handler(Looper.getMainLooper())
    private var lastTouch = SystemClock.elapsedRealtime()

    private val closeIfUnplugged = Runnable {
        if (!DeskMode.charging(this) && !DeskMode.whenUnplugged(this)) finish() else updateScreen()
    }

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> { handler.removeCallbacks(closeIfUnplugged); updateScreen() }
                // Wait a few seconds: a cable that drops out for a moment shouldn't close it.
                Intent.ACTION_POWER_DISCONNECTED -> { handler.removeCallbacks(closeIfUnplugged); handler.postDelayed(closeIfUnplugged, 4_000) }
                Intent.ACTION_USER_PRESENT -> if (fromLock) finish()
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            updateScreen()
            handler.postDelayed(this, 5_000)
        }
    }

    /** Awake (unless the battery is low off the charger), dim at night or when untouched off the charger. */
    private fun updateScreen() {
        val plugged = DeskMode.charging(this)
        val lowBattery = !plugged && DeskMode.batteryLevel(this) in 0..15
        if (lowBattery) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val idle = SystemClock.elapsedRealtime() - lastTouch > 60_000
        val brightness = when {
            isNight() -> 0.04f
            !plugged && idle -> 0.12f
            else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        if (window.attributes.screenBrightness != brightness) {
            window.attributes = window.attributes.apply { screenBrightness = brightness }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            lastTouch = SystemClock.elapsedRealtime()
            updateScreen()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fromLock = intent.getBooleanExtra(EXTRA_FROM_LOCK, false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Over the lock screen (it shows nothing private), and awake while it's up.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        fromLock = intent.getBooleanExtra(EXTRA_FROM_LOCK, false)
        // Full screen like StandBy: no status or navigation bar (a swipe from the edge shows them).
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        registerReceiver(events, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        setContent {
            AyPhoneTheme {
                Box(Modifier.fillMaxSize().background(Color(0xFF07060D))) { Desk(::finish) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DeskMode.showing = true
        lastTouch = SystemClock.elapsedRealtime()
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(events) } catch (_: IllegalArgumentException) {}
        DeskMode.showing = false
    }
}

private fun isNight(date: Date = Date()) = Calendar.getInstance().apply { time = date }.get(Calendar.HOUR_OF_DAY).let { it >= 22 || it < 7 }

@Composable
private fun timeText(now: Date): String {
    val h24 = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    return SimpleDateFormat(if (h24) "HH:mm" else "h:mm", Locale.getDefault()).format(now)
}

private fun dateText(now: Date) = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now)

@Composable
private fun Desk(close: () -> Unit) {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = Date()
            delay(1_000L - System.currentTimeMillis() % 1_000L)
        }
    }
    val night = isNight(now)
    // Warm red at night, like a bedside clock; white by day.
    val accent = if (night) Color(0xFFFF5A4E) else Color.White
    val soft = accent.copy(alpha = 0.55f)

    val layouts = DeskMode.Layout.entries
    val pager = rememberPagerState(initialPage = DeskMode.layout(ctx).ordinal) { layouts.size }
    LaunchedEffect(pager.settledPage) { DeskMode.setLayout(ctx, layouts[pager.settledPage]) }

    // Drift a few dp every minute, so nothing sits on the same pixels for hours (screen burn-in).
    val minute = (now.time / 60_000).toInt()
    val driftX = ((minute % 7) - 3) * 2
    val driftY = ((minute / 7 % 5) - 2) * 2

    Box(Modifier.fillMaxSize()) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
            val layout = layouts[page]
            if (layout == DeskMode.Layout.Photos) {
                PhotosLayout(now, night, Modifier.offset(driftX.dp, driftY.dp))
            } else {
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp, vertical = 24.dp).offset(driftX.dp, driftY.dp)) {
                    when (layout) {
                        DeskMode.Layout.Dashboard -> DashboardLayout(now, accent, soft)
                        DeskMode.Layout.Clock -> BigClockLayout(now, accent, soft)
                        DeskMode.Layout.Analog -> AnalogLayout(now, accent, soft)
                        DeskMode.Layout.Music -> MusicLayout(now, accent, soft)
                        DeskMode.Layout.Photos -> {}
                    }
                }
            }
        }
        IconButton(onClick = close, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)) {
            Icon(Icons.Filled.Close, "Close desk mode", tint = soft)
        }
        // Which layout this is: faint dots at the bottom.
        Row(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            repeat(layouts.size) { i ->
                Box(Modifier.size(6.dp).clip(CircleShape).background(accent.copy(alpha = if (i == pager.currentPage) 0.6f else 0.18f)))
            }
        }
    }
}

private val landscape: Boolean
    @Composable get() = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

// ---- Dashboard: clock, the Mac, its music, and new messages.

@Composable
private fun DashboardLayout(now: Date, accent: Color, soft: Color) {
    var messages by remember { mutableStateOf(listOf<Pair<String, Int>>()) }
    LaunchedEffect(Unit) {
        while (true) { messages = newMessages(); delay(5_000) }
    }
    val clock: @Composable () -> Unit = {
        Column {
            Text(timeText(now), color = accent, fontSize = if (landscape) 120.sp else 104.sp, fontWeight = FontWeight.Light, letterSpacing = (-4).sp)
            Text(dateText(now), color = soft, fontSize = 20.sp)
        }
    }
    val side: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            MacStatus(accent, soft)
            NowPlayingPanel(accent, soft)
            MessagesPanel(messages, accent, soft)
        }
    }
    if (landscape) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1.1f)) { clock() }
            Box(Modifier.weight(1f)) { side() }
        }
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            clock()
            Spacer(Modifier.height(36.dp))
            side()
        }
    }
}

// ---- Big clock: the time, as large as the screen allows.

@Composable
private fun BigClockLayout(now: Date, accent: Color, soft: Color) {
    val playing by Link.macNowPlaying.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val text = timeText(now)
        // Light digits are about 0.55em wide: fill the width, but leave room for the date.
        val size = minOf(maxWidth.value / (text.length * 0.58f), maxHeight.value * 0.62f)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, color = accent, fontSize = size.sp, fontWeight = FontWeight.Thin, letterSpacing = (-size * 0.04f).sp, maxLines = 1, lineHeight = size.sp)
            Text(dateText(now), color = soft, fontSize = 22.sp)
            if (playing.playing && playing.title.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.MusicNote, null, tint = soft, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(listOf(playing.title, playing.artist).filter { it.isNotEmpty() }.joinToString(" · "), color = soft, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ---- Analog: a clock face, with the date and the Mac beside it.

@Composable
private fun AnalogLayout(now: Date, accent: Color, soft: Color) {
    val dial: @Composable (Modifier) -> Unit = { modifier -> AnalogDial(now, accent, modifier) }
    val info: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(SimpleDateFormat("EEEE", Locale.getDefault()).format(now), color = accent, fontSize = 34.sp, fontWeight = FontWeight.Light)
            Text(SimpleDateFormat("d MMMM", Locale.getDefault()).format(now), color = soft, fontSize = 22.sp)
            Spacer(Modifier.height(4.dp))
            MacStatus(accent, soft)
        }
    }
    if (landscape) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            dial(Modifier.fillMaxHeight(0.92f).aspectRatio(1f))
            Box(Modifier.weight(1f)) { info() }
        }
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            dial(Modifier.fillMaxWidth(0.86f).aspectRatio(1f))
            Spacer(Modifier.height(36.dp))
            info()
        }
    }
}

@Composable
private fun AnalogDial(now: Date, accent: Color, modifier: Modifier) {
    val cal = Calendar.getInstance().apply { time = now }
    val seconds = cal.get(Calendar.SECOND)
    val minutes = cal.get(Calendar.MINUTE) + seconds / 60f
    val hours = cal.get(Calendar.HOUR) + minutes / 60f
    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension / 2
        drawCircle(Color.White.copy(alpha = 0.05f), r, c)
        for (i in 0 until 60) {
            val a = (i * 6 - 90) * PI / 180
            val major = i % 5 == 0
            val outer = r - 8.dp.toPx()
            val inner = outer - (if (major) 16 else 7).dp.toPx()
            drawLine(
                accent.copy(alpha = if (major) 0.8f else 0.25f),
                Offset(c.x + inner * cos(a).toFloat(), c.y + inner * sin(a).toFloat()),
                Offset(c.x + outer * cos(a).toFloat(), c.y + outer * sin(a).toFloat()),
                (if (major) 3f else 1.5f).dp.toPx(), StrokeCap.Round
            )
        }
        fun hand(turn: Float, length: Float, width: Float, color: Color) {
            val a = (turn * 360 - 90) * PI / 180
            drawLine(color, c, Offset(c.x + length * cos(a).toFloat(), c.y + length * sin(a).toFloat()), width, StrokeCap.Round)
        }
        hand(hours / 12f, r * 0.5f, 7.dp.toPx(), accent)
        hand(minutes / 60f, r * 0.74f, 5.dp.toPx(), accent)
        hand(seconds / 60f, r * 0.8f, 2.dp.toPx(), Color(0xFFFF8A3D))
        drawCircle(accent, 6.dp.toPx(), c)
    }
}

// ---- Music: what the Mac is playing, with big controls.

@Composable
private fun MusicLayout(now: Date, accent: Color, soft: Color) {
    val playing by Link.macNowPlaying.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        Text(timeText(now), color = soft, fontSize = 22.sp, fontWeight = FontWeight.Medium, modifier = Modifier.align(Alignment.TopStart))
        Column(Modifier.align(Alignment.Center).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (playing.title.isEmpty()) {
                Icon(Icons.Filled.MusicNote, null, tint = soft, modifier = Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text("Nothing playing on your Mac", color = accent, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Text("Play something on your Mac and it shows here.", color = soft, fontSize = 15.sp, textAlign = TextAlign.Center)
            } else {
                Text(playing.title, color = accent, fontSize = if (landscape) 38.sp else 32.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, lineHeight = 40.sp)
                if (playing.artist.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(playing.artist, color = soft, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(if (landscape) 24.dp else 40.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    RoundButton(Icons.AutoMirrored.Filled.VolumeDown, "Volume down", soft, 52) { MacControl.media("volumeDown") }
                    RoundButton(Icons.Filled.SkipPrevious, "Previous", accent, 60) { MacControl.media("previous") }
                    RoundButton(if (playing.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause", accent, 84, filled = true) { MacControl.media("playPause") }
                    RoundButton(Icons.Filled.SkipNext, "Next", accent, 60) { MacControl.media("next") }
                    RoundButton(Icons.AutoMirrored.Filled.VolumeUp, "Volume up", soft, 52) { MacControl.media("volumeUp") }
                }
            }
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, tint: Color, size: Int, filled: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .background(if (filled) Color.White.copy(alpha = 0.14f) else Color.Transparent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = tint, modifier = Modifier.size((size * 0.55f).dp)) }
}

// ---- Photos: a slow slideshow of the phone's photos, with the time over it.

@Composable
private fun PhotosLayout(now: Date, night: Boolean, modifier: Modifier) {
    val ctx = LocalContext.current
    var photos by remember { mutableStateOf<List<Uri>?>(null) }
    var shown by remember { mutableStateOf<ImageBitmap?>(null) }
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { photos = withContext(Dispatchers.IO) { recentPhotos(ctx) } }
    LaunchedEffect(photos) {
        val list = photos ?: return@LaunchedEffect
        if (list.isEmpty()) return@LaunchedEffect
        while (true) {
            withContext(Dispatchers.IO) { loadPhoto(ctx, list[index % list.size]) }?.let { shown = it }
            delay(15_000)
            index++
        }
    }
    Box(Modifier.fillMaxSize()) {
        Crossfade(shown, animationSpec = tween(1_200), label = "photo") { bitmap ->
            if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        // Darker at the bottom so the time reads on any photo; darker still at night.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = if (night) 0.5f else 0.1f), Color.Black.copy(alpha = if (night) 0.8f else 0.55f)))))
        if (photos?.isEmpty() == true) {
            Text(
                "No photos to show.\nAllow AyPhone to see your photos: Settings → Apps → AyPhone → Permissions → Photos and videos.",
                color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(32.dp)
            )
        }
        Column(Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(horizontal = 28.dp, vertical = 24.dp).then(modifier)) {
            val color = if (night) Color(0xFFFF5A4E) else Color.White
            Text(timeText(now), color = color, fontSize = 84.sp, fontWeight = FontWeight.Light, letterSpacing = (-3).sp, lineHeight = 84.sp)
            Text(dateText(now), color = color.copy(alpha = 0.75f), fontSize = 18.sp)
        }
    }
}

/** Up to 60 of the phone's recent photos, shuffled. Empty without permission to see photos. */
private fun recentPhotos(ctx: Context): List<Uri> = try {
    val out = ArrayList<Uri>()
    ctx.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), null, null,
        "${MediaStore.Images.Media.DATE_ADDED} DESC"
    )?.use { c ->
        while (c.moveToNext() && out.size < 300) {
            out.add(Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0).toString()))
        }
    }
    out.shuffled().take(60)
} catch (_: Exception) { emptyList() }

/** A photo scaled to fit the screen comfortably (never a full 200 MP original). */
private fun loadPhoto(ctx: Context, uri: Uri): ImageBitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { decoder, info, _ ->
        val longest = maxOf(info.size.width, info.size.height)
        if (longest > 2000) {
            val scale = 2000f / longest
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }.asImageBitmap()
} catch (_: Exception) { null }

// ---- Shared panels.

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color.White.copy(alpha = 0.06f)).padding(16.dp)) { content() }
}

@Composable
private fun MacStatus(accent: Color, soft: Color) {
    val state by Link.state.collectAsStateWithLifecycle()
    val name by Link.macName.collectAsStateWithLifecycle()
    val battery by Link.macBattery.collectAsStateWithLifecycle()
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Laptop, null, tint = accent, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name ?: "Your Mac", color = accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (state == Link.State.Connected) "Connected" else "Not connected", color = soft, fontSize = 13.sp)
            }
            battery?.let { b ->
                Icon(if (b.charging) Icons.Filled.BatteryChargingFull else Icons.Filled.BatteryStd, null, tint = soft, modifier = Modifier.size(20.dp))
                Text("${b.level}%", color = accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun NowPlayingPanel(accent: Color, soft: Color) {
    val playing by Link.macNowPlaying.collectAsStateWithLifecycle()
    if (playing.title.isEmpty()) return
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(playing.title, color = accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (playing.artist.isNotEmpty()) Text(playing.artist, color = soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            RoundButton(Icons.Filled.SkipPrevious, "Previous", soft, 44) { MacControl.media("previous") }
            RoundButton(if (playing.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause", accent, 52, filled = true) { MacControl.media("playPause") }
            RoundButton(Icons.Filled.SkipNext, "Next", soft, 44) { MacControl.media("next") }
        }
    }
}

@Composable
private fun MessagesPanel(messages: List<Pair<String, Int>>, accent: Color, soft: Color) {
    if (messages.isEmpty()) return
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("New messages", color = soft, fontSize = 13.sp)
            for ((app, count) in messages.take(3)) {
                Row {
                    Text(app, color = accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("$count", color = accent, fontSize = 16.sp)
                }
            }
        }
    }
}

/** Message and email notifications on this phone, by app: only names and counts. */
private fun newMessages(): List<Pair<String, Int>> {
    val listener = PhoneNotificationListener.instance ?: return emptyList()
    val active = try { listener.activeNotifications } catch (_: Exception) { return emptyList() } ?: return emptyList()
    val pm = listener.packageManager
    return active.filter {
        it.packageName != listener.packageName &&
            (it.notification.category == Notification.CATEGORY_MESSAGE || it.notification.category == Notification.CATEGORY_EMAIL) &&
            it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
    }.groupBy { it.packageName }.map { (pkg, list) ->
        val label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
        label to list.size
    }.sortedByDescending { it.second }
}
