import AppKit
import SwiftUI

/// Back tap rules: "When … Action … Do", each with its own switch. The phone only reports the
/// gesture; this Mac decides what it does (see Gestures).
struct GesturesView: View {
    @ObservedObject var gestures: Gestures
    @EnvironmentObject private var state: AppState
    @ViewState private var shortcuts: [String] = []

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                PageHeader(title: "Gestures", subtitle: "Tap the back of your phone to control this Mac") {
                    HStack(spacing: 10) {
                        Button("Starter rules") { gestures.rules = GestureRule.starters }
                            .buttonStyle(.pill)
                            .help("Replace your rules with the starter set")
                        Button {
                            gestures.rules.append(GestureRule(when: .anytime, gesture: .doubleTap, action: .playPause))
                        } label: { Label("Add rule", systemImage: "plus") }
                            .buttonStyle(.pill)
                    }
                }

                Glass(padding: 14, radius: 16) {
                    HStack(spacing: 12) {
                        IconBadge(symbol: "iphone.gen3.radiowaves.left.and.right", colors: [Theme.indigo, Theme.pink], size: 32)
                        Text("Turn on **Back tap** in AyPhone's Settings on your phone. Taps work while it's connected and its screen is off: face down on a desk, or in a pocket or hand if you turn that on there. Only taps on the back count, and nothing is sent while you use the phone. When several rules fit, the most specific one wins: a meeting beats \u{201C}At any time\u{201D}.")
                            .font(.callout).foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }

                if gestures.rules.isEmpty {
                    EmptyState(symbol: "hand.tap", title: "No rules yet",
                               message: "Add a rule, or bring back the starter rules.")
                        .frame(minHeight: 280)
                }

                if !gestures.rules.isEmpty {
                    RulesTable(gestures: gestures, shortcuts: shortcuts)
                }
            }
            .padding(.horizontal, 28)
            .padding(.vertical, 32)
            .frame(maxWidth: 920, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .task {
            // Listing Shortcuts runs a command: off the main thread.
            shortcuts = await Task.detached { Gestures.shortcutNames() }.value
        }
    }
}

/// All rules in one table: When · Action · Do, with the headings once at the top.
private struct RulesTable: View {
    @ObservedObject var gestures: Gestures
    let shortcuts: [String]

    var body: some View {
        Glass(padding: 0, radius: 16) {
            Grid(alignment: .leading, horizontalSpacing: 12, verticalSpacing: 10) {
                GridRow {
                    Color.clear.frame(width: 1, height: 1).gridCellUnsizedAxes([.horizontal, .vertical])
                    heading("When")
                    heading("Action")
                    heading("Do")
                    Color.clear.frame(width: 1, height: 1).gridCellUnsizedAxes([.horizontal, .vertical])
                }

                ForEach($gestures.rules) { $rule in
                    Divider().opacity(0.6)
                    RuleRow(rule: $rule, shortcuts: shortcuts,
                            shadowedBy: gestures.shadowingRule(of: rule)) {
                        gestures.rules.removeAll { $0.id == rule.id }
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
    }

    private func heading(_ text: String) -> some View {
        Text(text.uppercased())
            .font(.caption2.weight(.semibold)).tracking(0.6)
            .foregroundStyle(.secondary)
    }
}

/// One rule: a few grid rows (the main line, any extra choice, and a warning if it never runs).
private struct RuleRow: View {
    @Binding var rule: GestureRule
    let shortcuts: [String]
    let shadowedBy: GestureRule?
    let delete: () -> Void

    /// Apps with windows, for "An app is in front" and "Open an app" (the chosen one stays listed).
    private func apps(including chosen: String?) -> [(id: String, name: String)] {
        var list = NSWorkspace.shared.runningApplications
            .filter { $0.activationPolicy == .regular && $0.bundleIdentifier != Bundle.main.bundleIdentifier }
            .compactMap { app in app.bundleIdentifier.map { ($0, app.localizedName ?? $0) } }
        if let chosen, !list.contains(where: { $0.0 == chosen }) {
            let name = NSWorkspace.shared.urlForApplication(withBundleIdentifier: chosen)?.deletingPathExtension().lastPathComponent ?? chosen
            list.append((chosen, name))
        }
        return list.sorted { $0.1.localizedCaseInsensitiveCompare($1.1) == .orderedAscending }.map { (id: $0.0, name: $0.1) }
    }

    private var hasExtra: Bool { rule.when == .app || rule.action == .openApp || rule.action == .shortcut }

    var body: some View {
        GridRow(alignment: .center) {
            Toggle("", isOn: $rule.on).toggleStyle(.switch).controlSize(.small).labelsHidden().tint(Theme.indigo)
                .help(rule.on ? "Switch this rule off" : "Switch this rule on")

            menu(selection: $rule.when) {
                ForEach(GestureRule.When.allCases) { Text($0.title).tag($0) }
            }
            menu(selection: $rule.gesture) {
                ForEach(GestureRule.Gesture.allCases) { Text($0.title).tag($0) }
            }
            menu(selection: $rule.action) {
                ForEach(GestureRule.Action.groups, id: \.0) { group in
                    SwiftUI.Section(group.0) {
                        ForEach(group.1) { Text($0.title).tag($0) }
                    }
                }
            }

            Button(action: delete) { Image(systemName: "trash") }
                .buttonStyle(.pressable(1.15))
                .foregroundStyle(.secondary)
                .help("Delete this rule")
        }

        if hasExtra {
            GridRow(alignment: .center) {
                Color.clear.frame(width: 1, height: 1).gridCellUnsizedAxes([.horizontal, .vertical])
                if rule.when == .app {
                    menu(selection: Binding(get: { rule.whenApp ?? "" }, set: { rule.whenApp = $0.isEmpty ? nil : $0 })) {
                        Text("Choose an app…").tag("")
                        ForEach(apps(including: rule.whenApp), id: \.id) { Text($0.name).tag($0.id) }
                    }
                } else { Color.clear.frame(height: 1).gridCellUnsizedAxes(.vertical) }
                Color.clear.frame(height: 1).gridCellUnsizedAxes(.vertical)
                if rule.action == .openApp {
                    menu(selection: Binding(get: { rule.openApp ?? "" }, set: { rule.openApp = $0.isEmpty ? nil : $0 })) {
                        Text("Choose an app…").tag("")
                        ForEach(apps(including: rule.openApp), id: \.id) { Text($0.name).tag($0.id) }
                    }
                } else if rule.action == .shortcut {
                    menu(selection: Binding(get: { rule.shortcut ?? "" }, set: { rule.shortcut = $0.isEmpty ? nil : $0 })) {
                        Text(shortcuts.isEmpty ? "No Shortcuts found" : "Choose a Shortcut…").tag("")
                        ForEach(shortcuts, id: \.self) { Text($0).tag($0) }
                    }
                } else { Color.clear.frame(height: 1).gridCellUnsizedAxes(.vertical) }
                Color.clear.frame(width: 1, height: 1).gridCellUnsizedAxes([.horizontal, .vertical])
            }
        }

        if let shadowedBy {
            GridRow {
                Color.clear.frame(width: 1, height: 1).gridCellUnsizedAxes([.horizontal, .vertical])
                Label("A rule above already uses \u{201C}\(rule.when.title)\u{201D} + \u{201C}\(rule.gesture.title)\u{201D} (\(shadowedBy.action.title)), so this one never runs. Change one of them, or switch one off.",
                      systemImage: "exclamationmark.triangle.fill")
                    .font(.caption)
                    .foregroundStyle(.orange)
                    .fixedSize(horizontal: false, vertical: true)
                    .gridCellColumns(3)
                Color.clear.frame(width: 1, height: 1).gridCellUnsizedAxes([.horizontal, .vertical])
            }
        }
    }

    /// A menu that fills its column.
    private func menu<V: Hashable>(selection: Binding<V>, @ViewBuilder _ items: () -> some View) -> some View {
        Picker("", selection: selection, content: items)
            .labelsHidden()
            .pickerStyle(.menu)
            .frame(maxWidth: .infinity, alignment: .leading)
            .opacity(rule.on ? 1 : 0.45)
    }
}
