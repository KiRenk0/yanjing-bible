import Foundation
import CoreFoundation

struct BackupPreview: Sendable {
    let items: [SavedPassage]
    let skipped: Int
    var highlights: [String: HighlightColor] = [:]

    func summary(current: [SavedPassage]) -> (added: Int, merged: Int, skipped: Int) {
        let ids = Set(current.map(\.id))
        let merged = items.filter { ids.contains($0.id) }.count
        return (items.count - merged, merged, skipped)
    }
}

enum SavedBackup {
    static let maxBytes = 8 * 1024 * 1024
    private static let maxEntries = 20_000
    private static let maxTimestamp: Int64 = 253_402_300_799_999
    enum Failure: Error { case invalid }

    private struct Entry: Encodable {
        let version: String
        let key: String
        let text: String
        let note: String
        let tags: [String]
        let savedAt: Int64
        let updatedAt: Int64
        let noteUpdatedAt: Int64?
    }

    private struct Document: Encodable {
        let schema = 1
        let app = "yanjing"
        let exportedAt: Int64
        let saved: [Entry]
        /// Left out when empty: earlier releases ignore it and still read the saved passages.
        let highlights: [Mark]?
    }

    private struct Mark: Encodable {
        let version: String
        let key: String
        let color: HighlightColor
    }

    static func milliseconds(_ date: Date) -> Int64 {
        let value = date.timeIntervalSince1970 * 1000
        return value.isFinite && value >= 0 && value <= Double(maxTimestamp) ? Int64(value.rounded(.down)) : 0
    }

    static func note(_ value: String) -> String { String(value.unicodeScalars.prefix(2_000)) }

    static func tags(_ values: [String]) -> [String] {
        var seen = Set<String>()
        return values.map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).unicodeScalars.prefix(80)) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    static func filter(_ items: [SavedPassage], group: String?, tag: String?, query: String,
                       reference: (VerseKey) -> String) -> [SavedPassage] {
        let term = TextTools.simplified(query.trimmingCharacters(in: .whitespacesAndNewlines)).lowercased()
        return items.filter { item in
            (group == nil || group == TextVersion.find(item.versionID).group) && (tag == nil || item.tags.contains(tag!)) &&
                (term.isEmpty || ([item.verse.text, reference(item.verse.key), item.verse.id, item.note] + item.tags)
                    .contains { TextTools.simplified($0).lowercased().contains(term) })
        }
    }

    static func json(_ items: [SavedPassage], now: Date = .now, highlights: [String: HighlightColor] = [:]) throws -> Data {
        guard items.count <= maxEntries, highlights.count <= maxEntries else { throw Failure.invalid }
        let entries = items.map { item in
            Entry(version: item.versionID, key: item.verse.id, text: item.verse.text, note: item.note, tags: item.tags,
                  savedAt: item.savedAt, updatedAt: item.updatedAt, noteUpdatedAt: item.noteUpdatedAt)
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        let marks = highlights.sorted { $0.key < $1.key }.compactMap { id, color -> Mark? in
            let parts = id.split(separator: "/", maxSplits: 1).map(String.init)
            return parts.count == 2 ? Mark(version: parts[0], key: parts[1], color: color) : nil
        }
        let data = try encoder.encode(Document(exportedAt: milliseconds(now), saved: entries, highlights: marks.isEmpty ? nil : marks))
        guard data.count <= maxBytes else { throw Failure.invalid }
        return data
    }

    static func read(_ url: URL) throws -> Data {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var data = Data()
        while let chunk = try file.read(upToCount: 64 * 1024), !chunk.isEmpty {
            try Task.checkCancellation()
            guard data.count + chunk.count <= maxBytes else { throw Failure.invalid }
            data.append(chunk)
        }
        return data
    }

    static func decode(_ data: Data) throws -> BackupPreview {
        guard data.count <= maxBytes, String(data: data, encoding: .utf8) != nil,
              let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              integer(root["schema"]) == 1, root["app"] as? String == "yanjing",
              let exportedAt = integer(root["exportedAt"]), (0...maxTimestamp).contains(exportedAt),
              let entries = root["saved"] as? [Any], entries.count <= maxEntries else { throw Failure.invalid }
        try checkObjectKeys(data)
        var results: [SavedPassage] = []
        var indices: [String: Int] = [:]
        var skipped = 0
        for entry in entries {
            try Task.checkCancellation()
            guard let object = entry as? [String: Any], let item = decodeEntry(object) else { skipped += 1; continue }
            if let index = indices[item.id] { results[index] = combine(results[index], item); skipped += 1 }
            else { indices[item.id] = results.count; results.append(item) }
        }
        var highlights: [String: HighlightColor] = [:]
        if let value = root["highlights"] {
            guard let marks = value as? [Any], marks.count <= maxEntries else { throw Failure.invalid }
            for case let mark as [String: Any] in marks {
                guard let id = mark["version"] as? String, let version = TextVersion.all.first(where: { $0.id == id }),
                      let encoded = mark["key"] as? String, let key = VerseKey(encoded: encoded), key.encoded == encoded, version.acceptsBook(key.book),
                      let color = (mark["color"] as? String).flatMap(HighlightColor.init(rawValue:)) else { continue }
                highlights["\(id)/\(encoded)"] = color
            }
        }
        return BackupPreview(items: results, skipped: skipped, highlights: highlights)
    }

    // Foundation validates the JSON syntax but collapses repeated member names.
    private static func checkObjectKeys(_ data: Data) throws {
        try data.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) in
            let decoder = JSONDecoder()
            var keysAtDepth: [Int: Set<String>] = [:]
            var depth = 0
            var position = 0
            while position < bytes.count {
                let token = bytes[position]
                position += 1
                switch token {
                case 123: // {
                    depth += 1
                    keysAtDepth[depth] = []
                case 91: // [
                    depth += 1
                case 125, 93: // } or ]
                    keysAtDepth.removeValue(forKey: depth)
                    depth -= 1
                case 34: // quoted string
                    let start = position - 1
                    var escaped = false
                    while position < bytes.count, bytes[position] != 34 {
                        if bytes[position] == 92 { escaped = true; position += 2 }
                        else { position += 1 }
                    }
                    guard position < bytes.count else { throw Failure.invalid }
                    position += 1
                    var next = position
                    while next < bytes.count, [9, 10, 13, 32].contains(bytes[next]) { next += 1 }
                    if next < bytes.count, bytes[next] == 58 {
                        let key = escaped ? try decoder.decode(String.self, from: Data(bytes[start..<position]))
                            : String(decoding: bytes[(start + 1)..<(position - 1)], as: UTF8.self)
                        guard keysAtDepth[depth, default: []].insert(key).inserted else { throw Failure.invalid }
                    }
                default: break
                }
                guard (0...13).contains(depth) else { throw Failure.invalid }
            }
        }
    }

    private static func integer(_ value: Any?) -> Int64? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
              !["f", "d"].contains(String(cString: number.objCType)) else { return nil }
        return Int64(number.stringValue)
    }

    private static func decodeEntry(_ object: [String: Any]) -> SavedPassage? {
        guard let id = object["version"] as? String, let version = TextVersion.all.first(where: { $0.id == id }),
              let encoded = object["key"] as? String,
              encoded.range(of: "^[1-9][0-9]{0,2}:[1-9][0-9]{0,2}:[1-9][0-9]{0,2}$", options: .regularExpression) != nil,
              let key = VerseKey(encoded: encoded), version.acceptsBook(key.book),
              let text = object["text"] as? String, text.utf16.count <= 100_000,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let note = object["note"].map { $0 as? String } ?? ""
        let tags = object["tags"].map { $0 as? [String] } ?? []
        let savedAt = object["savedAt"].map { integer($0) } ?? 0
        let updatedAt = object["updatedAt"].map { integer($0) } ?? savedAt
        let noteUpdatedAt = object["noteUpdatedAt"].map { integer($0) } ?? updatedAt
        guard let note, let tags, tags.count <= maxEntries, let savedAt, let updatedAt, let noteUpdatedAt,
              (0...maxTimestamp).contains(savedAt), (0...maxTimestamp).contains(updatedAt),
              (0...updatedAt).contains(noteUpdatedAt) else { return nil }
        let verse = Verse(key: key, text: text, normalized: TextTools.normalize(text, arabic: version.isRTL, latin: id == "vulgate"), gloss: "")
        return SavedPassage(versionID: id, verse: verse, date: Date(timeIntervalSince1970: Double(savedAt) / 1000),
                            note: note, tags: tags, savedAt: savedAt, updatedAt: updatedAt,
                            noteUpdatedAt: noteUpdatedAt == updatedAt ? nil : noteUpdatedAt)
    }

    private static func combine(_ existing: SavedPassage, _ incoming: SavedPassage) -> SavedPassage {
        var result = existing
        let blank: (String) -> Bool = { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        let useIncoming = !blank(incoming.note) && (blank(existing.note) || incoming.effectiveNoteUpdatedAt > existing.effectiveNoteUpdatedAt)
        let noteSource = useIncoming ? incoming : existing
        result.note = noteSource.note
        result.tags = tags(existing.tags + incoming.tags)
        result.updatedAt = max(existing.updatedAt, incoming.updatedAt)
        result.noteUpdatedAt = noteSource.effectiveNoteUpdatedAt == result.updatedAt ? nil : noteSource.effectiveNoteUpdatedAt
        result.savedAt = [existing.savedAt, incoming.savedAt].filter { $0 > 0 }.min() ?? 0
        return result
    }

    static func merge(_ current: [SavedPassage], _ backup: BackupPreview) -> [SavedPassage] {
        var incoming = Dictionary(uniqueKeysWithValues: backup.items.map { ($0.id, $0) })
        let retained = current.map { existing in incoming.removeValue(forKey: existing.id).map { combine(existing, $0) } ?? existing }
        return retained + backup.items.filter { incoming[$0.id] != nil }
    }

    static func markdown(_ items: [SavedPassage], title: String, noteLabel: String, tagLabel: String, sourceLabel: String,
                         reference: (VerseKey) -> String, versionTitle: (TextVersion) -> String) -> Data {
        func escaped(_ value: String) -> String {
            let html = value.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
                .replacingOccurrences(of: ">", with: "&gt;")
            return html.reduce(into: "") { result, character in
                if "\\*_`[]#".contains(character) { result.append("\\") }
                result.append(character)
            }
        }
        func quote(_ value: String) -> String {
            value.components(separatedBy: .newlines).map { "> " + escaped($0) }.joined(separator: "\n")
        }
        var lines = ["# " + title]
        for item in items {
            let version = TextVersion.find(item.versionID)
            lines += ["\n## " + escaped(reference(item.verse.key)) + " · " + escaped(versionTitle(version)), "", quote(item.verse.text)]
            if !item.note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { lines += ["", "**" + noteLabel + "**", quote(item.note)] }
            if !item.tags.isEmpty { lines += ["", "**" + tagLabel + "** · " + item.tags.map(escaped).joined(separator: ", ")] }
            lines += ["", "**" + sourceLabel + "** · " + escaped(version.credit)]
        }
        return Data((lines.joined(separator: "\n") + "\n").utf8)
    }
}
