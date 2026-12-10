import AppKit
import os

private let log = Logger(subsystem: "com.ayphone.mac", category: "dial")

/// The phone as a dial: turn the phone (lying flat) or the knob on its screen, and the Mac zooms,
/// changes slides, skips through a video, changes the volume or scrolls, depending on what's in
/// front and what's playing. The Mac tells the phone the mode (its name and how many degrees make
/// one step); the phone counts steps, ticks, and sends them here.
@MainActor
enum Dial {
    enum Mode: String {
        case zoom, slides, scrub, volume, scroll

        var title: String {
            switch self {
            case .zoom: "Zoom"
            case .slides: "Slides"
            case .scrub: "Skip"
            case .volume: "Volume"
            case .scroll: "Scroll"
            }
        }
        /// Degrees of turn per step: fine for scrolling, deliberate for slides.
        var degreesPerStep: Double {
            switch self {
            case .zoom: 12
            case .slides: 25
            case .scrub: 15
            case .volume: 6
            case .scroll: 3
            }
        }
        /// What tapping the middle of the dial does.
        var pressTitle: String? {
            switch self {
            case .scrub, .volume: "Play / pause"
            default: nil
            }
        }
    }

    private static let zoomApps: Set<String> = ["com.figma.Desktop", "com.bohemiancoding.sketch3", "com.adobe.illustrator", "com.adobe.Photoshop", "com.apple.Preview"]
    private static let slideApps: Set<String> = ["com.apple.iWork.Keynote", "com.microsoft.Powerpoint"]
    private static let videoApps: Set<String> = ["com.apple.QuickTimePlayerX", "org.videolan.vlc", "com.colliderli.iina", "com.apple.TV"]

    static func mode(front: String?, playing: NowPlaying.State) -> Mode {
        if let front, zoomApps.contains(front) { return .zoom }
        if let front, slideApps.contains(front) { return .slides }
        if playing.playing && playing.isVideo { return .scrub }
        if let front, videoApps.contains(front) { return .scrub }
        if playing.playing { return .volume }
        return .scroll
    }

    /// The phone's dial turned by `steps` (positive is clockwise).
    static func turn(_ steps: Int, mode: Mode) {
        guard steps != 0 else { return }
        let forward = steps > 0
        switch mode {
        case .zoom:
            for _ in 0..<abs(steps) { Deck.press(forward ? "cmd+=" : "cmd+-") }
        case .slides:
            for _ in 0..<abs(steps) { Deck.press(forward ? "right" : "left") }
        case .scrub:
            for _ in 0..<abs(steps) { Deck.press(forward ? "right" : "left") }
        case .volume:
            MacRemote.setOutputVolume(MacRemote.outputVolume + steps * 2)
        case .scroll:
            // Clockwise scrolls down the page, like turning a wheel away from you.
            MacRemote.scroll(dx: 0, dy: Double(-steps) * 28)
        }
    }

    static func press(mode: Mode) {
        guard mode.pressTitle != nil else { return }
        MacRemote.media("playPause")
    }
}
