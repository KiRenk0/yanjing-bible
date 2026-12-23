import XCTest
@testable import YanJing

final class ReadingTests: XCTestCase {
    private var root: URL { Bundle.main.resourceURL!.appendingPathComponent("Corpus") }

    func testDailyOrderMatchesAndroidAndDates() throws {
        struct Fixture: Decodable { let start: Int; let all: [String] }
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "daily-fixture", withExtension: "json"))
        let fixture = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        let catalog = try ReadingCatalog(root: root)
        XCTAssertEqual(fixture.all.indices.map { catalog.dailyKey(fixture.start + $0, scope: .all).encoded }, fixture.all)
        XCTAssertEqual(catalog.dailyKey(-5, scope: .taoist).book, 74)
        let zone = try XCTUnwrap(TimeZone(identifier: "Asia/Shanghai"))
        // 2026-01-01 00:30 in Shanghai is still 2025 in UTC; the local date decides.
        XCTAssertEqual(ReadingCatalog.epochDay(Date(timeIntervalSince1970: 1_767_198_600), timeZone: zone), fixture.start)
    }

    func testChaptersContinueAcrossBooksThatExist() {
        let order = ChapterOrder([40: 28, 41: 16, 43: 21])
        XCTAssertEqual(order.next(40, 28), ChapterRef(book: 41, chapter: 1))
        XCTAssertEqual(order.next(41, 16), ChapterRef(book: 43, chapter: 1))
        XCTAssertEqual(order.previous(41, 1), ChapterRef(book: 40, chapter: 28))
        XCTAssertNil(order.next(43, 21))
        XCTAssertNil(order.previous(40, 1))
        XCTAssertEqual(verseRanges([18, 16, 17, 20, 16]), "16-18, 20")
    }

    func testPlansAndThemesResolve() async throws {
        let catalog = try ReadingCatalog(root: root), library = Library(root: root)
        XCTAssertEqual(catalog.themes.count, 20)
        XCTAssertEqual(catalog.plans.first { $0.id == "quran" }?.days.count, 30)
        XCTAssertEqual(catalog.plans.first { $0.id == "psalms" }?.nextDay([1, 3]), 2)
        for plan in catalog.plans { XCTAssertTrue(plan.days.allSatisfy { !$0.isEmpty }, plan.id) }
        let bible = catalog.themes.flatMap(\.verses).filter { $0.book <= 66 }
        for id in ["cuvs", "kjv", "vulgate"] {
            let found = try await library.canonicalPassage(TextVersion.find(id), keys: bible)
            XCTAssertGreaterThanOrEqual(found.count, Set(bible).count, id)
        }
    }

    @MainActor func testHighlightsPlansAndLinksPersist() async throws {
        let suite = "ReadingTests.\(UUID())"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("cuvs", forKey: "version")
        let model = AppModel(defaults: defaults, root: root)
        let verses = try await model.library.chapter(TextVersion.find("cuvs"), book: 43, chapter: 3)
        model.setHighlight(Array(verses.prefix(2)), TextVersion.find("cuvs"), .green)
        model.setHighlight([verses[0]], TextVersion.find("cuvs"), nil)
        let plan = try XCTUnwrap(model.reading?.plans.first)
        model.markPlan(plan, day: 1, done: true)
        let restored = AppModel(defaults: defaults, root: root)
        XCTAssertEqual(restored.highlights, ["cuvs/43:3:2": .green])
        XCTAssertEqual(restored.planProgress[plan.id], [1])

        let plain = try SavedBackup.json([], now: Date(timeIntervalSince1970: 1))
        XCTAssertFalse(String(decoding: plain, as: UTF8.self).contains("highlights"))
        let backup = try SavedBackup.decode(SavedBackup.json([], highlights: ["cuvs/43:3:16": .pink, "cuvs/43:999:1": .blue]))
        let valid = try await model.validateBackup(backup)
        XCTAssertEqual(valid.highlights, ["cuvs/43:3:16": .pink])

        model.lookUp(" 学而不思\n则罔 ")
        XCTAssertEqual(model.query, "学而不思 则罔")
        XCTAssertTrue(model.allTexts)
        model.open(try XCTUnwrap(URL(string: "yanjing://open?version=analects&key=68:2:15")))
        XCTAssertEqual(model.tab, "read")
        XCTAssertEqual(model.version.id, "analects")
        model.open(try XCTUnwrap(URL(string: "yanjing://open?version=cuvs&key=68:2:15")))
        XCTAssertEqual(model.version.id, "analects")
        XCTAssertTrue(model.exported(Array(verses[15...17]), TextVersion.find("cuvs")).contains("3:16-18"))
    }

    func testShareImagesShowTheWholePassageOrNothing() async throws {
        let library = Library(root: root), version = TextVersion.find("analects")
        let verse = try await library.versesAt(version, keys: [VerseKey(68, 2, 15)]).values.first
        let passage = SharePassage(verses: [try XCTUnwrap(verse)], version: version, reference: "2:15", versionTitle: "Analects")
        for style in ShareStyle.allCases {
            let image = try XCTUnwrap(ShareImage.render(passage, style: style))
            XCTAssertGreaterThanOrEqual(image.size.width, 1080)
        }
        let cuvs = TextVersion.find("cuvs")
        let psalm = try await library.chapter(cuvs, book: 19, chapter: 119)
        for style in ShareStyle.allCases {
            XCTAssertNil(ShareImage.render(SharePassage(verses: psalm, version: cuvs, reference: "", versionTitle: ""), style: style))
        }
        XCTAssertTrue(ShareImage.columns("一二三四五六七八九十，下一列", rows: 10)[0].hasSuffix("，"))
    }
}
