import AppIntents
import Combine

/// Text handed over by Shortcuts, Siri or the share sheet through a shortcut. It is only used as a search query.
@MainActor final class LookupRequest: ObservableObject {
    static let shared = LookupRequest()
    @Published var text: String?
}

struct LookUpScripture: AppIntent {
    static let title: LocalizedStringResource = "lookup.action"
    static let description = IntentDescription("lookup.description")
    static let openAppWhenRun = true

    @Parameter(title: "lookup.text") var text: String

    @MainActor func perform() async throws -> some IntentResult {
        LookupRequest.shared.text = text
        return .result()
    }
}

struct YanJingShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: LookUpScripture(), phrases: ["Look up scripture in \(.applicationName)", "在\(.applicationName)中查找经文"],
                    shortTitle: "lookup.action", systemImageName: "magnifyingglass")
    }
}
