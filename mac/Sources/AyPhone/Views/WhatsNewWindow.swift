import AppKit
import SwiftUI

/// "What's new" after an update: a few cards, each a small looping animation with a line or two.
/// Once per version, and not on a fresh install (pairing covers that).
@MainActor
enum WhatsNew {
    private static let seenKey = "whatsNewSeen"
    private static let launchedKey = "lastLaunchedVersion"
    /// The version whose new features the tour shows. Raise it when the pages change.
    private static let tourVersion = "0.1.22"

    /// Fixes and smaller improvements, newest first: after an update, the entries newer than the
    /// version last shown appear on one page (after the tour, when there's a tour). Add one per
    /// release, in plain words.
    private static let notes: [(version: String, items: [String])] = [
        ("0.1.22", ["Your phone finds this Mac over Bluetooth on networks where Wi-Fi can't reach it, and right after this Mac wakes",
                    "No longer woken by your phone while the lid is shut",
                    "The While you were away card and Find my Mac respond to clicks again"]),
        ("0.1.21", ["New versions download by themselves: click Install now when it says Update ready",
                    "Updating keeps your pairing and permissions",
                    "After an update you only see what's new in it",
                    "Buttons on the overview cards respond to clicks again",
                    "No grey bar across the top in full screen"]),
        ("0.1.20", ["Your phone connects only to this Mac, even when others use AyPhone on the same Wi-Fi",
                    "Shows the phone as disconnected straight away when this Mac changes networks"]),
    ]

    private static func notes(after seen: String?, upTo version: String) -> [String] {
        guard let seen else { return notes.first { $0.version == version }?.items ?? [] }
        return notes.filter { Updater.isNewer($0.version, than: seen) && !Updater.isNewer($0.version, than: version) }
            .flatMap(\.items)
    }
    private static var window: NSWindow?

    /// On launch: shows the tour if this version is new to an existing install.
    static func showIfDue(state: AppState) {
        let version = Updater.currentVersion
        let defaults = UserDefaults.standard
        let previous = defaults.string(forKey: launchedKey)
        defaults.set(version, forKey: launchedKey)
        // (Installs from before this existed have a pairing key.)
        let updated = previous != nil || defaults.string(forKey: "pairingKey") != nil
        let seen = defaults.string(forKey: seenKey)
        let tourDue = (seen.map { Updater.isNewer(tourVersion, than: $0) } ?? true) && !Updater.isNewer(tourVersion, than: version)
        let fixes = notes(after: seen, upTo: version)
        guard updated, previous != version, tourDue || !fixes.isEmpty else { return }
        show(state: state, tour: tourDue, fixes: fixes)
    }

    /// From the menu: the whole tour and this version's fixes.
    static func show(state: AppState) {
        show(state: state, tour: true, fixes: notes(after: nil, upTo: Updater.currentVersion))
    }

    private static func show(state: AppState, tour: Bool, fixes: [String]) {
        UserDefaults.standard.set(Updater.currentVersion, forKey: seenKey)
        if let window {
            window.makeKeyAndOrderFront(nil)
            return
        }
        let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 520, height: 560), styleMask: [.titled, .closable, .fullSizeContentView],
                         backing: .buffered, defer: false)
        w.titlebarAppearsTransparent = true
        w.titleVisibility = .hidden
        w.isReleasedWhenClosed = false
        let host = NSHostingView(rootView: WhatsNewView(tour: tour, fixes: fixes, close: { w.close() }).environmentObject(state))
        host.sizingOptions = []
        w.contentView = host
        w.center()
        window = w
        NSApp.activate(ignoringOtherApps: true)
        w.makeKeyAndOrderFront(nil)
    }
}

private struct TourPage {
    var title: String
    var body: String
    var art: (Double) -> AnyView
}

private struct WhatsNewView: View {
    @EnvironmentObject private var state: AppState
    let tour: Bool
    let fixes: [String]
    let close: () -> Void
    @ViewState private var index = 0
    @ViewState private var start = Date()

    private var pages: [TourPage] {
        (tour ? featurePages : []) + (fixes.isEmpty ? [] : [
            TourPage(title: "Fixes and improvements", body: fixes.map { "• " + $0 }.joined(separator: "\n"),
                     art: { AnyView(NotesArt(t: $0)) })
        ])
    }

    private var featurePages: [TourPage] {
        [
            TourPage(title: "Tap the back of your phone",
                     body: "Double or triple tap your phone's back, shake it or flip it face down, and this Mac plays or pauses, takes a screenshot, mutes you in a meeting and more. Works with its screen off: face down on your desk, or in your pocket while you present. Make your own rules in Gestures; turn on Back tap in Settings on your phone.",
                     art: { AnyView(BackTapArt(t: $0)) }),
            TourPage(title: "Your phone as a dial",
                     body: "Lay your phone flat and turn it, or turn the knob on its screen: zoom in Figma, change slides, skip through a video, change the volume or scroll. In Control → Dial on your phone.",
                     art: { AnyView(DialArt(t: $0)) }),
            TourPage(title: "Desk mode",
                     body: "Stand your phone beside this Mac as a desk clock with your music, battery and messages, like StandBy, in five layouts. Switch it on in Settings → Desk mode on your phone.",
                     art: { AnyView(DeskArt(t: $0)) }),
            TourPage(title: "Meeting nudges",
                     body: "A minute before a meeting on your calendar, your phone buzzes with Join on Mac, which opens the meeting here. Works with Teams, Zoom, Meet and Webex links. Switch it on in Overview.",
                     art: { AnyView(MeetingArt(t: $0)) }),
        ]
    }

    var body: some View {
        let page = pages[index]
        VStack(spacing: 18) {
            Text("What's new in AyPhone").font(.caption.weight(.semibold)).foregroundStyle(.secondary).padding(.top, 12)
            TimelineView(.animation) { context in
                let t = context.date.timeIntervalSince(start).truncatingRemainder(dividingBy: 2.6) / 2.6
                Glass(padding: 0, radius: 22) {
                    page.art(t).frame(maxWidth: .infinity).frame(height: 230)
                }
            }
            .id(index)
            VStack(spacing: 8) {
                Text(page.title).font(.title2.weight(.bold))
                let bullets = page.body.hasPrefix("• ")
                Text(page.body).font(.body).foregroundStyle(.secondary).multilineTextAlignment(bullets ? .leading : .center)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: bullets ? .infinity : nil, alignment: .leading)
            }
            .padding(.horizontal, 12)
            Spacer(minLength: 0)
            HStack(spacing: 6) {
                ForEach(pages.indices, id: \.self) { i in
                    Capsule().fill(.white.opacity(i == index ? 1 : 0.3)).frame(width: i == index ? 18 : 6, height: 6)
                }
            }
            HStack {
                if index < pages.count - 1 { Button("Skip") { close() }.buttonStyle(.plain).foregroundStyle(.secondary) }
                Spacer()
                if tour && index == 3 && AwaySummary.isAvailable && !state.awaySummaryEnabled {
                    Button("Turn on") { state.awaySummaryEnabled = true }.buttonStyle(.pill)
                }
                Button {
                    if index == pages.count - 1 { close() } else { withAnimation(Theme.spring) { index += 1 }; start = Date() }
                } label: {
                    Text(index < pages.count - 1 ? "Next" : tour ? "Get started" : "Done").font(.body.weight(.semibold)).foregroundStyle(.white)
                        .padding(.horizontal, 20).padding(.vertical, 8)
                        .background { Capsule().fill(Theme.indigo) }
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain).keyboardShortcut(.defaultAction)
            }
        }
        .padding(.horizontal, 24).padding(.top, 36).padding(.bottom, 24)
        // The window's full size (its content runs under the title bar).
        .frame(width: 520, height: 560)
        .background(AuroraBackground())
        // The window's content runs under its transparent title bar; one coordinate space for all.
        .ignoresSafeArea()
        .environment(\.colorScheme, .dark)
    }
}

// MARK: Animations (each loops over t, 0…1)

private struct BackTapArt: View {
    let t: Double
    var body: some View {
        HStack(spacing: 50) {
            ZStack {
                Image(systemName: "iphone.gen3").font(.system(size: 110, weight: .thin)).foregroundStyle(.white.opacity(0.85))
                ForEach([0.08, 0.24], id: \.self) { tap in
                    let p = (t - tap) / 0.22
                    if p >= 0 && p <= 1 {
                        Circle().stroke(Theme.cyan.opacity(1 - p), lineWidth: 3).frame(width: 16 + 70 * p, height: 16 + 70 * p)
                    }
                }
            }
            ZStack {
                Image(systemName: "laptopcomputer").font(.system(size: 110, weight: .thin)).foregroundStyle(.white.opacity(0.8))
                Image(systemName: t > 0.5 ? "pause.fill" : "play.fill").font(.system(size: 26)).foregroundStyle(.white).offset(y: -8)
            }
        }
    }
}

private struct DialArt: View {
    let t: Double
    var body: some View {
        let turn = sin(t * 2 * .pi)
        VStack(spacing: 18) {
            ZStack {
                Circle().fill(Color(white: 0.12)).frame(width: 150, height: 150)
                ForEach(0..<24, id: \.self) { i in
                    Capsule().fill(.white.opacity(i % 6 == 0 ? 0.6 : 0.2)).frame(width: 2, height: 10)
                        .offset(y: -64).rotationEffect(.degrees(Double(i) * 15))
                }
                Circle().fill(Theme.cyan).frame(width: 13, height: 13).offset(y: -44)
            }
            .rotationEffect(.degrees(turn * 70))
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.12)).frame(width: 170, height: 8)
                Capsule().fill(Theme.indigo).frame(width: 170 * (0.5 + 0.4 * turn), height: 8)
            }
        }
    }
}

private struct DeskArt: View {
    let t: Double
    var body: some View {
        let layout = min(2, Int(t * 3))
        VStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 24).fill(Color(white: 0.04)).frame(width: 260, height: 130)
                .overlay(RoundedRectangle(cornerRadius: 24).stroke(.white.opacity(0.12)))
                .overlay {
                    switch layout {
                    case 0: Text("9:41").font(.system(size: 64, weight: .thin)).foregroundStyle(.white)
                    case 1: Image(systemName: "clock").font(.system(size: 70, weight: .ultraLight)).foregroundStyle(.white)
                    default:
                        HStack(alignment: .bottom, spacing: 7) {
                            ForEach(0..<7, id: \.self) { i in
                                Capsule().fill(Theme.indigo).frame(width: 11, height: 16 + 40 * abs(sin(t * 20 + Double(i))))
                            }
                        }
                    }
                }
            HStack(spacing: 7) {
                ForEach(0..<3, id: \.self) { i in Circle().fill(.white.opacity(i == layout ? 0.7 : 0.2)).frame(width: 6, height: 6) }
            }
        }
    }
}

private struct MeetingArt: View {
    let t: Double
    var body: some View {
        let drop = min(1, t / 0.25)
        let lit = min(1, max(0, (t - 0.6) / 0.15))
        VStack(spacing: 16) {
            HStack(spacing: 10) {
                RoundedRectangle(cornerRadius: 7).fill(Color(hex: 0x5B5FC7)).frame(width: 28, height: 28)
                VStack(alignment: .leading, spacing: 5) {
                    Capsule().fill(.white).frame(width: 120, height: 8)
                    Capsule().fill(.white.opacity(0.5)).frame(width: 80, height: 6)
                }
                Spacer()
                Text("Join on Mac").font(.caption.weight(.semibold)).padding(.horizontal, 10).padding(.vertical, 5)
                    .background(t > 0.5 ? Theme.cyan : Theme.indigo, in: Capsule())
            }
            .padding(12).frame(width: 300)
            .background(Color(white: 0.16), in: RoundedRectangle(cornerRadius: 14))
            .offset(y: -60 * (1 - drop)).opacity(drop)
            Image(systemName: "laptopcomputer").font(.system(size: 90, weight: .thin))
                .foregroundStyle(Color.white.opacity(0.6 + 0.4 * lit))
                .shadow(color: Color(hex: 0x5B5FC7).opacity(lit), radius: 18)
        }
    }
}

/// A short list, ticked off one line at a time.
private struct NotesArt: View {
    let t: Double

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            ForEach(0..<3, id: \.self) { i in
                let on = t > 0.15 + Double(i) * 0.22
                HStack(spacing: 14) {
                    ZStack {
                        Circle().fill(on ? Theme.indigo : .white.opacity(0.12)).frame(width: 30, height: 30)
                        if on { Image(systemName: "checkmark").font(.system(size: 14, weight: .bold)).foregroundStyle(.white) }
                    }
                    Capsule().fill(.white.opacity(on ? 0.8 : 0.12)).frame(width: 200 - Double(i) * 36, height: 12)
                }
            }
        }
    }
}
