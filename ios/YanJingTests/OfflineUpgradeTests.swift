import XCTest
@testable import YanJing

final class OfflineUpgradeTests: XCTestCase {
    private var root: URL { Bundle.main.resourceURL!.appendingPathComponent("Corpus") }
    private var versions: [TextVersion] {
        [TextVersion.find("vulgate"), TextVersion.find("quran_ar")] + TextVersion.all.filter(\.isClassical)
    }

    private final class EncodingCounter: @unchecked Sendable {
        private let lock = NSLock()
        private var calls = 0
        func record() { lock.withLock { calls += 1 } }
        var count: Int { lock.withLock { calls } }
    }

    func testAllTextsUsesOneEncodingAndReferenceShortCircuit() async throws {
        let john = VerseKey(43, 3, 16), analects = VerseKey(68, 2, 15)
        let a = try XCTUnwrap(SemanticIndex.vectors(root: root, index: "verses", keys: [john]).first)
        let b = try XCTUnwrap(SemanticIndex.vectors(root: root, index: "analects", keys: [analects]).first)
        let sum = zip(a, b).map { $0.0 + $0.1 }
        let norm = sqrt(sum.reduce(Float(0)) { $0 + $1 * $1 })
        let vector = sum.map { $0 / norm }
        let counter = EncodingCounter()
        let library = Library(root: root) { _ in counter.record(); return vector }
        let search = try await library.searchAll("跨库句意样例", versions: versions, modes: [.semantic])
        XCTAssertEqual(counter.count, 1)
        XCTAssertTrue(search.groups.contains { $0.version.id == "vulgate" && $0.hits.contains { $0.verse.key == VerseKey(150, 3, 16) } })
        XCTAssertTrue(search.groups.contains { $0.version.id == "analects" && $0.hits.contains { $0.verse.key == analects } })
        XCTAssertTrue(search.groups.allSatisfy { $0.hits.count <= 5 })
        for (raw, key) in [("约 3:16", VerseKey(150, 3, 16)), ("论语 2:15", analects), ("法华经 25:1", VerseKey(76, 25, 1)), ("Quran 94:5-6", VerseKey(67, 94, 5))] {
            let result = try await library.searchAll(raw, versions: versions, modes: [.semantic])
            XCTAssertEqual(result.hits.first?.verse.key, key, raw)
        }
        let psalm = VerseKey(19, 136, 1)
        let related = try await library.related(TextVersion.find("cuvs"), key: psalm, across: false, versions: versions)
        XCTAssertFalse(related?.flatMap(\.hits).isEmpty ?? true)
        XCTAssertTrue(related?.flatMap(\.hits).allSatisfy { $0.verse.key != psalm } ?? false)
        let unmapped = try await library.related(TextVersion.find("vulgate"), key: VerseKey(104, 30, 17), across: true, versions: versions)
        XCTAssertNil(unmapped)
        XCTAssertEqual(counter.count, 1)
    }

    func testIndexKeepsAllBlocksAndRanksByMaximumCosine() throws {
        let fixture = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: fixture) }
        let directory = fixture.appendingPathComponent("semantic")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var data = Data("YJSEM001".utf8)
        func word(_ value: UInt32) {
            var ordered = value.littleEndian
            withUnsafeBytes(of: &ordered) { data.append(contentsOf: $0) }
        }
        word(5); word(512); word(256)
        for (verse, axis) in [(1, 0), (1, 1), (2, 1), (2, 2), (3, 2)] {
            word(UInt32(1_001_000 + verse)); word(Float(1).bitPattern)
            var row = [UInt8](repeating: 0, count: 512)
            row[axis] = 1
            data.append(contentsOf: row)
        }
        try data.write(to: directory.appendingPathComponent("fixture.i8"))
        let source = VerseKey(1, 1, 1)
        let vectors = try SemanticIndex.vectors(root: fixture, index: "fixture", keys: [source])
        XCTAssertEqual(vectors.compactMap { $0.firstIndex(of: 1) }, [0, 1])
        let hits = try SemanticIndex.nearest(root: fixture, index: "fixture", vectors: vectors, excluded: [source])
        XCTAssertEqual(hits.map { $0.0 }, [VerseKey(1, 1, 2)])
        XCTAssertEqual(hits.first?.1, 1)
    }

    func testUnavailableEncodingFallsBackAndCancellationPropagates() async throws {
        let unavailable = Library(root: root) { _ in throw LibraryError.invalidData("encoder") }
        let search = try await unavailable.searchAll("天", versions: versions, modes: [.semantic, .keyword])
        XCTAssertTrue(search.semanticUnavailable)
        XCTAssertGreaterThan(search.groups.count, 1)
        XCTAssertTrue(search.hits.allSatisfy { $0.modes == [.keyword] })
        let cancelled = Library(root: root) { _ in throw CancellationError() }
        do {
            _ = try await cancelled.searchAll("天", versions: versions, modes: [.semantic, .keyword])
            XCTFail("Cancellation must propagate")
        } catch is CancellationError { }
    }

    @MainActor func testLegacyFavoritesAndAndroidBackupMergeAndExport() async throws {
        let suite = "BackupTests.\(UUID())"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        struct Legacy: Encodable { let versionID: String; let verse: Verse; let date: Date }
        let version = TextVersion.find("kjv"), key = VerseKey(43, 3, 16), retainedKey = VerseKey(19, 23, 1)
        let library = Library(root: root)
        let verses = try await library.versesAt(version, keys: [key, retainedKey])
        let date = Date(timeIntervalSince1970: 1_699_999_000)
        let legacy = try [key, retainedKey].map { Legacy(versionID: version.id, verse: try XCTUnwrap(verses[$0]), date: date) }
        defaults.set(try JSONEncoder().encode(legacy), forKey: "saved")
        defaults.set(["John"], forKey: "history")
        defaults.set([43, 3], forKey: "position.verses")
        let model = AppModel(defaults: defaults, root: root)
        XCTAssertEqual(model.saved.map(\.verse.key), [key, retainedKey])
        XCTAssertTrue(model.saved.allSatisfy { $0.note.isEmpty && $0.tags.isEmpty && $0.date == date })
        let fixture = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "backup-v1-android", withExtension: "json"))
        let incoming = try SavedBackup.decode(Data(contentsOf: fixture))
        let fixtureItem = try XCTUnwrap(incoming.items.first)
        let modified = SavedPassage(versionID: version.id, verse: Verse(key: key, text: "Replaced text", normalized: "replacedtext", gloss: ""),
                                    date: fixtureItem.date, note: fixtureItem.note, tags: fixtureItem.tags, savedAt: fixtureItem.savedAt,
                                    updatedAt: fixtureItem.updatedAt)
        let validatedText = try await model.validateBackup(BackupPreview(items: [modified], skipped: 0))
        XCTAssertEqual(validatedText.items.first?.verse.text, verses[key]?.text)
        XCTAssertEqual(validatedText.items.first?.note, fixtureItem.note)
        XCTAssertEqual(validatedText.items.first?.tags, fixtureItem.tags)
        let verified = try await model.validateBackup(incoming)
        XCTAssertEqual(verified.summary(current: model.saved).merged, 1)
        model.mergeBackup(verified)
        XCTAssertEqual(model.saved.map(\.verse.key), [key, retainedKey])
        XCTAssertEqual(model.saved.first?.note, "Study note")
        XCTAssertEqual(model.saved.first?.tags, ["study", "John"])
        XCTAssertEqual(model.history, ["John"])
        XCTAssertEqual(defaults.array(forKey: "position.verses") as? [Int], [43, 3])
        let current = try XCTUnwrap(model.saved.first)
        XCTAssertFalse(model.editSaved(current, note: "revised", tags: [" new ", "new", " "]))
        XCTAssertEqual(SavedBackup.filter(model.saved, group: "bible", tag: "new", query: "REVISED", reference: model.reference).map(\.id), [current.id])
        let exported = try SavedBackup.decode(SavedBackup.json(model.saved))
        XCTAssertEqual(exported.items.first?.note, "revised")
        let markdown = SavedBackup.markdown(model.saved, title: "Notes", noteLabel: "Note", tagLabel: "Tags",
            sourceLabel: "Source", reference: model.reference, versionTitle: model.versionTitle)
        let rendered = String(decoding: markdown, as: UTF8.self)
        XCTAssertTrue(rendered.contains("> revised") && rendered.contains("Scrollmapper"))
        XCTAssertFalse(model.editSaved(current, note: "", tags: []))
        XCTAssertTrue(AppModel(defaults: defaults, root: root).saved.first?.tags.isEmpty == true)
        XCTAssertThrowsError(try SavedBackup.decode(Data("{}".utf8)))
        XCTAssertThrowsError(try SavedBackup.decode(Data(count: SavedBackup.maxBytes + 1)))
    }

    func testBackupRejectsRepeatedObjectKeysIncludingEscapedKeys() {
        let repeated = #"{"schema":1,"app":"yanjing","exportedAt":1,"saved":[],"\u0073chema":1}"#
        XCTAssertThrowsError(try SavedBackup.decode(Data(repeated.utf8)))
        let repeatedEntry = #"{"schema":1,"app":"yanjing","exportedAt":1,"saved":[{"version":"kjv","key":"43:3:16","text":"original","text":"replacement"}]}"#
        XCTAssertThrowsError(try SavedBackup.decode(Data(repeatedEntry.utf8)))
    }

    func testNoteTimestampSurvivesDuplicateMergeAndBackup() throws {
        let verse = Verse(key: VerseKey(43, 3, 16), text: "Fixture", normalized: "fixture", gloss: "")
        let date = Date(timeIntervalSince1970: 0)
        let base = SavedPassage(versionID: "kjv", verse: verse, date: date, note: "Earlier", savedAt: 50, updatedAt: 100)
        let tagUpdate = SavedPassage(versionID: "kjv", verse: verse, date: date, tags: ["study"], savedAt: 50, updatedAt: 300)
        let revised = SavedPassage(versionID: "kjv", verse: verse, date: date, note: "Later", savedAt: 50, updatedAt: 200)
        let combined = try SavedBackup.decode(SavedBackup.json([base, tagUpdate]))
        XCTAssertEqual(combined.items.first?.effectiveNoteUpdatedAt, 100)
        let legacyStorage = try JSONDecoder().decode([SavedPassage].self, from: JSONEncoder().encode(combined.items))
        let roundTrip = try SavedBackup.decode(SavedBackup.json(legacyStorage))
        let merged = try XCTUnwrap(SavedBackup.merge(roundTrip.items, BackupPreview(items: [revised], skipped: 0)).first)
        XCTAssertEqual(merged.note, "Later")
        XCTAssertEqual(merged.tags, ["study"])
        XCTAssertEqual(merged.effectiveNoteUpdatedAt, 200)
        XCTAssertEqual(merged.updatedAt, 300)
    }

    func testParallelVersificationAndAllRosaryPassages() async throws {
        let library = Library(root: root)
        let chinese = VerseKey(19, 23, 1), latin = VerseKey(121, 22, 1), unmapped = VerseKey(104, 30, 17)
        let cuv = TextVersion.find("cuvs"), vulgate = TextVersion.find("vulgate")
        let forward = try await library.parallelVerses(cuv, target: vulgate, keys: [chinese])
        let reverse = try await library.parallelVerses(vulgate, target: cuv, keys: [latin, unmapped])
        XCTAssertEqual(forward[chinese]?.map(\.key), [latin])
        XCTAssertEqual(reverse[latin]?.map(\.key), [chinese])
        XCTAssertEqual(reverse[unmapped]?.count, 0)
        let catalog = try DevotionCatalog.load(root: root)
        let passages = try catalog.sets.flatMap(\.mysteries).map { try XCTUnwrap($0.passage) }
        XCTAssertEqual(passages.count, 20)
        for version in TextVersion.all.filter({ $0.group == "bible" }) {
            let keys = Array(Set(passages.flatMap(\.keys)))
            let source = version == cuv ? TextVersion.find("kjv") : cuv
            let mapping = try await library.parallelVerses(source, target: version, keys: keys)
            XCTAssertTrue(keys.allSatisfy { mapping[$0]?.isEmpty == false }, version.id)
        }
    }
}
