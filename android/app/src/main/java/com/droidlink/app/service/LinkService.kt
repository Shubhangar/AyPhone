package com.droidlink.app.service

import android.Manifest
import android.app.Service
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Telephony
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.droidlink.app.Notifications
import com.droidlink.app.feature.Battery
import com.droidlink.app.feature.ClipboardWatcher
import com.droidlink.app.feature.PhoneScreen
import com.droidlink.app.feature.Photos
import com.droidlink.app.ui.MacWidget
import com.droidlink.app.link.Discovery
import com.droidlink.app.link.Link
import com.droidlink.app.link.msg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Foreground service that keeps the Mac connection alive in the background. */
class LinkService : Service() {
    companion object {
        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, LinkService::class.java))
            } catch (e: Exception) {
                // Android 12+ refuses foreground-service starts from the background; the app retries when opened.
                Log.w("AyPhone", "could not start service: $e")
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, LinkService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var discovery: Discovery
    private var smsObserverRegistered = false

    private val smsChanged = Runnable { Link.send(msg("smsChanged")) }
    private val smsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.removeCallbacks(smsChanged)
            handler.postDelayed(smsChanged, 1_000)
        }
    }

    /** A network coming up (Wi-Fi joined, phone woke) is a good moment to retry immediately. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = Link.poke()
    }

    /**
     * Signs the Mac is awake and close by, so the link reconnects without the phone polling a
     * sleeping Mac: its Bluetooth connecting to this phone (it reconnects the hands-free link as
     * it wakes), or the phone's screen coming on or being unlocked.
     */
    private val macNearbyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED || intent.action == BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) {
                // The hands-free (calls) link reconnecting counts too: the radio link may have
                // stayed up while the Mac slept, so only the hands-free link shows it waking.
                if (intent.action == BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED &&
                    intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED
                ) return
                val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                val computer = try {
                    device?.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
                } catch (_: SecurityException) {
                    false
                }
                if (!computer) return
                Link.macNearby(fromBluetooth = true)
                return
            }
            Link.macNearby()
        }
    }

    /** Desk mode opens when the phone is plugged in (if switched on and connected). */
    private val plugIn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = com.droidlink.app.feature.DeskMode.pluggedIn(context)
    }

    /** Back tap: on the screen turning on or off, listen or not (see BackTap). */
    private val screenForBackTap = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            com.droidlink.app.feature.BackTap.update(context)
            if (intent.action == Intent.ACTION_SCREEN_ON) com.droidlink.app.feature.DeskMode.screenOn(context)
        }
    }


    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(
            this, Notifications.STATUS_ID,
            Notifications.status(this, Link.state.value, Link.macName.value, Link.transport.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )
        ContextCompat.registerReceiver(
            this, Battery.receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // Screen and lock changes, for the Mac's ⌘V clipboard fetch (see PhoneScreen).
        registerReceiver(PhoneScreen.receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
        registerReceiver(macNearbyReceiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        registerReceiver(plugIn, IntentFilter(Intent.ACTION_POWER_CONNECTED))
        registerReceiver(screenForBackTap, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        discovery = Discovery(this)
        discovery.listen()
        // Keep the home-screen widget current.
        scope.launch {
            combine(Link.state, Link.macName, Link.transport, Link.macBattery, Link.macMuted) { _, _, _, _, _ -> }
                .combine(Link.macNowPlaying) { _, _ -> }
                .collect { MacWidget.update(this@LinkService) }
        }
        scope.launch {
            combine(Link.state, Link.macName, Link.transport) { s, n, t -> Triple(s, n, t) }
                .collect { (state, name, transport) ->
                    Notifications.updateStatus(this@LinkService, Notifications.status(this@LinkService, state, name, transport))
                    com.droidlink.app.feature.BackTap.update(this@LinkService)
                    // Look for the Mac on Wi-Fi while disconnected, and while on the Bluetooth fallback.
                    if (state == Link.State.Connecting || transport == "Bluetooth") discovery.start() else discovery.stop()
                }
        }
        Link.start()
        // Meeting nudges from this phone's calendars (when switched on).
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            while (true) {
                com.droidlink.app.feature.MeetingNudge.checkPhoneCalendar(this@LinkService)
                kotlinx.coroutines.delay(30_000)
            }
        }
        // Look for a new version now and then (Updates.check notifies once per version).
        scope.launch {
            while (true) {
                // (Checks at most every few hours; a new version downloads in the background on Wi-Fi.)
                com.droidlink.app.feature.Updates.check(this@LinkService)
                kotlinx.coroutines.delay(30 * 60_000L)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Permissions may have been granted since the service started.
        registerSmsObserverIfAllowed()
        Photos.watch(this)
        ClipboardWatcher.start(this)
        Link.start()
        return START_STICKY
    }

    private fun registerSmsObserverIfAllowed() {
        if (smsObserverRegistered) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return
        try {
            contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, smsObserver)
            smsObserverRegistered = true
        } catch (e: SecurityException) {
            Log.w("AyPhone", "SMS observer: $e")
        }
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterReceiver(Battery.receiver)
        try { unregisterReceiver(screenForBackTap) } catch (_: IllegalArgumentException) {}
        try { unregisterReceiver(plugIn) } catch (_: IllegalArgumentException) {}
        com.droidlink.app.feature.BackTap.wanted = emptySet()
        com.droidlink.app.feature.BackTap.update(this)
        unregisterReceiver(PhoneScreen.receiver)
        unregisterReceiver(macNearbyReceiver)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        ClipboardWatcher.stop(this)
        Photos.stop(this)
        if (smsObserverRegistered) contentResolver.unregisterContentObserver(smsObserver)
        handler.removeCallbacksAndMessages(null)
        discovery.close()
        Link.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
