import AppKit
import CoreAudio
import os

private let log = Logger(subsystem: "com.ayphone.mac", category: "gestures")

/// Back tap: the phone reports a gesture (double or triple tap on its back, a shake, flipping it
/// face down) and the Mac does what the person's rules say, "When … Action … Do". Rules live
/// here, on the Mac, which knows what's going on; the phone only listens for the gestures that
/// some switched-on rule uses (see `gesturesInUse`).
struct GestureRule: Codable, Identifiable, Equatable {
    enum When: String, Codable, CaseIterable, Identifiable {
        case anytime, video, music, meeting, presenting, app, locked, ringing
        var id: String { rawValue }
        var title: String {
            switch self {
            case .anytime: "At any time"
            case .video: "A video is playing"
            case .music: "Music is playing"
            case .meeting: "In a meeting"
            case .presenting: "Presenting slides"
            case .app: "An app is in front"
            case .locked: "The Mac is locked"
            case .ringing: "The phone is ringing"
            }
        }
        /// When several rules match, the most specific one wins.
        var specificity: Int {
            switch self {
            case .ringing: 7
            case .meeting: 6
            case .presenting: 5
            case .app: 4
            case .video: 3
            case .music: 2
            case .locked: 1
            case .anytime: 0
            }
        }
    }

    enum Gesture: String, Codable, CaseIterable, Identifiable {
        case doubleTap, tripleTap, shake, flip
        var id: String { rawValue }
        var title: String {
            switch self {
            case .doubleTap: "Double tap"
            case .tripleTap: "Triple tap"
            case .shake: "Shake"
            case .flip: "Flip face down"
            }
        }
    }

    enum Action: String, Codable, CaseIterable, Identifiable {
        case playPause, next, previous, volumeUp, volumeDown, muteMac
        case meetingMic, meetingCamera
        case nextSlide, previousSlide
        case screenshot, lock, findMac, openApp, shortcut
        case declineCall
        var id: String { rawValue }
        var title: String {
            switch self {
            case .playPause: "Play / pause"
            case .next: "Next track"
            case .previous: "Previous track"
            case .volumeUp: "Volume up"
            case .volumeDown: "Volume down"
            case .muteMac: "Mute / unmute the Mac"
            case .meetingMic: "Mute / unmute my mic"
            case .meetingCamera: "Camera on / off"
            case .nextSlide: "Next slide"
            case .previousSlide: "Previous slide"
            case .screenshot: "Take a screenshot"
            case .lock: "Lock the Mac"
            case .findMac: "Ring the Mac"
            case .openApp: "Open an app"
            case .shortcut: "Run a Shortcut"
            case .declineCall: "Decline the call"
            }
        }
        /// Groups for the menu.
        static let groups: [(String, [Action])] = [
            ("Media", [.playPause, .next, .previous, .volumeUp, .volumeDown, .muteMac]),
            ("Meetings", [.meetingMic, .meetingCamera]),
            ("Slides", [.nextSlide, .previousSlide]),
            ("Mac", [.screenshot, .lock, .findMac, .openApp, .shortcut]),
            ("Phone", [.declineCall]),
        ]
    }

    var id = UUID()
    var on = true
    var when: When
    var gesture: Gesture
    var action: Action
    /// The app for "An app is in front" (bundle ID).
    var whenApp: String?
    /// The app for "Open an app" (bundle ID).
    var openApp: String?
    /// The Shortcut's name for "Run a Shortcut".
    var shortcut: String?

    static let starters: [GestureRule] = [
        GestureRule(when: .video, gesture: .doubleTap, action: .playPause),
        GestureRule(when: .music, gesture: .doubleTap, action: .playPause),
        GestureRule(when: .music, gesture: .tripleTap, action: .next),
        GestureRule(when: .meeting, gesture: .doubleTap, action: .meetingMic),
        GestureRule(when: .presenting, gesture: .doubleTap, action: .nextSlide),
        GestureRule(when: .presenting, gesture: .tripleTap, action: .previousSlide),
        GestureRule(when: .ringing, gesture: .flip, action: .declineCall),
        GestureRule(when: .anytime, gesture: .tripleTap, action: .screenshot),
    ]
}

@MainActor
final class Gestures: ObservableObject {
    @Published var rules: [GestureRule] {
        didSet {
            save()
            onRulesChange()
        }
    }

    // What's going on, from AppState.
    var nowPlaying: () -> NowPlaying.State = { NowPlaying.State() }
    var frontApp: () -> String? = { nil }
    /// The screen is locked (from macOS's lock and unlock announcements).
    private var locked = false
    var phoneRinging: () -> Bool = { false }
    // What it can do, from AppState.
    var callAction: (String) -> Void = { _ in }
    var findMac: () -> Void = {}
    var toast: (String, String) -> Void = { _, _ in }
    /// The rules changed: tell the phone which gestures to listen for.
    var onRulesChange: () -> Void = {}

    init() {
        if let data = UserDefaults.standard.data(forKey: "gestureRules"),
           let saved = try? JSONDecoder().decode([GestureRule].self, from: data) {
            rules = saved
        } else {
            rules = GestureRule.starters
        }
        let center = DistributedNotificationCenter.default()
        center.addObserver(forName: .init("com.apple.screenIsLocked"), object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.locked = true }
        }
        center.addObserver(forName: .init("com.apple.screenIsUnlocked"), object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.locked = false }
        }
    }

    private func save() {
        if let data = try? JSONEncoder().encode(rules) { UserDefaults.standard.set(data, forKey: "gestureRules") }
    }

    /// Gestures some switched-on rule uses: the phone listens only for these.
    var gesturesInUse: [String] {
        Array(Set(rules.filter(\.on).map(\.gesture.rawValue))).sorted()
    }

    /// The earlier switched-on rule that already covers this one (same When, same app for
    /// "An app is in front", same gesture), so this one never runs; nil if it's unique.
    func shadowingRule(of rule: GestureRule) -> GestureRule? {
        guard rule.on, let index = rules.firstIndex(where: { $0.id == rule.id }) else { return nil }
        return rules[..<index].first {
            $0.on && $0.when == rule.when && $0.gesture == rule.gesture &&
                ($0.when != .app || $0.whenApp == rule.whenApp)
        }
    }

    // MARK: Context

    private static let presentationApps: Set<String> = ["com.apple.iWork.Keynote", "com.microsoft.Powerpoint"]
    private static let meetingApps: [(bundle: String, mic: String, camera: String)] = [
        ("com.microsoft.teams2", "cmd+shift+m", "cmd+shift+o"),
        ("com.microsoft.teams", "cmd+shift+m", "cmd+shift+o"),
        ("us.zoom.xos", "cmd+shift+a", "cmd+shift+v"),
        ("Cisco-Systems.Spark", "cmd+shift+m", "cmd+shift+v"),
        ("com.webex.meetingmanager", "cmd+shift+m", "cmd+shift+v"),
        ("com.tinyspeck.slackmacgap", "cmd+shift+space", ""),
    ]
    private static let browsers: Set<String> = [
        "com.google.Chrome", "com.apple.Safari", "company.thebrowser.Browser", "com.microsoft.edgemac",
        "org.mozilla.firefox", "com.brave.Browser", "com.operasoftware.Opera",
    ]

    /// Something is using the microphone: the sign of a call or meeting in any app or browser tab.
    private static var microphoneInUse: Bool {
        var device = AudioObjectID(0)
        var size = UInt32(MemoryLayout<AudioObjectID>.size)
        var address = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDefaultInputDevice,
                                                 mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
        guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &address, 0, nil, &size, &device) == noErr else { return false }
        var running: UInt32 = 0
        size = UInt32(MemoryLayout<UInt32>.size)
        address.mSelector = kAudioDevicePropertyDeviceIsRunningSomewhere
        guard AudioObjectGetPropertyData(device, &address, 0, nil, &size, &running) == noErr else { return false }
        return running != 0
    }

    /// A meeting app that's running, the one in front first.
    private func meetingApp() -> (bundle: String, mic: String, camera: String)? {
        let running = Set(NSWorkspace.shared.runningApplications.compactMap(\.bundleIdentifier))
        if let front = frontApp(), let app = Self.meetingApps.first(where: { $0.bundle == front }) { return app }
        return Self.meetingApps.first { running.contains($0.bundle) }
    }

    private func holds(_ rule: GestureRule) -> Bool {
        let playing = nowPlaying()
        switch rule.when {
        case .anytime: return true
        case .video: return playing.playing && playing.isVideo
        case .music: return playing.playing && !playing.isVideo
        case .meeting: return Self.microphoneInUse && (meetingApp() != nil || Self.browsers.contains(frontApp() ?? ""))
        case .presenting: return Self.presentationApps.contains(frontApp() ?? "")
        case .app: return rule.whenApp != nil && rule.whenApp == frontApp()
        case .locked: return locked
        case .ringing: return phoneRinging()
        }
    }

    // MARK: Gestures

    /// A gesture from the phone: the most specific switched-on rule that fits now, if any.
    func handle(_ name: String) {
        guard let gesture = GestureRule.Gesture(rawValue: name) else { return }
        let fitting = rules.filter { $0.on && $0.gesture == gesture && holds($0) }
        // The most specific wins; among equals, the one higher in the list (max keeps the first).
        guard let rule = fitting.max(by: { $0.when.specificity < $1.when.specificity }) else {
            log.notice("\(name, privacy: .public): no rule fits")
            return
        }
        log.notice("\(name, privacy: .public) → \(rule.action.rawValue, privacy: .public) (when \(rule.when.rawValue, privacy: .public))")
        perform(rule)
    }

    private func perform(_ rule: GestureRule) {
        switch rule.action {
        case .playPause: MacRemote.media("playPause")
        case .next: MacRemote.media("next")
        case .previous: MacRemote.media("previous")
        case .volumeUp: MacRemote.media("volumeUp")
        case .volumeDown: MacRemote.media("volumeDown")
        case .muteMac: MacInfo.setOutputMuted(!MacInfo.outputMuted)
        case .meetingMic, .meetingCamera:
            if let app = meetingApp() {
                let combo = rule.action == .meetingMic ? app.mic : app.camera
                guard !combo.isEmpty else { return }
                // Meeting shortcuts only work with the meeting in front.
                NSRunningApplication.runningApplications(withBundleIdentifier: app.bundle).first?.activate()
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { Deck.press(combo) }
            } else if Self.browsers.contains(frontApp() ?? "") {
                // Google Meet in a browser tab.
                Deck.press(rule.action == .meetingMic ? "cmd+d" : "cmd+e")
            }
        case .nextSlide: Deck.press("right")
        case .previousSlide: Deck.press("left")
        case .screenshot: Deck.press("cmd+shift+3")
        case .lock: MacRemote.lock()
        case .findMac: findMac()
        case .openApp:
            guard let bundle = rule.openApp, let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: bundle) else { return }
            NSWorkspace.shared.openApplication(at: url, configuration: NSWorkspace.OpenConfiguration())
        case .shortcut:
            guard let name = rule.shortcut, !name.isEmpty else { return }
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/shortcuts")
            p.arguments = ["run", name]
            try? p.run()
        case .declineCall: callAction("decline")
        }
    }

    /// The Mac's Shortcuts, for the "Run a Shortcut" menu.
    nonisolated static func shortcutNames() -> [String] {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/shortcuts")
        p.arguments = ["list"]
        let pipe = Pipe()
        p.standardOutput = pipe
        p.standardError = FileHandle.nullDevice
        guard (try? p.run()) != nil else { return [] }
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        return String(decoding: data, as: UTF8.self).split(separator: "\n").map(String.init).sorted()
    }
}
