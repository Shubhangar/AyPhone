package com.droidlink.app.feature

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.media.AudioAttributes
import android.net.Uri
import com.droidlink.app.R
import com.droidlink.app.link.Link
import com.droidlink.app.link.msg
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Meeting nudges: a minute before a meeting on the Mac's calendar, a notification with its own
 * buzz, the meeting's name and buttons to join on the Mac (the Mac opens the call) or here.
 */
object MeetingNudge {
    private const val CHANNEL = "meetings"
    private const val PREF = "meetingNudges"

    /** The phone's own switch: nudges from this phone's calendars (Outlook, Google, Samsung…). */
    fun enabled(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(PREF, false)
    fun setEnabled(ctx: Context, on: Boolean) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()
    fun allowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Meetings already announced (start + title), so each buzzes once, whichever side found it. */
    private val announced = mutableSetOf<String>()

    /** Video call links in an event: Teams, Zoom, Meet and the like. */
    private val CALL_LINK = Regex(
        """https?://[^\s<>"')\]]*(teams\.microsoft\.com|teams\.live\.com|zoom\.us|meet\.google\.com|webex\.com|whereby\.com|chime\.aws|gotomeeting\.com)[^\s<>"')\]]*""",
        RegexOption.IGNORE_CASE
    )
    private val SERVICES = listOf("teams" to "Teams", "zoom" to "Zoom", "meet.google" to "Google Meet", "webex" to "Webex", "whereby" to "Whereby", "chime" to "Chime", "goto" to "GoTo")

    /** Every 30 seconds from the link service: a meeting on this phone's calendars starting within a minute. */
    fun checkPhoneCalendar(ctx: Context) {
        if (!enabled(ctx) || !allowed(ctx)) return
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 60_000)
            ContentUris.appendId(it, now + 75_000)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS,
            CalendarContract.Instances.DESCRIPTION, CalendarContract.Instances.EVENT_LOCATION,
        )
        try {
            ctx.contentResolver.query(uri, projection, "${CalendarContract.Instances.VISIBLE}=1", null, null)?.use { c ->
                while (c.moveToNext()) {
                    val begin = c.getLong(1)
                    if (begin <= now || begin > now + 75_000) continue
                    if (c.getInt(2) == 1) continue // all day
                    if (c.getInt(3) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    if (c.getInt(4) == CalendarContract.Events.STATUS_CANCELED) continue
                    val title = c.getString(0).orEmpty().ifEmpty { "Meeting" }
                    val link = CALL_LINK.find(listOfNotNull(c.getString(6), c.getString(5)).joinToString(" "))?.value
                    val m = org.json.JSONObject().put("title", title).put("time", begin.toDouble())
                    if (link != null) {
                        m.put("url", link)
                        SERVICES.firstOrNull { link.contains(it.first, ignoreCase = true) }?.let { m.put("app", it.second) }
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).post { show(ctx, m) }
                }
            }
        } catch (e: Exception) {
            android.util.Log.i("AyPhone", "calendar check failed: $e")
        }
    }
    private const val ACTION_JOIN_ON_MAC = "com.droidlink.app.JOIN_MEETING_ON_MAC"
    /** A short double tap then a long buzz: unlike a message. */
    private val BUZZ = longArrayOf(0, 90, 80, 90, 80, 400)

    fun show(ctx: Context, m: JSONObject) {
        // Found by both the Mac and this phone: once is enough.
        if (!announced.add(m.optString("title") + "|" + m.optDouble("time", 0.0).toLong() / 60_000)) return
        if (announced.size > 200) announced.clear()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Meeting nudges", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "A minute before a meeting on your Mac's calendar"
                enableVibration(true)
                vibrationPattern = BUZZ
                setSound(
                    android.provider.Settings.System.DEFAULT_NOTIFICATION_URI,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build()
                )
            }
        )
        val title = m.optString("title").ifEmpty { "Meeting" }
        val start = m.optDouble("time", 0.0).toLong()
        val url = m.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val service = m.optString("app").ifEmpty { null }
        val id = (title + start).hashCode()
        val time = if (start > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(start)) else null
        val text = listOfNotNull(time?.let { "Starts at $it" }, service).joinToString(" · ").ifEmpty { "Starting soon" }

        val open = PendingIntent.getActivity(ctx, id, Intent(ctx, com.droidlink.app.ui.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ayphone)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_EVENT)
            .setContentIntent(open)
            .setAutoCancel(true)
            // Gone ten minutes after it starts.
            .setTimeoutAfter(((if (start > 0) start - System.currentTimeMillis() else 0) + 10 * 60_000).coerceAtLeast(60_000))
        val connected = Link.state.value == Link.State.Connected
        if (url != null) {
            val joinOnMac = PendingIntent.getBroadcast(
                ctx, id, Intent(ctx, JoinReceiver::class.java).setAction(ACTION_JOIN_ON_MAC).putExtra("url", url).putExtra("id", id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val joinHere = PendingIntent.getActivity(
                ctx, id + 1, Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
            )
            if (connected) builder.addAction(Notification.Action.Builder(null, "Join on Mac", joinOnMac).build())
            builder.addAction(Notification.Action.Builder(null, "Join here", joinHere).build())
        }
        nm.notify(id, builder.build())
    }

    /** "Join on Mac": the Mac opens the call link. */
    class JoinReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != ACTION_JOIN_ON_MAC) return
            intent.getStringExtra("url")?.let { Link.send(msg("joinMeeting").put("url", it)) }
            ctx.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra("id", 0))
        }
    }
}
