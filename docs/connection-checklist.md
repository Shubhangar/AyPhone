# Connection checklist

Every connection problem AyPhone has had, and what must stay true. Check this list before
changing anything in the link (`android/.../link/`, `LinkService`, `mac/.../LinkServer`,
`BluetoothBridge`, `AyPhoneBluetooth`, `AppState` sleep/wake handling, `Power`), and test the
scenarios a change could touch before releasing it.

| # | Scenario | Must happen | Broke before because |
|---|---|---|---|
| 1 | Phone and Mac on the same Wi-Fi | Connects within seconds; only to the paired Mac | Other people's AyPhone Macs on office Wi-Fi: the phone followed their beacons and never fell back (fixed: beacon name check, hang-up hosts skipped) |
| 2 | Different Wi-Fi networks, or Wi-Fi that keeps devices apart | Falls back to Bluetooth (~30 s after a drop) | See 1; slow detection (fixed: 10 s ping, straight to Bluetooth after a silent drop) |
| 3 | Back on the same Wi-Fi while on Bluetooth | Moves to Wi-Fi within ~10 s (phone awake) | Checked only every 45 s |
| 4 | Mac changes Wi-Fi network | Mac shows disconnected at once; phone follows (Bluetooth or the new Wi-Fi) | Waited for a 75 s silence |
| 5 | Lid closed / Mac asleep | No connections, **no Bluetooth wakes** (pmset log shows no `bluetooth-pcie` DarkWakes from AyPhone) | A lid close without a "will sleep" notice left AyPhone thinking the Mac was awake; the phone's silent-drop → Bluetooth retry woke the Mac every ~45 s (fixed: `Power.fullyAwake` checked at hello and in the watchdog) |
| 6 | Mac wakes (lid opened) | Phone reconnects within seconds, also on Bluetooth-only networks | Phone ignored the Mac's Bluetooth reconnect after a sleep notice (fixed: accepted after 30 s; hands-free reconnect counts). The hands-free link can survive the sleep, so the phone saw no sign at all (fixed: 6 s after waking without the phone, the Mac reconnects hands-free, never during a call) |
| 7 | Mac Bluetooth stuck after a wake | Phone warns "Turn Bluetooth off and on on your Mac" | Silent failure (fixed: warning after 3 refused/unanswered tries while the radios are connected) |
| 8 | USB cable plugged in | Connects over USB (adb reverse) | — |
| 9 | Connection setting: Automatic / Wi-Fi / Bluetooth | Switches within seconds; Wi-Fi never uses Bluetooth; Bluetooth never upgrades | — |
| 10 | GitHub and Play versions both installed | Home card asks to remove one | Two apps would fight over the Mac |
| 11 | App update | Pairing and permissions kept; no setup screens | Setup came back when one permission was missing |
| 12 | Phone dozing (screen off) | Stays connected; may stay on Bluetooth until woken | — (expected; Android pauses timers) |
| 13 | Networks that pass traffic one way only (Mac can reach the phone, not the reverse) | Falls back to Bluetooth within ~10 s | The Mac's beacon reached the phone (via the router, from a router address), so the phone kept waiting for Wi-Fi and never tried Bluetooth (fixed: a beacon from an address that doesn't answer doesn't hold Bluetooth back) |

How to check quickly:
- Mac link log: `log show --last 30m --info --predicate 'subsystem == "com.ayphone.mac" AND category IN {"link","bluetooth"}' --style compact`
- Mac wakes: `pmset -g log | grep -E "DarkWake|Wake from|Sleep  "`
- Phone: `adb logcat -d -s AyPhone:V`
