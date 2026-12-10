package com.droidlink.app.ui

import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.droidlink.app.feature.Updates
import kotlinx.coroutines.launch

/**
 * "What's new" after an update: a few cards, each a small looping animation of the feature with
 * a line or two about it. Next, then Get started. Once per version (onboarding covers new
 * installs); Settings → About opens it again.
 */
object WhatsNew {
    private const val KEY = "whatsNewSeen"
    /** The version whose new features the tour shows. Raise it when the pages change. */
    private const val TOUR_VERSION = "0.1.22"

    /**
     * Fixes and smaller improvements, newest first: after an update, the entries newer than the
     * version last shown appear on one page (after the tour, when there's a tour). Add one per
     * release, in plain words.
     */
    private val NOTES = linkedMapOf(
        "0.1.22" to listOf(
            "Choose how AyPhone connects in Settings → Connection: Automatic, Wi-Fi only or Bluetooth only",
            "Finds your Mac over Bluetooth on networks where Wi-Fi can't reach it, and right after your Mac wakes",
            "Tells you when your Mac's Bluetooth is stuck, and how to fix it",
            "No longer wakes your Mac while its lid is shut",
        ),
        "0.1.21" to listOf(
            "New versions download by themselves on Wi-Fi: tap Install now when it says Update ready",
            "Updating keeps your pairing and permissions, and no longer shows setup again",
            "After an update you only see what's new in it",
            "Explains Google Play Protect's warning when you update, and what to tap",
        ),
        "0.1.20" to listOf(
            "Connects only to your own Mac, even when others use AyPhone on the same Wi-Fi",
            "Moves to Bluetooth in about half a minute when Wi-Fi can't reach your Mac, and back to Wi-Fi within seconds",
        ),
        "0.1.19" to listOf("The What's new cards are readable again"),
    )

    private fun seen(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString(KEY, null)

    private fun updated(ctx: Context): Boolean {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return info.firstInstallTime != info.lastUpdateTime
    }

    /** The feature tour: newer than the last one seen, and part of this version. */
    fun tourDue(ctx: Context): Boolean {
        val seen = seen(ctx)
        return (seen == null || Updates.isNewer(TOUR_VERSION, seen)) && !Updates.isNewer(TOUR_VERSION, Updates.currentVersion(ctx))
    }

    /** Fixes since the version last shown (just this version's, for installs from before this existed). */
    fun notesDue(ctx: Context): List<String> {
        val current = Updates.currentVersion(ctx)
        val seen = seen(ctx) ?: return NOTES[current].orEmpty()
        return NOTES.filterKeys { Updates.isNewer(it, seen) && !Updates.isNewer(it, current) }.values.flatten()
    }

    fun currentNotes(ctx: Context): List<String> = NOTES[Updates.currentVersion(ctx)].orEmpty()

    /** After an update (not a fresh install), when there's a tour or fixes the person hasn't seen. */
    fun due(ctx: Context): Boolean = updated(ctx) && (tourDue(ctx) || notesDue(ctx).isNotEmpty())

    fun markSeen(ctx: Context) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString(KEY, Updates.currentVersion(ctx)).apply()
}

private class TourPage(val title: String, val body: String, val art: @Composable (Float) -> Unit)

@Composable
internal fun WhatsNewTour(tour: Boolean, notes: List<String>, done: () -> Unit) {
    val features = whatsNewPages()
    val pages = androidx.compose.runtime.remember(tour, notes) {
        (if (tour) features else emptyList()) +
            (if (notes.isEmpty()) emptyList() else listOf(TourPage("Fixes and improvements", notes.joinToString("\n") { "• $it" }) { NotesArt(it) }))
    }
    if (pages.isEmpty()) {
        androidx.compose.runtime.LaunchedEffect(Unit) { done() }
        return
    }
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val clock = rememberInfiniteTransition(label = "art")
    val t by clock.animateFloat(0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "t")
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("What's new", style = MaterialTheme.typography.titleMedium, color = Secondary, modifier = Modifier.weight(1f))
            if (pager.currentPage < pages.lastIndex) TextButton(onClick = done) { Text("Skip", color = Secondary) }
        }
        HorizontalPager(pager, Modifier.weight(1f)) { i ->
            val page = pages[i]
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(28.dp)).background(GlassFill)
                        .border(1.dp, GlassEdge, RoundedCornerShape(28.dp)),
                    contentAlignment = Alignment.Center
                ) { page.art(t) }
                Spacer(Modifier.height(28.dp))
                Text(page.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                val bullets = page.body.startsWith("• ")
                Text(
                    page.body, style = MaterialTheme.typography.bodyLarge, color = Secondary,
                    textAlign = if (bullets) TextAlign.Start else TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp).then(if (bullets) Modifier.fillMaxWidth() else Modifier)
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.Center) {
            repeat(pages.size) { i ->
                Box(
                    Modifier.padding(3.dp).height(7.dp).width(if (i == pager.currentPage) 20.dp else 7.dp).clip(CircleShape)
                        .background(if (i == pager.currentPage) Color.White else Color.White.copy(alpha = 0.3f))
                )
            }
        }
        val last = pager.currentPage == pages.lastIndex
        PrimaryButton(if (!last) "Next" else if (tour) "Get started" else "Done", if (last) Icons.Filled.Check else Icons.AutoMirrored.Filled.ArrowForward, Modifier.fillMaxWidth()) {
            if (last) done() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
        }
    }
}

/** This version's new features. */
@Composable
private fun whatsNewPages(): List<TourPage> = androidx.compose.runtime.remember {
    listOf(
        TourPage("Tap the back of your phone", "Double or triple tap its back, shake it or flip it face down, and your Mac plays or pauses, takes a screenshot, mutes you in a meeting and more. Works with the screen off: face down on your desk, or in your pocket while you present. Turn on Back tap in Settings; your Mac's Gestures page sets what each does.") { BackTapArt(it) },
        TourPage("Your phone as a dial", "Lay it flat and turn it, or turn the knob on screen: zoom in Figma, change slides, skip through a video, change the volume or scroll. In Control → Dial.") { DialArt(it) },
        TourPage("Desk mode", "Stand your phone by your Mac as a desk clock with your Mac's music, battery and messages, like StandBy. Five layouts to swipe through. Switch it on in Settings → Desk mode.") { DeskArt(it) },
        TourPage("Meeting nudges", "A minute before a meeting on your calendar, a nudge with Join on Mac or Join here. Works with Teams, Zoom, Meet and Webex links. Switch it on in Settings.") { MeetingArt(it) },
    )
}

// MARK: Animations (each loops over t, 0…1)

private val Ink = Color.White
private val Faint = Color.White.copy(alpha = 0.12f)

/** A canvas drawn in dp: (0,0) to (w,h), so the art is the same size on every screen. */
@Composable
private fun Art(w: Int, h: Int, draw: DrawScope.(Size) -> Unit) {
    Canvas(Modifier.size(w.dp, h.dp)) {
        scale(density, density, pivot = Offset.Zero) { draw(Size(w.toFloat(), h.toFloat())) }
    }
}

@Composable
private fun BackTapArt(t: Float) {
    Art(260, 200) { s ->
        // The back of a phone tapped twice (ripples), then the Mac's screen toggles play/pause.
        roundRect(Offset(24f, 14f), Size(84f, 172f), 18f, Color(0xFF221D3D))
        roundRect(Offset(34f, 24f), Size(30f, 44f), 10f, Color(0xFF2E2852))
        for (tap in listOf(0.08f, 0.24f)) {
            val p = ((t - tap) / 0.22f)
            if (p in 0f..1f) drawCircle(Cyan.copy(alpha = 1f - p), 8f + 34f * p, Offset(66f, 116f), style = Stroke(3f))
        }
        val screen = Offset(134f, 54f)
        roundRect(screen, Size(110f, 72f), 8f, Color(0xFF2A2547))
        roundRect(Offset(126f, 126f), Size(126f, 8f), 4f, Color(0xFF3A3360))
        val c = Offset(screen.x + 55f, screen.y + 36f)
        if (t > 0.5f) {
            roundRect(Offset(c.x - 12f, c.y - 14f), Size(8f, 28f), 3f, Ink)
            roundRect(Offset(c.x + 4f, c.y - 14f), Size(8f, 28f), 3f, Ink)
        } else {
            drawPath(Path().apply { moveTo(c.x - 10f, c.y - 15f); lineTo(c.x + 14f, c.y); lineTo(c.x - 10f, c.y + 15f); close() }, Ink.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun DialArt(t: Float) {
    val turn = kotlin.math.sin(t * 2 * Math.PI).toFloat()
    Art(240, 210) { s ->
        // A knob turning back and forth, and the level it sets.
        val c = Offset(s.width / 2, 92f)
        drawCircle(Color(0xFF221D3D), 78f, c)
        drawCircle(Ink.copy(alpha = 0.12f), 78f, c, style = Stroke(2f))
        for (i in 0 until 24) {
            val a = Math.toRadians(i * 15.0 + turn * 70.0 - 90.0)
            val outer = Offset(c.x + 70f * kotlin.math.cos(a).toFloat(), c.y + 70f * kotlin.math.sin(a).toFloat())
            val inner = Offset(c.x + 60f * kotlin.math.cos(a).toFloat(), c.y + 60f * kotlin.math.sin(a).toFloat())
            drawLine(Ink.copy(alpha = if (i % 6 == 0) 0.6f else 0.2f), inner, outer, 2f, StrokeCap.Round)
        }
        val a = Math.toRadians(turn * 70.0 - 90.0)
        drawCircle(Cyan, 7f, Offset(c.x + 46f * kotlin.math.cos(a).toFloat(), c.y + 46f * kotlin.math.sin(a).toFloat()))
        roundRect(Offset(40f, 188f), Size(s.width - 80f, 8f), 4f, Faint)
        roundRect(Offset(40f, 188f), Size((s.width - 80f) * (0.5f + 0.4f * turn), 8f), 4f, Indigo)
    }
}

@Composable
private fun DeskArt(t: Float) {
    val layout = (t * 3).toInt().coerceIn(0, 2)
    Art(260, 170) { s ->
        // A phone on its side: big clock, analog clock, then music, like flipping layouts.
        roundRect(Offset(14f, 24f), Size(s.width - 28f, 122f), 20f, Color(0xFF0B0A14))
        roundRect(Offset(14f, 24f), Size(s.width - 28f, 122f), 20f, Ink.copy(alpha = 0.1f))
        val c = Offset(s.width / 2, 85f)
        when (layout) {
            0 -> for (i in 0 until 4) {
                val x = c.x - 78f + i * 40f + (if (i >= 2) 10f else 0f)
                roundRect(Offset(x, c.y - 30f), Size(28f, 60f), 8f, Ink.copy(alpha = 0.85f))
                roundRect(Offset(x + 6f, c.y - 22f), Size(16f, 44f), 5f, Color(0xFF0B0A14))
            }
            1 -> {
                drawCircle(Ink.copy(alpha = 0.08f), 48f, c)
                val sec = Math.toRadians(t * 1080.0 - 90.0)
                drawLine(Ink, c, Offset(c.x, c.y - 30f), 5f, StrokeCap.Round)
                drawLine(Ink, c, Offset(c.x + 22f, c.y + 10f), 6f, StrokeCap.Round)
                drawLine(Color(0xFFFF8A3D), c, Offset(c.x + 40f * kotlin.math.cos(sec).toFloat(), c.y + 40f * kotlin.math.sin(sec).toFloat()), 2f, StrokeCap.Round)
            }
            else -> for (i in 0 until 7) {
                val h = 16f + 40f * kotlin.math.abs(kotlin.math.sin(t * 20f + i)).toFloat()
                roundRect(Offset(c.x - 66f + i * 20f, c.y + 26f - h), Size(12f, h), 4f, Indigo)
            }
        }
        for (i in 0 until 3) drawCircle(Ink.copy(alpha = if (i == layout) 0.7f else 0.2f), 3.5f, Offset(c.x - 12f + i * 12f, 160f))
    }
}

@Composable
private fun MeetingArt(t: Float) {
    val drop = (t / 0.25f).coerceIn(0f, 1f)
    Art(260, 190) { s ->
        // A nudge slides in; its Join on Mac button is pressed and the Mac lights up.
        val card = Offset(16f, -70f + 90f * drop)
        roundRect(card, Size(s.width - 32f, 86f), 16f, Color(0xFF2A2547))
        roundRect(Offset(card.x + 14f, card.y + 14f), Size(28f, 28f), 8f, Color(0xFF5B5FC7))
        roundRect(Offset(card.x + 52f, card.y + 16f), Size(120f, 10f), 5f, Ink)
        roundRect(Offset(card.x + 52f, card.y + 32f), Size(80f, 8f), 4f, Ink.copy(alpha = 0.5f))
        val pressed = t > 0.5f
        roundRect(Offset(card.x + 14f, card.y + 54f), Size(96f, 22f), 11f, if (pressed) Cyan else Indigo)
        roundRect(Offset(card.x + 120f, card.y + 54f), Size(80f, 22f), 11f, Faint)
        val lit = ((t - 0.6f) / 0.15f).coerceIn(0f, 1f)
        roundRect(Offset(70f, 118f), Size(120f, 62f), 8f, Color(0xFF2A2547))
        roundRect(Offset(70f, 118f), Size(120f, 62f), 8f, Color(0xFF5B5FC7).copy(alpha = 0.7f * lit))
        roundRect(Offset(60f, 180f), Size(140f, 7f), 3.5f, Color(0xFF3A3360))
    }
}

@Composable
private fun NotesArt(t: Float) {
    Art(240, 180) { s ->
        // A short list, ticked off one line at a time.
        for (i in 0 until 3) {
            val y = 30f + i * 48f
            val on = t > 0.15f + i * 0.22f
            drawCircle(if (on) Indigo else Faint, 14f, Offset(40f, y + 10f))
            if (on) {
                drawLine(Ink, Offset(33f, y + 10f), Offset(38f, y + 16f), 3.5f, StrokeCap.Round)
                drawLine(Ink, Offset(38f, y + 16f), Offset(48f, y + 4f), 3.5f, StrokeCap.Round)
            }
            roundRect(Offset(66f, y + 4f), Size((s.width - 96f) * (1f - i * 0.18f), 12f), 6f, if (on) Ink.copy(alpha = 0.8f) else Faint)
        }
    }
}

private fun DrawScope.roundRect(at: Offset, size: Size, radius: Float, color: Color) =
    drawRoundRect(color, at, size, CornerRadius(radius, radius))
