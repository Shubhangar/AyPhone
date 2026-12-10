package com.droidlink.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import com.droidlink.app.link.Link
import com.droidlink.app.ui.ClipboardActivity
import com.droidlink.app.ui.MainActivity
import java.util.concurrent.atomic.AtomicInteger

object Notifications {
    private const val STATUS = "status"
    private const val EVENTS = "events"
    private const val UPDATES = "updates"
    const val UPDATE_ID = 3
    const val STATUS_ID = 1
    const val MIRROR_ID = 2
    const val BLUETOOTH_STUCK_ID = 4
    private const val PROBLEMS = "problems"
    private val nextId = AtomicInteger(100)

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(STATUS, "Connection status", NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel(EVENTS, "Files and links from your Mac", NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(UPDATES, "AyPhone updates", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(PROBLEMS, "Connection problems", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    /** The Mac's Bluetooth answers but its AyPhone service doesn't (see Link.macBluetoothStuck). */
    fun macBluetoothStuck(ctx: Context, macName: String) {
        val open = PendingIntent.getActivity(ctx, 12, Intent(ctx, com.droidlink.app.ui.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_ayphone)
            .setContentTitle("$macName's Bluetooth isn't answering")
            .setContentText("Turn Bluetooth off and on on your Mac, then open AyPhone.")
            .setStyle(Notification.BigTextStyle().bigText(
                "AyPhone can reach your Mac over Bluetooth, but the Mac doesn't let it connect. This happens sometimes after the Mac wakes up. Turn Bluetooth off and on on the Mac (Control Center), then open AyPhone here."
            ))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(BLUETOOTH_STUCK_ID, n)
    }

    fun clearMacBluetoothStuck(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).cancel(BLUETOOTH_STUCK_ID)

    /** A new version is out: tapping opens AyPhone; Update opens it and starts installing. */
    fun updateAvailable(ctx: Context, version: String, ready: Boolean = false) {
        val open = PendingIntent.getActivity(ctx, 10, Intent(ctx, com.droidlink.app.ui.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val update = PendingIntent.getActivity(
            ctx, 11,
            Intent(ctx, com.droidlink.app.ui.MainActivity::class.java).setAction(com.droidlink.app.ui.MainActivity.ACTION_UPDATE),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, UPDATES)
            .setSmallIcon(R.drawable.ic_stat_ayphone)
            .setContentTitle(if (ready) "AyPhone $version is ready to install" else "AyPhone $version is available")
            .setContentText(if (ready) "It's downloaded. Tap Install now; it takes a few seconds." else "Update to get the latest fixes and features.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, if (ready) "Install now" else "Update", update).build())
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(UPDATE_ID, n)
    }

    fun status(ctx: Context, state: Link.State, macName: String?, transport: String?): Notification {
        val text = when (state) {
            Link.State.Connected -> "Connected to ${macName ?: "your Mac"}" + (transport?.let { " over $it" } ?: "")
            Link.State.Connecting -> "Looking for your Mac…"
            Link.State.Unpaired -> "Not paired. Open AyPhone to pair."
            Link.State.Disconnected -> "Disconnected"
        }
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val clip = PendingIntent.getActivity(
            ctx, 1,
            Intent(ctx, ClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(ctx, STATUS)
            .setSmallIcon(R.drawable.ic_stat_ayphone)
            .setContentTitle("AyPhone")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_clipboard), "Send clipboard", clip
                ).build()
            )
            .build()
    }

    fun updateStatus(ctx: Context, notification: Notification) {
        ctx.getSystemService(NotificationManager::class.java).notify(STATUS_ID, notification)
    }

    fun showFile(ctx: Context, uri: Uri, name: String, mime: String) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        post(ctx, "Received from Mac", name, view)
    }

    /** Android blocks background activity starts, so links from the Mac arrive as a tap-to-open notification. */
    fun showLink(ctx: Context, url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "http" && uri.scheme != "https") return
        post(ctx, "Link from Mac", url, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Ongoing notification while the screen is shared with the Mac, with a Stop button. */
    fun mirroring(ctx: Context): Notification {
        val stop = PendingIntent.getService(
            ctx, 3,
            Intent(ctx, com.droidlink.app.service.MirrorService::class.java).setAction(com.droidlink.app.service.MirrorService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(ctx, STATUS)
            .setSmallIcon(R.drawable.ic_stat_ayphone)
            .setContentTitle("Mirroring to your Mac")
            .setContentText("Your screen is visible on your Mac")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    /** Fallback when AyPhone can't open the sharing prompt itself (no "Display over other apps"). */
    fun showMirrorPrompt(ctx: Context, intent: Intent) {
        post(ctx, "Mirror to your Mac", "Tap to share your screen with your Mac", intent)
    }

    fun showLaunch(ctx: Context, appName: String, intent: Intent) {
        post(ctx, "Open $appName", "Your Mac asked to open $appName. Allow \"Display over other apps\" to skip this tap.", intent)
    }

    /** An alert from AyPhone itself (the Mac's battery…); tapping it opens the app. */
    fun alert(ctx: Context, title: String, text: String) {
        post(ctx, title, text, Intent(ctx, com.droidlink.app.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun post(ctx: Context, title: String, text: String, intent: Intent) {
        val id = nextId.incrementAndGet()
        val pi = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, EVENTS)
            .setSmallIcon(R.drawable.ic_stat_ayphone)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }
}
