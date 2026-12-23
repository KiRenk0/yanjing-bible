import Foundation

enum HighlightColor: String, CaseIterable, Codable, Identifiable, Sendable {
    case yellow, green, blue, pink
    var id: String { rawValue }
}

struct ChapterRef: Equatable, Sendable {
    let book: Int
    let chapter: Int
}

/// Chapters continue into the neighbouring book, using only the books this version really contains.
struct ChapterOrder: Sendable {
    private let books: [(book: Int, count: Int)]
    init(_ counts: [Int: Int]) { books = counts.sorted { $0.key < $1.key }.map { (book: $0.key, count: $0.value) } }

    func next(_ book: Int, _ chapter: Int) -> ChapterRef? {
        guard let index = books.firstIndex(where: { $0.book == book }) else { return nil }
        if chapter < books[index].count { return ChapterRef(book: book, chapter: chapter + 1) }
        return index + 1 < books.count ? ChapterRef(book: books[index + 1].book, chapter: 1) : nil
    }
    func previous(_ book: Int, _ chapter: Int) -> ChapterRef? {
        guard let index = books.firstIndex(where: { $0.book == book }) else { return nil }
        if chapter > 1 { return ChapterRef(book: book, chapter: chapter - 1) }
        return index > 0 ? ChapterRef(book: books[index - 1].book, chapter: books[index - 1].count) : nil
    }
}

struct ReadingTheme: Decodable, Identifiable, Sendable {
    let id: String
    let title: DevotionText
    private let keys: [String]
    var verses: [VerseKey] { keys.compactMap(VerseKey.init(encoded:)) }
}

struct PlanSegment: Decodable, Equatable, Sendable {
    let book: Int, firstChapter: Int, firstVerse: Int, lastChapter: Int, lastVerse: Int
    var start: VerseKey { VerseKey(book, firstChapter, firstVerse) }
    init(from decoder: Decoder) throws {
        var values = try decoder.unkeyedContainer()
        book = try values.decode(Int.self)
        firstChapter = try values.decode(Int.self)
        firstVerse = try values.decode(Int.self)
        lastChapter = try values.decode(Int.self)
        lastVerse = try values.decode(Int.self)
    }
}

struct ReadingPlan: Decodable, Identifiable, Sendable {
    let id: String
    let title: DevotionText
    let corpus: String
    let days: [[PlanSegment]]
    /// Days are numbered from 1. Skipped days stay first in line, so nothing is lost by missing one.
    func nextDay(_ done: Set<Int>) -> Int? { days.indices.map { $0 + 1 }.first { !done.contains($0) } }
}

enum DailyScope: String, CaseIterable, Identifiable, Sendable {
    case all, bible, quran, confucian, buddhist, taoist
    var id: String { rawValue }
}

struct ReadingCatalog: Sendable {
    let themes: [ReadingTheme]
    let plans: [ReadingPlan]
    private let daily: [String: [VerseKey]]
    private let mixed: [VerseKey]

    init(root: URL) throws {
        func data(_ name: String) throws -> Data { try Data(contentsOf: root.appendingPathComponent("reading/\(name).json")) }
        themes = try JSONDecoder().decode([ReadingTheme].self, from: data("themes"))
        plans = try JSONDecoder().decode([ReadingPlan].self, from: data("plans"))
        let lists = try JSONDecoder().decode([String: [String]].self, from: data("daily")).mapValues { $0.compactMap(VerseKey.init(encoded:)) }
        daily = lists
        // Every tradition is spread evenly over the cycle, exactly as in Android's ReadingCatalog.
        var positions: [(position: Int, order: Int, key: VerseKey)] = []
        for (order, scope) in DailyScope.allCases.dropFirst().enumerated() {
            guard let keys = lists[scope.rawValue], !keys.isEmpty else { throw LibraryError.invalidData("daily") }
            for (index, key) in keys.enumerated() {
                let position: Int = (2 * index + 1) * 1_000_000 / (2 * keys.count)
                positions.append((position: position, order: order, key: key))
            }
        }
        positions.sort { left, right in
            if left.position != right.position { return left.position < right.position }
            return left.order < right.order
        }
        mixed = positions.map { $0.key }
    }

    func dailyKey(_ epochDay: Int, scope: DailyScope) -> VerseKey {
        let keys = daily[scope.rawValue] ?? mixed
        return keys[((epochDay % keys.count) + keys.count) % keys.count]
    }

    /// The local calendar date as a day number, matching java.time.LocalDate.toEpochDay().
    static func epochDay(_ date: Date = .now, timeZone: TimeZone = .current) -> Int {
        var local = Calendar(identifier: .gregorian)
        local.timeZone = timeZone
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(secondsFromGMT: 0)!
        let midnight = utc.date(from: local.dateComponents([.year, .month, .day], from: date)) ?? date
        return Int((midnight.timeIntervalSince1970 / 86_400).rounded(.down))
    }
}

/// "16-18, 20" for verses inside one chapter.
func verseRanges(_ verses: [Int]) -> String {
    var ranges: [ClosedRange<Int>] = []
    for verse in Set(verses).sorted() {
        if let last = ranges.last, last.upperBound + 1 == verse { ranges[ranges.count - 1] = last.lowerBound...verse }
        else { ranges.append(verse...verse) }
    }
    return ranges.map { $0.count == 1 ? "\($0.lowerBound)" : "\($0.lowerBound)-\($0.upperBound)" }.joined(separator: ", ")
}
