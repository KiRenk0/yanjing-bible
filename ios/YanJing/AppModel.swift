import SwiftUI

enum AppLanguage: String, CaseIterable, Identifiable {
    case system, english = "en", simplified = "zh-Hans", traditional = "zh-Hant"
    var id: String { rawValue }
    var nativeName: String {
        switch self { case .system: return "language.system"; case .english: return "English"; case .simplified: return "简体中文"; case .traditional: return "繁體中文" }
    }
    var resolved: String {
        if self != .system { return rawValue }
        for language in Locale.preferredLanguages {
            if language.hasPrefix("zh") { return language.contains("Hant") || language.contains("TW") || language.contains("HK") || language.contains("MO") ? "zh-Hant" : "zh-Hans" }
            if language.hasPrefix("en") { return "en" }
        }
        return "en"
    }
}

@MainActor final class AppModel: ObservableObject {
    @Published var language: AppLanguage { didSet { defaults.set(language.rawValue, forKey: "language") } }
    @Published var appearance: String { didSet { defaults.set(appearance, forKey: "appearance") } }
    @Published var fontSize: Double { didSet { defaults.set(fontSize, forKey: "fontSize") } }
    @Published var version: TextVersion
    @Published var modes: Set<SearchMode> { didSet { defaults.set(modes.map(\.rawValue), forKey: "modes") } }
    @Published var testament = 0
    @Published private(set) var allTexts = false
    @Published var query = ""
    @Published var hits: [SearchHit] = []
    @Published private(set) var groups: [SearchGroup] = []
    @Published var loading = true
    @Published var searching = false
    @Published var semanticUnavailable = false
    @Published var errorKey: String?
    @Published var history: [String]
    @Published var saved: [SavedPassage]
    @Published var readerBook: Int
    @Published var readerChapter: Int
    @Published var readerVerses: [Verse] = []
    @Published private(set) var readerHighlight: VerseKey?
    @Published private(set) var readerJump = 0
    @Published private(set) var parallelVersion: TextVersion?
    @Published private(set) var parallel: [VerseKey: [Verse]]?
    @Published var books: [BookInfo] = []
    @Published var chapterCounts: [Int: Int] = [:]
    @Published var selection: SavedPassage?
    @Published var tab = "search"
    let library: Library
    let root: URL
    private let defaults: UserDefaults
    private var work: Task<Void, Never>?
    private var searchWork: Task<Void, Never>?
    private var parallelWork: Task<Void, Never>?

    init(defaults: UserDefaults = .standard, root: URL? = nil) {
        self.defaults = defaults
        self.root = root ?? Bundle.main.resourceURL!.appendingPathComponent("Corpus")
        library = Library(root: self.root)
        let initialLanguage = AppLanguage(rawValue: defaults.string(forKey: "language") ?? "system") ?? .system
        language = initialLanguage
        appearance = defaults.string(forKey: "appearance") ?? "system"
        let font = defaults.double(forKey: "fontSize")
        fontSize = font.isFinite && (16...32).contains(font) ? font : 20
        let initialVersion = TextVersion.find(defaults.string(forKey: "version") ?? (initialLanguage.resolved == "en" ? "kjv" : initialLanguage.resolved == "zh-Hant" ? "cuvt" : "cuvs"))
        version = initialVersion
        let initialModes = Set((defaults.stringArray(forKey: "modes") ?? ["semantic", "expression"]).compactMap(SearchMode.init(rawValue:)))
        modes = initialModes.isEmpty ? [.semantic, .expression] : initialModes
        history = defaults.stringArray(forKey: "history") ?? []
        saved = defaults.data(forKey: "saved").flatMap { try? JSONDecoder().decode([SavedPassage].self, from: $0) } ?? []
        readerBook = initialVersion.defaultBook; readerChapter = 1
        do { books = try JSONDecoder().decode([BookInfo].self, from: Data(contentsOf: self.root.appendingPathComponent("books.json"))) }
        catch { errorKey = "error.library" }
    }

    func text(_ key: String, _ arguments: CVarArg...) -> String {
        let bundle = Bundle.main.path(forResource: language.resolved, ofType: "lproj").flatMap(Bundle.init(path:)) ?? .main
        let value = bundle.localizedString(forKey: key, value: nil, table: nil)
        return arguments.isEmpty ? value : String(format: value, locale: Locale(identifier: language.resolved), arguments: arguments)
    }
    func versionTitle(_ version: TextVersion) -> String { text(version.titleKey) }
    func bookName(_ id: Int) -> String {
        guard let book = books.first(where: { $0.id == id }) else { return String(id) }
        switch language.resolved { case "en": return book.en; case "zh-Hant": return book.traditional; default: return book.zh }
    }
    func reference(_ key: VerseKey) -> String { "\(bookName(key.book)) \(key.chapter):\(key.verse)" }
    func chapterTitle(book: Int, chapter: Int) -> String {
        let info = books.first { $0.id == book }
        let title = info?.chapters.indices.contains(chapter - 1) == true ? info!.chapters[chapter - 1] : ""
        return "\(bookName(book)) \(chapter)" + (title.isEmpty ? "" : " · \(title)")
    }
    private func positionID(_ version: TextVersion) -> String { version.id == "vulgate" ? "vulgate" : version.index }
    func versionsForSearch() -> [TextVersion] {
        [preferredVersion("bible"), preferredVersion("quran")] + TextVersion.all.filter(\.isClassical)
    }
    func preferredVersion(_ group: String) -> TextVersion {
        if version.group == group { return version }
        let stored = defaults.string(forKey: "version.\(group)")
        if let selected = TextVersion.all.first(where: { $0.id == stored && $0.group == group }) { return selected }
        if group == "quran" { return TextVersion.find("quran_zh") }
        return TextVersion.find(language.resolved == "en" ? "kjv" : language.resolved == "zh-Hant" ? "cuvt" : "cuvs")
    }
    func groupTitle(_ version: TextVersion) -> String {
        version.isClassical ? bookName(version.defaultBook) : text("group.\(version.group)")
    }
    func searchScope(_ all: Bool) {
        guard all != allTexts else { return }
        allTexts = all; hits = []; groups = []; search()
    }
    func chooseVersion(_ version: TextVersion) {
        if tab == "search" { allTexts = false }
        load(version)
    }
    func load(_ next: TextVersion? = nil, target: VerseKey? = nil) {
        work?.cancel(); searchWork?.cancel(); parallelWork?.cancel()
        if !loading { defaults.set([readerBook, readerChapter], forKey: "position.\(positionID(version))") }
        if let next { if version.group != next.group || version.isClassical { testament = 0 }; version = next }
        defaults.set(version.id, forKey: "version")
        defaults.set(version.id, forKey: "version.\(version.group)")
        let storedParallel = defaults.string(forKey: "parallel.\(version.group)")
        parallelVersion = TextVersion.all.first { $0.id == storedParallel && $0.group == version.group && $0 != version }
        readerHighlight = target
        loading = true; searching = false; errorKey = nil; hits = []; groups = []; readerVerses = []; parallel = nil
        let snapshot = version
        work = Task {
            do {
                let all = try await library.verses(snapshot)
                try Task.checkCancellation()
                chapterCounts = Dictionary(grouping: all, by: { $0.key.book }).mapValues { $0.map(\.key.chapter).max() ?? 1 }
                let position = defaults.array(forKey: "position.\(positionID(snapshot))") as? [Int]
                readerBook = (target?.book ?? position?.first).flatMap { chapterCounts[$0] != nil ? $0 : nil } ?? snapshot.defaultBook
                readerChapter = min(max(1, target?.chapter ?? position?.last ?? 1), chapterCounts[readerBook] ?? 1)
                readerVerses = all.filter { $0.key.book == readerBook && $0.key.chapter == readerChapter }
                defaults.set([readerBook, readerChapter], forKey: "position.\(positionID(snapshot))")
                loading = false
                readerJump += 1
                refreshParallel()
                search()
            } catch is CancellationError { }
            catch { loading = false; errorKey = "error.library" }
        }
    }
    func search(debounce: Bool = false) {
        searchWork?.cancel()
        guard !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { hits = []; groups = []; searching = false; semanticUnavailable = false; return }
        guard !loading else { return }
        if query.count > 200 { searching = false; hits = []; groups = []; errorKey = "error.queryLength"; return }
        let raw = query, snapshot = version, selectedModes = modes, filter = testament
        let versions = allTexts ? versionsForSearch() : nil
        searching = true; errorKey = nil; semanticUnavailable = false
        searchWork = Task {
            do {
                if debounce { try await Task.sleep(for: .milliseconds(300)) }
                let result: SearchResult
                if let versions { result = try await library.searchAll(raw, versions: versions, modes: selectedModes) }
                else { result = try await library.search(raw, version: snapshot, modes: selectedModes, testament: filter) }
                try Task.checkCancellation()
                hits = result.hits; groups = result.groups; semanticUnavailable = result.semanticUnavailable; searching = false
            } catch is CancellationError { }
            catch { searching = false; errorKey = "error.search" }
        }
    }
    func submit() {
        let value = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !value.isEmpty { history = Array(([value] + history.filter { $0 != value }).prefix(12)); defaults.set(history, forKey: "history") }
        search()
    }
    func read(book: Int, chapter: Int, highlightVerse: Int? = nil) {
        guard let count = chapterCounts[book], (1...count).contains(chapter) else { return }
        work?.cancel(); parallelWork?.cancel()
        readerBook = book; readerChapter = chapter
        readerHighlight = highlightVerse.map { VerseKey(book, chapter, $0) }
        parallel = nil
        defaults.set([book, chapter], forKey: "position.\(positionID(version))")
        let snapshot = version
        work = Task {
            do {
                let verses = try await library.chapter(snapshot, book: book, chapter: chapter)
                try Task.checkCancellation()
                readerVerses = verses
                readerJump += 1
                refreshParallel()
            }
            catch is CancellationError { }
            catch { errorKey = "error.library" }
        }
    }
    func clearHighlight() { readerHighlight = nil }

    func chooseParallel(_ peer: TextVersion?) {
        guard !version.isClassical, peer == nil || (peer?.group == version.group && peer != version) else { return }
        defaults.set(peer?.id, forKey: "parallel.\(version.group)")
        parallelVersion = peer; parallel = nil
        refreshParallel()
    }
    private func refreshParallel() {
        parallelWork?.cancel()
        guard let target = parallelVersion, !readerVerses.isEmpty else { return }
        let source = version, keys = readerVerses.map(\.key)
        parallelWork = Task {
            do {
                let matches = try await library.parallelVerses(source, target: target, keys: keys)
                try Task.checkCancellation()
                parallel = matches
            } catch is CancellationError { }
            catch { parallel = [:] }
        }
    }

    func isSaved(_ verse: Verse, _ version: TextVersion) -> Bool { saved.contains { $0.verse.key == verse.key && $0.versionID == version.id } }
    func toggleSave(_ verse: Verse, _ version: TextVersion) {
        if isSaved(verse, version) { saved.removeAll { $0.verse.key == verse.key && $0.versionID == version.id } }
        else { saved.insert(SavedPassage(versionID: version.id, verse: verse, date: .now), at: 0) }
        persistSaved()
    }
    private func persistSaved() {
        if let bytes = try? JSONEncoder().encode(saved) { defaults.set(bytes, forKey: "saved") }
    }
    func editSaved(_ passage: SavedPassage, note: String, tags: [String]) -> Bool {
        let index = saved.firstIndex { $0.id == passage.id }
        let now = Date.now
        var updated = index.map { saved[$0] } ?? SavedPassage(versionID: passage.versionID, verse: passage.verse, date: now)
        let clippedNote = SavedBackup.note(note)
        let updatedAt = max(updated.updatedAt, SavedBackup.milliseconds(now))
        let noteUpdatedAt = updated.note == clippedNote ? updated.effectiveNoteUpdatedAt : updatedAt
        updated.note = clippedNote
        updated.tags = SavedBackup.tags(tags)
        updated.updatedAt = updatedAt
        updated.noteUpdatedAt = noteUpdatedAt == updatedAt ? nil : noteUpdatedAt
        if let index { saved[index] = updated } else { saved.insert(updated, at: 0) }
        persistSaved()
        return index == nil
    }
    func saveRange(_ verses: [Verse], _ version: TextVersion) {
        let additions = verses.filter { !isSaved($0, version) }.map { SavedPassage(versionID: version.id, verse: $0, date: .now) }
        saved.insert(contentsOf: additions, at: 0)
        persistSaved()
    }
    func validateBackup(_ candidate: BackupPreview) async throws -> BackupPreview {
        var bundled: [String: [VerseKey: Verse]] = [:]
        for (id, items) in Dictionary(grouping: candidate.items, by: \.versionID) {
            bundled[id] = try await library.versesAt(TextVersion.find(id), keys: Set(items.map(\.verse.key)))
        }
        // Keep imported notes attached to the bundled text for the validated version and key.
        let valid = candidate.items.compactMap { item -> SavedPassage? in
            guard let verse = bundled[item.versionID]?[item.verse.key] else { return nil }
            return SavedPassage(versionID: item.versionID, verse: verse, date: item.date, note: item.note,
                                tags: item.tags, savedAt: item.savedAt, updatedAt: item.updatedAt, noteUpdatedAt: item.noteUpdatedAt)
        }
        return BackupPreview(items: valid, skipped: candidate.skipped + candidate.items.count - valid.count)
    }
    func mergeBackup(_ preview: BackupPreview) {
        saved = SavedBackup.merge(saved, preview)
        persistSaved()
    }
    func clearHistory() { history = []; defaults.removeObject(forKey: "history") }
    func openInReader(_ passage: SavedPassage) {
        let target = TextVersion.find(passage.versionID), key = passage.verse.key
        selection = nil
        tab = "read"
        if target == version && !loading { read(book: key.book, chapter: key.chapter, highlightVerse: key.verse) }
        else { load(target, target: key) }
    }
    func exported(_ verse: Verse, _ version: TextVersion) -> String { "\(verse.text)\n— \(reference(verse.key)) · \(versionTitle(version))\n\(version.credit)" }
    func legalText() -> String { (try? String(contentsOf: root.appendingPathComponent("Licenses.txt"), encoding: .utf8)) ?? text("error.library") }
}
