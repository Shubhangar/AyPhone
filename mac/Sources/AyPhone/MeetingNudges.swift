import AppKit
import EventKit
import os

private let log = Logger(subsystem: "com.ayphone.mac", category: "meetings")

/// Meeting nudges: about a minute before a meeting on this Mac's calendars starts, the phone
/// buzzes with its name and a Join button that opens the call here. Off by default; turning it on
/// asks for Calendar access. Only the meeting's title, time and call link go to the phone.
@MainActor
final class MeetingNudges {
    var enabled = UserDefaults.standard.bool(forKey: "meetingNudges") {
        didSet {
            UserDefaults.standard.set(enabled, forKey: "meetingNudges")
            if enabled { requestAccess() }
        }
    }
    /// Whether macOS let AyPhone read the calendars.
    private(set) var allowed = false
    var isConnected: () -> Bool = { false }
    var send: (Msg) -> Void = { _ in }

    private let store = EKEventStore()
    private var timer: Timer?
    /// Meetings already announced (identifier + start), so each buzzes once.
    private var announced: Set<String> = []

    func start() {
        allowed = Self.hasAccess
        timer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.check() }
        }
        // Calendars changed (an invite came in, a meeting moved): forget nothing, just recheck.
        NotificationCenter.default.addObserver(forName: .EKEventStoreChanged, object: store, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.check() }
        }
    }

    private static var hasAccess: Bool {
        if #available(macOS 14, *) { return EKEventStore.authorizationStatus(for: .event) == .fullAccess }
        return EKEventStore.authorizationStatus(for: .event) == .authorized
    }

    private func requestAccess() {
        guard !Self.hasAccess else { allowed = true; check(); return }
        let done: (Bool, Error?) -> Void = { [weak self] granted, _ in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    self?.allowed = granted
                    log.notice("calendar access: \(granted, privacy: .public)")
                    if granted { self?.check() }
                }
            }
        }
        if #available(macOS 14, *) { store.requestFullAccessToEvents(completion: done) } else { store.requestAccess(to: .event, completion: done) }
    }

    private func check() {
        guard enabled, allowed, isConnected() else { return }
        let now = Date()
        // Starting within the next 75 seconds (checks run every 30, so none is missed).
        let window = store.predicateForEvents(withStart: now.addingTimeInterval(-60), end: now.addingTimeInterval(75), calendars: nil)
        for event in store.events(matching: window) {
            guard let start = event.startDate, start > now, start <= now.addingTimeInterval(75),
                  !event.isAllDay, event.status != .canceled, !Self.declined(event) else { continue }
            let key = (event.eventIdentifier ?? event.title ?? "") + "|\(start.timeIntervalSince1970)"
            guard announced.insert(key).inserted else { continue }
            var m = Msg("meeting")
            m.title = (event.title?.isEmpty == false ? event.title : nil) ?? "Meeting"
            m.time = start.timeIntervalSince1970 * 1000
            if let link = Self.callLink(event) {
                m.url = link.url.absoluteString
                m.app = link.service
            }
            log.notice("nudging the phone about a meeting at \(start, privacy: .public)")
            send(m)
        }
        if announced.count > 200 { announced.removeAll() }
    }

    private static func declined(_ event: EKEvent) -> Bool {
        event.attendees?.contains { $0.isCurrentUser && $0.participantStatus == .declined } ?? false
    }

    /// The video call link in the event: its URL, location or notes.
    private static func callLink(_ event: EKEvent) -> (url: URL, service: String)? {
        let services: [(host: String, name: String)] = [
            ("zoom.us", "Zoom"), ("meet.google.com", "Google Meet"), ("teams.microsoft.com", "Teams"),
            ("teams.live.com", "Teams"), ("webex.com", "Webex"), ("whereby.com", "Whereby"),
            ("slack.com/huddle", "Slack"), ("chime.aws", "Chime"), ("gotomeeting.com", "GoTo"),
        ]
        let text = [event.url?.absoluteString, event.location, event.notes].compactMap { $0 }.joined(separator: " ")
        guard let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue) else { return nil }
        for match in detector.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
            guard let url = match.url, url.scheme == "https" || url.scheme == "http" else { continue }
            let full = (url.host ?? "") + url.path
            if let service = services.first(where: { full.contains($0.host) }) { return (url, service.name) }
        }
        return nil
    }

    /// "Join on Mac" from the phone.
    func join(_ link: String) {
        guard let url = URL(string: link), url.scheme == "https" || url.scheme == "http" else { return }
        log.notice("joining a meeting from the phone")
        NSWorkspace.shared.open(url)
    }
}
