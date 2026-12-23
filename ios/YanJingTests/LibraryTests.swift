import XCTest
@testable import YanJing

final class LibraryTests: XCTestCase {
    private var root: URL { Bundle.main.resourceURL!.appendingPathComponent("Corpus") }
    func testAllBundledTextsAreCompleteAndKeepSourceNumbering() async throws {
        let library = Library(root: root)
        let expected = ["cuvs": 31034, "cuvt": 31034, "wenli": 31095, "kjv": 31102, "vulgate": 35809, "quran_zh": 6236, "quran_ar": 6236, "analects": 512, "lotus_sutra": 504]
        for version in TextVersion.all {
            let verses = try await library.verses(version)
            XCTAssertFalse(verses.isEmpty, version.id)
            XCTAssertEqual(Set(verses.map(\.key)).count, verses.count, version.id)
            if let count = expected[version.id] { XCTAssertEqual(verses.count, count, version.id) }
            XCTAssertTrue(verses.allSatisfy { !$0.text.isEmpty && $0.key.chapter > 0 && $0.key.verse > 0 })
        }
    }
    func testReferencesInEnglishSimplifiedTraditionalAndFullWidth() async throws {
        let library = Library(root: root)
        for raw in ["John 3:16", "约 3:16", "約翰福音３：１６"] {
            let result = try await library.search(raw, version: TextVersion.find("cuvs"), modes: [.keyword], testament: 0)
            XCTAssertEqual(result.hits.first?.verse.key, VerseKey(43, 3, 16), raw)
        }
        let lotus = try await library.search("《妙法蓮華經》第二十五品第一段", version: TextVersion.find("lotus_sutra"), modes: [.keyword], testament: 0)
        XCTAssertEqual(lotus.hits.first?.verse.key, VerseKey(76, 25, 1))
        let range = try await library.search("Quran 94:5-6", version: TextVersion.find("quran_ar"), modes: [.keyword], testament: 0)
        XCTAssertEqual(range.hits.map(\.verse.key), [VerseKey(67,94,5), VerseKey(67,94,6)])
        for raw in ["John 3:0", "John 3:18-16", "John 999:1", "John 3:999"] {
            let invalid = try await library.search(raw, version: TextVersion.find("kjv"), modes: [.keyword], testament: 0)
            XCTAssertTrue(invalid.hits.isEmpty, raw)
        }
    }
    func testLatinComparisonUsesMappedPsalmNumber() async throws {
        let library = Library(root: root)
        let comparisons = try await library.comparisons(TextVersion.find("vulgate"), key: VerseKey(121,22,1))
        let chinese = comparisons.first { $0.version.id == "cuvs" }?.verse
        XCTAssertEqual(chinese?.key, VerseKey(19,23,1))
        XCTAssertTrue(chinese?.text.contains("牧者") == true)
    }
    func testMergedVerseIsResolvedToActualSource() async throws {
        let library = Library(root: root)
        let verse = try await library.resolved(TextVersion.find("wenli"), key: VerseKey(40,6,34))
        XCTAssertEqual(verse?.key, VerseKey(40,6,33))
    }
    func testTokenizerMatchesAndroidFixturesExactly() throws {
        struct Fixture: Decodable { let text: String; let ids: [Int64] }
        let fixtures = try JSONDecoder().decode([Fixture].self, from: Data(contentsOf: root.appendingPathComponent("tokenizer-fixtures.json")))
        let tokenizer = try WordPieceTokenizer(vocabulary: String(contentsOf: root.appendingPathComponent("semantic/vocab.txt"), encoding: .utf8).components(separatedBy: "\n"))
        for fixture in fixtures { XCTAssertEqual(tokenizer.encode(fixture.text), fixture.ids, fixture.text) }
    }
    func testActualOfflineModelRetrievalAndCorpusSwitch() async throws {
        let semantic = try SemanticSearch(root: root)
        let vector = try semantic.embedding("我想喝水")
        XCTAssertEqual(vector.count, 512)
        XCTAssertEqual(vector.reduce(Float(0)) { $0 + $1*$1 }, 1, accuracy: 0.001)
        let library = Library(root: root)
        for id in ["cuvs", "quran_zh", "analects", "lotus_sutra", "cuvs"] {
            let query = id == "analects" ? "学习要结合思考" : id == "lotus_sutra" ? "若有无量百千万亿众生受诸苦恼" : "帮助别人"
            let hits = try await library.search(query, version: TextVersion.find(id), modes: [.semantic], testament: 0).hits
            XCTAssertFalse(hits.isEmpty, id)
            XCTAssertTrue(hits.allSatisfy { $0.score.isFinite })
            if id == "analects" { XCTAssertTrue(hits.prefix(5).contains { $0.verse.key == VerseKey(68,2,15) }) }
        }
        // A testament filter applies before the candidate limit, so each side fills its own results.
        for testament in [1, 2] {
            let hits = try await library.search("不要忧虑", version: TextVersion.find("cuvs"), modes: [.semantic], testament: testament).hits
            XCTAssertFalse(hits.isEmpty)
            XCTAssertTrue(hits.allSatisfy { ($0.verse.key.book < 40) == (testament == 1) })
        }
    }
    func testWordEvidenceMatchesAndroidFixture() throws {
        struct Item: Decodable { let key: String; let score: Double }
        struct Case: Decodable { let version: String; let query: String; let seeds: [String]; let evidence: [Item] }
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "semantic-evidence-fixture", withExtension: "json"))
        struct Expression: Decodable { let version: String; let phrases: [String]; let keys: [String] }
        let expressions = try JSONDecoder().decode([Expression].self, from: Data(contentsOf: root.appendingPathComponent("expressions.json")))
        let concepts = try SemanticConcepts(contents: String(contentsOf: root.appendingPathComponent("semantic/concepts.txt"), encoding: .utf8))
        for item in try JSONDecoder().decode([Case].self, from: Data(contentsOf: url)) {
            var phrases: [VerseKey: [String]] = [:]
            for group in expressions where group.version == item.version {
                for key in group.keys.compactMap(VerseKey.init(encoded:)) { phrases[key, default: []] += group.phrases }
            }
            let stream = StreamedEvidence(item.query, concepts: concepts, phrases: phrases)
            let contents = try String(contentsOf: root.appendingPathComponent("bibles/\(item.version).tsv"), encoding: .utf8)
            for line in contents.split(whereSeparator: \.isNewline) where !line.hasPrefix("#") {
                let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
                stream.add(Verse(key: VerseKey(Int(fields[0])!, Int(fields[1])!, Int(fields[2])!), text: fields[3], normalized: fields[4],
                                 gloss: fields.count > 5 ? fields[5] : ""))
            }
            let evidence = stream.finish()
            XCTAssertEqual(evidence.seeds, Set(item.seeds.compactMap(VerseKey.init(encoded:))), item.query)
            for expected in item.evidence {
                let key = try XCTUnwrap(VerseKey(encoded: expected.key))
                XCTAssertEqual(evidence[key], expected.score, accuracy: 1e-9, "\(item.query) \(expected.key)")
            }
        }
    }
    @MainActor func testLanguageChangesKeepSavedDataAndTextVersionIndependent() async throws {
        let suite = "YanJingTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let model = AppModel(defaults: defaults, root: root)
        let version = TextVersion.find("cuvs")
        let verses = try await model.library.chapter(version, book: 43, chapter: 3)
        let verse = try XCTUnwrap(verses.first)
        model.toggleSave(verse, version)
        for language in [AppLanguage.english, .simplified, .traditional] {
            model.language = language
            XCTAssertNotEqual(model.text("tab.settings"), "tab.settings")
            XCTAssertEqual(model.saved.first?.verse.text, verse.text)
        }
        let restored = AppModel(defaults: defaults, root: root)
        XCTAssertEqual(restored.language, .traditional)
        XCTAssertEqual(restored.saved.first?.verse, verse)
        defaults.set("cuvs", forKey: "version")
        defaults.set([43, 3], forKey: "position.verses")
        let reader = AppModel(defaults: defaults, root: root)
        reader.load()
        for _ in 0..<200 {
            if !reader.loading { break }
            try await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertFalse(reader.loading)
        XCTAssertEqual(reader.readerBook, 43)
        XCTAssertEqual(reader.readerChapter, 3)
        XCTAssertTrue(reader.readerVerses.contains { $0.key == VerseKey(43,3,16) })
    }
}
