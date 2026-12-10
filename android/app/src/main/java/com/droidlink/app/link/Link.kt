package com.droidlink.app.link

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.SystemClock
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.droidlink.app.Notifications
import com.droidlink.app.feature.FileReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors

fun msg(type: String): JSONObject = JSONObject().put("type", type)

/** One open link to the Mac, over a TCP socket (USB/Wi-Fi) or a Bluetooth RFCOMM socket. */
private class Conn(
    val input: InputStream,
    val output: OutputStream,
    val closer: Closeable,
    val host: String,
    val label: String,
)

/**
 * The connection to the Mac. Tries USB (127.0.0.1 via `adb reverse`), then Wi-Fi (Bonjour,
 * the Mac's beacon, remembered addresses, a network search), and finally Bluetooth for
 * networks that block devices from reaching each other. Reconnects with backoff.
 */
object Link {
    enum class State { Unpaired, Disconnected, Connecting, Connected }

    private const val TAG = "AyPhone"
    private const val MAX_FRAME = 16 * 1024 * 1024
    private const val USB_HOST = "127.0.0.1"
    private const val BLUETOOTH = "bluetooth"
    private const val QUICK_BLUETOOTH_RETRIES = 4
    /** Tries in a row without reaching AyPhone on the Mac before waiting for a sign it's back. */
    private const val MISSES_BEFORE_WAITING = 3
    /** How long the Mac gets to answer `auth`; a sleeping one never does. */
    private const val HANDSHAKE_TIMEOUT = 20_000L
    /** The Mac's "AyPhone" Bluetooth service (must match BluetoothLinkServer.serviceUUID on the Mac). */
    private val BLUETOOTH_SERVICE: UUID = UUID.fromString("6f3c1a52-8b7e-4d2a-9c1e-5a7f0b3d2e91")

    val state = MutableStateFlow(State.Disconnected)
    val macName = MutableStateFlow<String?>(null)
    /** "MacBook Pro", "Mac mini"… as the Mac reports it. */
    val macModel = MutableStateFlow<String?>(null)
    /** The Mac's battery; null on Macs without one (or older Mac apps). */
    val macBattery = MutableStateFlow<MacBattery?>(null)
    val transport = MutableStateFlow<String?>(null)

    /** How to reach the Mac: the person's choice in Settings → Connection. */
    enum class Mode(val key: String) { Auto("auto"), WiFi("wifi"), Bluetooth("bluetooth") }
    val mode = MutableStateFlow(Mode.Auto)

    /** Bluetooth reaches the Mac but its AyPhone service doesn't answer: macOS's Bluetooth is
     *  stuck (it happens after some wakes), and turning it off and on fixes it. */
    val macBluetoothStuck = MutableStateFlow(false)
    private var bluetoothStuckFails = 0

    data class MacBattery(val level: Int, val charging: Boolean)
    /** Whether the Mac's sound is muted (its Quick toggle); null until the Mac says. */
    val macMuted = MutableStateFlow<Boolean?>(null)

    /** What the Mac is playing (title and artist may be empty), for the play/pause button. */
    data class MacNowPlaying(val playing: Boolean, val title: String, val artist: String)
    val macNowPlaying = MutableStateFlow(MacNowPlaying(false, "", ""))

    /** The Deck: buttons for the app in front on the Mac (see DeckActivity). */
    data class DeckButton(
        val id: String, val label: String, val icon: String,
        /** Heading it's grouped under; "primary" / "danger" for the big buttons; the shortcut (⌥⌘K). */
        val section: String?, val style: String?, val hint: String?,
    )
    data class MacDeck(
        val name: String, val pkg: String, val hasLayout: Boolean, val buttons: List<DeckButton>,
        /** The app's icon (PNG) and main colour, for the header and tint. */
        val icon: ByteArray?, val color: Int?,
    )
    val macDeck = MutableStateFlow(MacDeck("Your Mac", "", false, emptyList(), null, null))
    /** "While you were away" on the Mac: whether it can (Apple Intelligence) and whether it's on. */
    val macAwayAvailable = MutableStateFlow(false)
    val macAwayEnabled = MutableStateFlow(false)

    /** The Mac's main screen in points, for the Pad's drawing area. */
    val macScreen = MutableStateFlow(1512 to 982)
    /** The Mac's answer to a Deck press: done, or not (Accessibility is off). */
    val deckDone = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 8)

    /** Hosts that accepted a connection but failed the pairing handshake (another computer), with when. */
    private val rejected = HashMap<String, Long>()
    private var lastScan = 0L
    /** When the last Bluetooth attempt started or ended (see [macNearby]). */
    @Volatile private var lastBluetoothTry = 0L
    /** When Bluetooth may be tried next (see [connect]). */
    private var nextBluetoothTry = 0L
    /**
     * The Mac is asleep or away: it said it's going to sleep, or several tries found no AyPhone
     * answering. The phone then stops trying (each try over Bluetooth wakes a sleeping Mac) and
     * waits for a sign it's back: its Wi-Fi announcement, its Bluetooth reconnecting to this
     * phone, the phone being unlocked, or a network coming up. See [poke] and [macNearby].
     */
    @Volatile private var macAsleep = false
    /** Tries in a row that didn't reach AyPhone on the Mac. */
    private var misses = 0
    /** When the Mac's beacon was last heard: Wi-Fi reaches it on this network. */
    @Volatile private var lastBeaconAt = 0L
    /** A beacon sender that didn't answer a connection: on networks that let traffic through one
     *  way only (the Mac can reach the phone, the phone not the Mac), its beacon still arrives
     *  and must not hold Bluetooth back. Cleared once Wi-Fi reaches the Mac again. */
    @Volatile private var oneWayHost: String? = null
    /** When the Mac last sent anything on this link (uptime; see the heartbeat in [session]). */
    @Volatile private var lastFrameAt = 0L
    /** The last link stopped answering mid-session: the Mac was awake a moment ago, so if it
     *  isn't on this Wi-Fi it most likely changed networks or left it, and Bluetooth comes first. */
    @Volatile private var linkWentSilent = false
    /** After the Mac turns the phone away as it goes to sleep, ignore signs it's back for a
     *  moment (Bonjour still answers for it while it falls asleep), all but its beacon. */
    @Volatile private var quietUntil = 0L
    /** The Mac said it's going to sleep (not just stopped answering); cleared when it's back. */
    @Volatile private var toldAsleep = false
    /** When the Mac last said it's going to sleep. */
    @Volatile private var toldAsleepAt = 0L
    /** Quick Bluetooth retries left after a link that dropped right away (see [run]). */
    private var bluetoothQuickRetries = QUICK_BLUETOOTH_RETRIES

    /** Latest address of our Mac found over Bonjour or its broadcast beacon; set by [Discovery]. */
    @Volatile var discoveredHost: String? = null

    lateinit var context: Context
        private set
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val writeLock = Any()
    private val writer = Executors.newSingleThreadExecutor()
    @Volatile private var conn: Closeable? = null
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var crypto: LinkCrypto? = null
    private var loop: Job? = null
    /** Wakes the reconnect loop early (Mac re-announced itself, network came back). */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** Set when USB accepted the socket but nothing answered (adb forwarding with the Mac app closed). */
    @Volatile private var skipUsbOnce = false

    val isConnected: Boolean get() = state.value == State.Connected

    fun init(ctx: Context) {
        context = ctx.applicationContext
        if (Pairing.load(context) == null) state.value = State.Unpaired
    }

    @Synchronized
    fun start() {
        val saved = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("connection", null)
        mode.value = Mode.entries.firstOrNull { it.key == saved } ?: Mode.Auto
        if (loop?.isActive == true) return
        loop = scope.launch { run() }
    }

    @Synchronized
    fun stop() {
        loop?.cancel()
        loop = null
        closeSocket()
        macName.value = null
        macModel.value = null
        macBattery.value = null
        state.value = if (Pairing.load(context) == null) State.Unpaired else State.Disconnected
    }

    /** The Mac announced itself while this link looks fine: it doesn't have us, so the link is
     *  probably dead. A ping finds out right away (the Mac answers a dead connection with a reset). */
    fun checkAlive() {
        send(msg("ping"))
    }

    /** The Mac's beacon arrived while not connected. */
    fun beaconHeard() {
        lastBeaconAt = SystemClock.elapsedRealtime()
        // The Mac only sends it while awake, so it ends the quiet spell straight away.
        quietUntil = 0
        poke()
    }

    /** The Mac may be reachable (it announced itself, a network came up): try now. */
    fun poke() {
        if (state.value != State.Connecting || SystemClock.elapsedRealtime() < quietUntil) return
        macAsleep = false
        misses = 0
        wake.trySend(Unit)
    }

    /** The Mac may be in Bluetooth range and awake (its Bluetooth just connected to this phone,
     *  or the phone was unlocked): try now, Bluetooth included. */
    fun macNearby(fromBluetooth: Boolean = false) {
        if (state.value != State.Connecting) return
        // Our own attempt connects the radios too: that's not the Mac showing up. Right after it
        // said it's going to sleep, its Bluetooth is still settling, so not that either. Later,
        // its Bluetooth reconnecting means it woke (it reconnects only on a full wake), and on
        // networks that keep devices apart that's the only sign there is: the Wi-Fi beacon never
        // arrives.
        val now = SystemClock.elapsedRealtime()
        if (fromBluetooth && (now - lastBluetoothTry < 20_000 || (toldAsleep && now - toldAsleepAt < 30_000))) return
        nextBluetoothTry = 0
        poke()
    }

    /** Remembers the choice and reconnects with it now (an open link that doesn't fit drops). */
    fun setMode(m: Mode) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("connection", m.key).apply()
        mode.value = m
        val onBluetooth = transport.value == "Bluetooth"
        if (state.value == State.Connected && (m == Mode.WiFi && onBluetooth || m == Mode.Bluetooth && !onBluetooth)) closeSocket()
        nextBluetoothTry = 0
        macAsleep = false
        misses = 0
        wake.trySend(Unit)
    }

    fun restart() {
        stop()
        start()
    }

    /** Queues a message. Safe from any thread; dropped when not connected. */
    fun send(json: JSONObject) {
        if (out == null) return
        writer.execute {
            try {
                sendNow(json)
            } catch (e: IOException) {
                Log.w(TAG, "send failed: $e")
                closeSocket()
            }
        }
    }

    /** Writes a message immediately, blocking. Use from background threads only. */
    @Throws(IOException::class)
    fun sendNow(json: JSONObject) {
        synchronized(writeLock) {
            val o = out ?: throw IOException("not connected")
            val box = crypto!!.seal(json.toString().toByteArray(Charsets.UTF_8))
            o.writeInt(box.size)
            o.write(box)
            o.flush()
        }
    }

    private suspend fun run() {
        var backoff = 1_000L
        while (currentCoroutineContext().isActive) {
            val pairing = Pairing.load(context)
            if (pairing == null) {
                state.value = State.Unpaired
                return
            }
            state.value = State.Connecting
            val connected = connect(pairing)
            var authenticated = false
            var retrySoon = false
            if (connected != null) {
                var wrongKey = false
                val host = connected.host
                val openedAt = SystemClock.elapsedRealtime()
                try {
                    session(connected, pairing) {
                        authenticated = true
                        if (host != USB_HOST && host != BLUETOOTH) Pairing.rememberHost(context, host)
                    }
                } catch (e: Exception) {
                    Log.i(TAG, "session ended: $e")
                    wrongKey = !authenticated && e is java.security.GeneralSecurityException
                }
                closeSocket()
                FileReceiver.abortAll(context)
                macName.value = null
                macModel.value = null
                macBattery.value = null
                transport.value = null
                if (currentCoroutineContext().isActive) state.value = State.Connecting
                if (authenticated) backoff = 1_000L
                if (host == USB_HOST && !authenticated) skipUsbOnce = true
                // Another computer with this port open, such as someone else's Mac running AyPhone
                // on a shared network: it hangs up on our key. Skip it for a while so the phone gets
                // on to its own Mac (or Bluetooth). Our Mac's own addresses are spared: asleep, it
                // can accept a connection and drop it without answering.
                if (host != USB_HOST && host != BLUETOOTH && !authenticated &&
                    (wrongKey || host !in pairing.hosts)
                ) rejected[host] = SystemClock.elapsedRealtime()
                // Connected over Bluetooth, but AyPhone on the Mac never answered. (A link that
                // drops within seconds is a just-woken Mac still setting up: retried below.)
                if (host == BLUETOOTH && !authenticated && !wrongKey && SystemClock.elapsedRealtime() - openedAt >= 10_000) bluetoothFailed(pairing)
                if (host == BLUETOOTH) {
                    // While the Mac is still connecting its hands-free (calls) link to this phone,
                    // macOS hands our new channel to that instead and it drops. That passes in a few
                    // seconds, so retry soon rather than waiting out the usual minute.
                    if (!macAsleep && SystemClock.elapsedRealtime() - openedAt < 10_000 && bluetoothQuickRetries > 0) {
                        bluetoothQuickRetries--
                        nextBluetoothTry = SystemClock.elapsedRealtime() + 8_000
                        retrySoon = true
                    } else if (authenticated) {
                        bluetoothQuickRetries = QUICK_BLUETOOTH_RETRIES
                    }
                }
            }
            // (A sleeping Mac can even accept a connection, briefly awake in the dark, without
            // AyPhone answering: only a finished handshake counts.)
            if (authenticated) misses = 0 else if (!retrySoon && ++misses >= MISSES_BEFORE_WAITING) macAsleep = true
            // Sleep until the backoff expires or something suggests the Mac is reachable again;
            // once it's asleep or away, only such a sign.
            if (macAsleep) {
                Log.i(TAG, "Mac asleep or away; waiting for it to show up")
                wake.receive()
                Log.i(TAG, "Mac showed up; reconnecting")
                backoff = 1_000L
            } else {
                val poked = withTimeoutOrNull(backoff) { wake.receive() } != null
                backoff = if (poked) 1_000L else (backoff * 2).coerceAtMost(10_000L)
            }
        }
    }

    /**
     * Finds the Mac, most likely first: USB, then where Bonjour or the Mac's broadcast beacon
     * says it is, then every address it was reached at before, and finally (when none of those
     * answer, e.g. on a new network that blocks discovery) a quick search of this Wi-Fi, and
     * last of all Bluetooth, for networks that keep devices from reaching each other.
     * Whatever answers still has to pass the encrypted pairing handshake in [session].
     */
    private suspend fun connect(p: PairingInfo): Conn? {
        val now = SystemClock.elapsedRealtime()
        rejected.entries.removeAll { now - it.value > 10 * 60_000 }
        // Bluetooth only: straight there, a little more often than as a fallback (it's the only way).
        if (mode.value == Mode.Bluetooth) {
            if (now < nextBluetoothTry) return null
            nextBluetoothTry = now + 15_000
            lastBluetoothTry = now
            return openBluetooth(p).also { lastBluetoothTry = SystemClock.elapsedRealtime() }
        }
        // Addresses from other networks (home, when at the office) can't answer: each would
        // cost its 2-second timeout. (Unknown network: try them all.)
        val subnet = ownSubnet()
        val candidates = buildList {
            if (!skipUsbOnce) add(USB_HOST)
            discoveredHost?.let(::add)
            addAll(p.hosts.filter { subnet == null || it.startsWith(subnet) })
        }.distinct().filter { it !in rejected }
        skipUsbOnce = false
        // The Mac just announced itself from there: it's waking up, give it a few tries.
        val heard = discoveredHost?.takeIf { now - lastBeaconAt < 10_000 && it !in rejected }
        if (heard != null) {
            repeat(2) {
                open(heard, p.port, 1_500)?.let {
                    oneWayHost = null
                    Log.i(TAG, "reached $heard")
                    return it
                }
            }
        }
        for (host in candidates) {
            open(host, p.port, if (host == USB_HOST) 600 else 2_000)?.let {
                if (host != USB_HOST) oneWayHost = null
                Log.i(TAG, "reached $host")
                return it
            }
        }
        Log.i(TAG, "no answer from ${candidates.joinToString()}")
        // The beacon came from somewhere this phone can't connect to: it proves nothing about Wi-Fi.
        discoveredHost?.let { host ->
            if (now - lastBeaconAt < 60_000 && host in candidates && oneWayHost != host) {
                Log.i(TAG, "the Mac's beacon arrives from $host but it can't be reached there; Bluetooth isn't held back")
                oneWayHost = host
            }
        }
        // The Wi-Fi link just went silent and the Mac isn't at its addresses: skip the network
        // search and the usual Bluetooth wait, and go straight to Bluetooth.
        if (linkWentSilent && mode.value == Mode.Auto) {
            linkWentSilent = false
            nextBluetoothTry = now + 60_000
            lastBluetoothTry = now
            openBluetooth(p).also { lastBluetoothTry = SystemClock.elapsedRealtime() }?.let { return it }
        }
        if (now - lastScan > 30_000) {
            lastScan = now
            for (host in scanSubnet(p.port)) {
                if (host in candidates || host in rejected) continue
                Log.i(TAG, "found a candidate Mac at $host by searching the network")
                open(host, p.port, 2_000)?.let { return it }
            }
        }
        // Bluetooth attempts make the phone and Mac connect and disconnect at the radio level
        // (visible in Bluetooth settings), and each one wakes a sleeping Mac. So at most once a
        // minute (unless the Mac just showed up over Bluetooth, see [macNearby]).
        if (mode.value == Mode.WiFi) return null
        if (now < nextBluetoothTry) return null
        // On a network where the Mac's beacon gets through, Wi-Fi works: when it doesn't answer
        // yet (the Mac only just woke), its next beacon brings the phone back sooner than
        // Bluetooth would.
        if (now - lastBeaconAt < 60_000 && discoveredHost != oneWayHost) return null
        nextBluetoothTry = now + 60_000
        lastBluetoothTry = now
        return openBluetooth(p).also { lastBluetoothTry = SystemClock.elapsedRealtime() }
    }

    private fun open(host: String, port: Int, timeoutMs: Int): Conn? = try {
        val s = Socket().apply {
            connect(InetSocketAddress(host, port), timeoutMs)
            tcpNoDelay = true
            keepAlive = true
            soTimeout = 45_000
        }
        val label = if (host == USB_HOST) "USB" else "Wi-Fi"
        transport.value = label
        Conn(s.getInputStream(), s.getOutputStream(), s, host, label)
    } catch (e: IOException) {
        null
    }

    /** RFCOMM to the paired Mac's "AyPhone" Bluetooth service (paired computers, the Mac's name first). */
    private fun openBluetooth(p: PairingInfo): Conn? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        if (!adapter.isEnabled) return null
        val computers = try {
            val all = adapter.bondedDevices
                .filter { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER }
            // Just the paired Mac when it's there by name: each other computer costs seconds.
            all.filter { it.name == p.macName }.ifEmpty { all }
        } catch (e: SecurityException) {
            return null
        }
        for (device in computers) {
            try {
                // (No cancelDiscovery(): AyPhone never scans, and that call needs the scan permission.)
                val s = device.createRfcommSocketToServiceRecord(BLUETOOTH_SERVICE)
                s.connect()
                Log.i(TAG, "connected to ${device.name} over Bluetooth")
                transport.value = "Bluetooth"
                return Conn(s.inputStream, s.outputStream, s, BLUETOOTH, "Bluetooth")
            } catch (e: Exception) {
                Log.i(TAG, "no AyPhone Bluetooth service on ${device.name}: $e")
                // The radios are connected (so the Mac is awake and near), yet its service
                // doesn't answer: after a few of these in a row, say what fixes it.
                if (radioConnected(device)) bluetoothFailed(p)
            }
        }
        return null
    }

    /** A Bluetooth attempt reached the Mac's radio but not AyPhone (refused, or no handshake):
     *  after a few in a row, say what fixes it. A Mac turning us away while asleep answers the
     *  handshake, so it doesn't count. */
    private fun bluetoothFailed(p: PairingInfo) {
        if (++bluetoothStuckFails < 3 || macBluetoothStuck.value) return
        Log.i(TAG, "Mac's Bluetooth looks stuck")
        macBluetoothStuck.value = true
        com.droidlink.app.Notifications.macBluetoothStuck(context, p.macName)
    }

    /** Whether the phone is connected to [device] at the radio level (hidden API, so best effort). */
    private fun radioConnected(device: android.bluetooth.BluetoothDevice): Boolean = try {
        device.javaClass.getMethod("isConnected").invoke(device) as Boolean
    } catch (_: Exception) {
        false
    }

    /** While on Bluetooth: is the Mac reachable over USB or Wi-Fi again? */
    private fun fasterLinkAvailable(p: PairingInfo): Boolean {
        val subnet = ownSubnet()
        val candidates = buildList {
            add(USB_HOST)
            discoveredHost?.let(::add)
            addAll(p.hosts.filter { subnet == null || it.startsWith(subnet) })
        }.distinct().filter { it !in rejected }
        return candidates.any { host ->
            try {
                Socket().use { it.connect(InetSocketAddress(host, p.port), if (host == USB_HOST) 400 else 1_500) }
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    /** The phone's own Wi-Fi network as an address prefix ("192.168.10."), if it's on one. */
    private fun ownSubnet(): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val own = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
            ?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress } ?: return null
        return own.hostAddress?.substringBeforeLast('.')?.plus('.')
    }

    /** Every address on the phone's /24 that has AyPhone's port open (about 2 seconds, in parallel). */
    private suspend fun scanSubnet(port: Int): List<String> = coroutineScope {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val own = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
            ?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?: return@coroutineScope emptyList()
        val b = own.address
        val prefix = "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}."
        val self = b[3].toInt() and 0xFF
        (1..254).filter { it != self }.map { i ->
            async(Dispatchers.IO) {
                val ip = prefix + i
                try {
                    Socket().use { it.connect(InetSocketAddress(ip, port), 400) }
                    ip
                } catch (_: IOException) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun readFrame(input: DataInputStream): ByteArray {
        val len = input.readInt()
        if (len <= 28 || len > MAX_FRAME) throw IOException("bad frame length $len")
        return ByteArray(len).also(input::readFully)
    }

    private fun session(link: Conn, p: PairingInfo, onAuthenticated: () -> Unit) {
        val input = DataInputStream(BufferedInputStream(link.input, 64 * 1024))
        val output = DataOutputStream(BufferedOutputStream(link.output, 64 * 1024))
        synchronized(writeLock) { conn = link.closer }
        // The pairing key only opens a session: both sides add a random nonce, and everything
        // after uses a key made from them, so frames recorded from another connection (by
        // someone on the same Wi-Fi, or a fake Mac replaying them) don't open.
        val pairingCrypto = LinkCrypto(p.key)
        val phoneNonce = LinkCrypto.randomNonce()
        val auth = pairingCrypto.seal(msg("auth").put("nonce", Base64.encodeToString(phoneNonce, Base64.NO_WRAP)).toString().toByteArray())
        output.writeInt(auth.size)
        output.write(auth)
        output.flush()
        // (Bluetooth sockets have no read timeout, so close it if the answer doesn't come.)
        val handshakeTimeout = scope.launch {
            delay(HANDSHAKE_TIMEOUT)
            try { link.closer.close() } catch (_: IOException) {}
        }
        val reply = try {
            JSONObject(String(pairingCrypto.open(readFrame(input)), Charsets.UTF_8))
        } finally {
            handshakeTimeout.cancel()
        }
        val macNonce = Base64.decode(reply.optString("nonce"), Base64.DEFAULT)
        if (reply.optString("type") != "authOk" || macNonce.size != LinkCrypto.SESSION_NONCE) throw IOException("bad authOk")
        val c = SessionCrypto(p.key, phoneNonce, macNonce)
        synchronized(writeLock) {
            crypto = c
            out = output
        }
        sendNow(
            msg("hello")
                .put("name", deviceName())
                .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("id", Pairing.deviceId(context))
        )
        // The Mac answers every ping. No answer means the link is dead even if the socket looks
        // open (the Mac changed networks or went out of range, so nothing closes it): drop it now
        // instead of waiting out the read timeout, and find the Mac again. (Uptime, which stops
        // in deep sleep, so a dozing phone doesn't count its own pause as silence.)
        lastFrameAt = SystemClock.uptimeMillis()
        val heartbeat = scope.launch {
            val patience = if (link.label == "Bluetooth") 15_000L else 10_000L
            while (isActive) {
                delay(10_000)
                val sentAt = SystemClock.uptimeMillis()
                send(msg("ping"))
                delay(patience)
                if (lastFrameAt < sentAt) {
                    Log.i(TAG, "no answer to ping in ${patience / 1000}s; link is dead")
                    linkWentSilent = link.label != "Bluetooth"
                    try { link.closer.close() } catch (_: IOException) {}
                    break
                }
            }
        }
        // Bluetooth is the fallback: go back to USB or Wi-Fi as soon as either works again.
        val upgrade = if (link.label == "Bluetooth" && mode.value == Mode.Auto) scope.launch {
            while (isActive) {
                delay(10_000)
                if (fasterLinkAvailable(p)) {
                    Log.i(TAG, "USB or Wi-Fi reachable again; leaving Bluetooth")
                    closeSocket()
                    break
                }
            }
        } else null
        try {
            while (true) {
                val frame = readFrame(input)
                lastFrameAt = SystemClock.uptimeMillis()
                val json = JSONObject(String(c.open(frame), Charsets.UTF_8))
                if (json.optString("type") == "helloOk") {
                    linkWentSilent = false
                    bluetoothStuckFails = 0
                    if (macBluetoothStuck.value) {
                        macBluetoothStuck.value = false
                        com.droidlink.app.Notifications.clearMacBluetoothStuck(context)
                    }
                    macAsleep = false
                    toldAsleep = false
                    misses = 0
                    macName.value = json.optString("name", p.macName)
                    macModel.value = json.optString("model").ifEmpty { null }
                    state.value = State.Connected
                    onAuthenticated()
                    Router.onConnected()
                    continue
                }
                if (json.optString("type") == "macSleep") {
                    // The lid closed: the link is about to drop. Don't keep calling the Mac over
                    // Bluetooth, which wakes it each time; Wi-Fi brings it back when it wakes.
                    macAsleep = true
                    toldAsleep = true
                    toldAsleepAt = SystemClock.elapsedRealtime()
                    quietUntil = SystemClock.elapsedRealtime() + 15_000
                    continue
                }
                if (json.optString("type") == "deck") {
                    val list = json.optJSONArray("deck")
                    val buttons = (0 until (list?.length() ?: 0)).map { i ->
                        val b = list!!.getJSONObject(i)
                        DeckButton(
                            b.optString("id"), b.optString("label"), b.optString("icon"),
                            b.optString("section").ifEmpty { null }, b.optString("style").ifEmpty { null }, b.optString("hint").ifEmpty { null }
                        )
                    }
                    val icon = json.optString("icon").ifEmpty { null }?.let { Base64.decode(it, Base64.DEFAULT) }
                    val color = json.optString("color").ifEmpty { null }?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() }
                    macDeck.value = MacDeck(json.optString("name", "Your Mac"), json.optString("pkg"), json.optBoolean("on"), buttons, icon, color)
                    continue
                }
                if (json.optString("type") == "macFeatures") {
                    macAwayAvailable.value = json.optBoolean("on")
                    macAwayEnabled.value = json.optBoolean("alert")
                    continue
                }
                if (json.optString("type") == "macScreen") {
                    macScreen.value = json.optInt("width", 1512) to json.optInt("height", 982)
                    continue
                }
                if (json.optString("type") == "deckDone") {
                    deckDone.tryEmit(json.optString("id") to json.optBoolean("on", true))
                    continue
                }
                if (json.optString("type") == "macNowPlaying") {
                    macNowPlaying.value = MacNowPlaying(json.optBoolean("playing"), json.optString("title"), json.optString("artist"))
                    continue
                }
                if (json.optString("type") == "macMuted") {
                    macMuted.value = json.optBoolean("on")
                    continue
                }
                if (json.optString("type") == "macBattery") {
                    val before = macBattery.value
                    val now = MacBattery(json.optInt("level"), json.optBoolean("charging"))
                    macBattery.value = now
                    // "Mac battery low" once at 10% unplugged, "fully charged" once at 100% on power.
                    val name = macName.value ?: "Your Mac"
                    if (before != null && !now.charging && now.level <= 10 && before.level > 10) {
                        Notifications.alert(context, "$name battery low", "${now.level}% left. Plug it in soon.")
                    } else if (before != null && now.charging && now.level >= 100 && before.level < 100) {
                        Notifications.alert(context, "$name fully charged", "You can unplug it.")
                    }
                    continue
                }
                try {
                    Router.handle(json)
                } catch (e: Exception) {
                    Log.w(TAG, "handler for ${json.optString("type")} failed", e)
                }
            }
        } finally {
            heartbeat.cancel()
            upgrade?.cancel()
        }
    }

    private fun closeSocket() {
        try { conn?.close() } catch (_: IOException) {}
        synchronized(writeLock) {
            out = null
            crypto = null
            conn = null
        }
    }

    private fun deviceName(): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
}
