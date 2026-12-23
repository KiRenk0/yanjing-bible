import Foundation

// Line-for-line counterpart of app/src/main/java/org/yanjing/app/core/semantic/SemanticEvidence.kt.
// Text is compared as UTF-16 units, as on Android. semantic-evidence-fixture.json holds Android's
// results; change both implementations together and regenerate it.

struct EvidenceWindow {
    let text: [UInt16]
    let concepts: UInt64
}

final class SemanticConcepts {
    private struct Term {
        let text: [UInt16]
        let replacement: [UInt16]
        let bits: UInt64
    }
    private let terms: [UInt16: [Term]]

    init(contents: String) throws {
        let groups: [[[UInt16]]] = contents.split(whereSeparator: \.isNewline).filter { !$0.hasPrefix("#") }.map { line in
            line.split(separator: "|").map { Array(TextTools.normalize(String($0)).utf16) }
        }
        guard (1...63).contains(groups.count), groups.allSatisfy({ group in !group.isEmpty && group.allSatisfy { !$0.isEmpty } }) else {
            throw LibraryError.invalidData("concepts")
        }
        var replacements: [[UInt16]: [UInt16]] = [:]
        var bits: [[UInt16]: UInt64] = [:]
        for (index, group) in groups.enumerated() {
            for term in group {
                replacements[term] = group[0]
                bits[term, default: 0] |= UInt64(1) << UInt64(index)
            }
        }
        var result: [UInt16: [Term]] = [:]
        for (term, replacement) in replacements {
            result[term[0], default: []].append(Term(text: term, replacement: replacement, bits: bits[term] ?? 0))
        }
        terms = result.mapValues { list in list.sorted { $0.text.count > $1.text.count } }
    }

    private static func matches(_ term: [UInt16], in text: ArraySlice<UInt16>, at index: Int) -> Bool {
        guard index + term.count <= text.endIndex else { return false }
        for offset in term.indices where text[index + offset] != term[offset] { return false }
        return true
    }

    /// Leftmost, longest replacement with the first word of each synonym group.
    func fold(_ text: ArraySlice<UInt16>) -> [UInt16] {
        var result: [UInt16] = []
        result.reserveCapacity(text.count)
        var index = text.startIndex
        while index < text.endIndex {
            if let term = terms[text[index]]?.first(where: { Self.matches($0.text, in: text, at: index) }) {
                result.append(contentsOf: term.replacement)
                index += term.text.count
            } else {
                result.append(text[index])
                index += 1
            }
        }
        return result
    }

    func mask(_ text: ArraySlice<UInt16>) -> UInt64 {
        var bits: UInt64 = 0
        for index in text.indices {
            guard let candidates = terms[text[index]] else { continue }
            for term in candidates where Self.matches(term.text, in: text, at: index) { bits |= term.bits }
        }
        return bits
    }

    /// Overlapping windows keep one long paragraph from matching every query by sheer length.
    func windows(_ normalized: String) -> [EvidenceWindow] {
        let units = Array(normalized.utf16)
        return stride(from: 0, to: units.count, by: 120).map { start in
            let part = units[start..<min(start + 180, units.count)]
            return EvidenceWindow(text: fold(part), concepts: mask(part))
        }
    }
}

struct EvidenceMatch {
    let letters: [Bool]
    let grams: [Bool]
    let concepts: UInt64
}

struct EvidenceQuery {
    private static let stop = Set("的了是我你他她它们在有和与及就也都这那吗呢吧啊呀不着把被个地得为以而其之乎者也要能会应该不能一个自己别人什么怎么为什么是否时候".utf16)
    let letters: [UInt16]
    let scored: [Bool]
    private let grams: [(UInt16, UInt16)]
    let concepts: UInt64

    init(_ raw: String, concepts table: SemanticConcepts) {
        let normalized = Array(TextTools.normalize(raw).utf16)
        let folded = table.fold(normalized[...])
        var seen = Set<UInt16>()
        letters = folded.filter { seen.insert($0).inserted }
        scored = letters.map { !Self.stop.contains($0) }
        var pairs: [(UInt16, UInt16)] = []
        var known = Set<UInt32>()
        for index in folded.indices.dropLast() {
            let first = folded[index], second = folded[index + 1]
            guard known.insert(UInt32(first) << 16 | UInt32(second)).inserted else { continue }
            if !Self.stop.contains(first) || !Self.stop.contains(second) { pairs.append((first, second)) }
        }
        grams = pairs
        concepts = table.mask(normalized[...])
    }

    func match(_ window: EvidenceWindow) -> EvidenceMatch? {
        let text = window.text
        let present = Set(text)
        let foundLetters = letters.map { present.contains($0) }
        let shared = concepts & window.concepts
        guard shared != 0 || foundLetters.contains(true) else { return nil }
        let foundGrams = grams.map { first, second -> Bool in
            guard present.contains(first), present.contains(second) else { return false }
            for index in text.indices.dropLast() where text[index] == first && text[index + 1] == second { return true }
            return false
        }
        return EvidenceMatch(letters: foundLetters, grams: foundGrams, concepts: shared)
    }

    /// Rare letters weigh more. The result never exceeds 0.33.
    func scorer(documents: Int, frequency: [Int]) -> (EvidenceMatch) -> Double {
        let idf = frequency.map { log(1.0 + Double(documents) / Double(1 + $0)) }
        let position = Dictionary(uniqueKeysWithValues: letters.enumerated().map { ($0.element, $0.offset) })
        let letterWeights = letters.indices.map { scored[$0] ? idf[$0] : 0 }
        let gramWeights = grams.map { first, second -> Double in
            let left = position[first].map { idf[$0] } ?? 0
            let right = position[second].map { idf[$0] } ?? 0
            return (left + right) / 2
        }
        let letterTotal = max(letterWeights.reduce(0, +), 1e-9)
        let gramTotal = max(gramWeights.reduce(0, +), 1e-9)
        let conceptTotal = Double(max(concepts.nonzeroBitCount, 1))
        return { match in
            var letterSum = 0.0, gramSum = 0.0
            for index in letterWeights.indices where match.letters[index] { letterSum += letterWeights[index] }
            for index in gramWeights.indices where match.grams[index] { gramSum += gramWeights[index] }
            let letterPart = 0.08 * letterSum / letterTotal
            let gramPart = 0.13 * gramSum / gramTotal
            return letterPart + gramPart + 0.12 * Double(match.concepts.nonzeroBitCount) / conceptTotal
        }
    }
}

/// Evidence for one query over a corpus read once from disk; only matching windows are kept.
final class StreamedEvidence {
    private let concepts: SemanticConcepts
    private let phrases: [VerseKey: [String]]
    private let query: EvidenceQuery
    private var frequency: [Int]
    private var documents: [(key: VerseKey, matches: [EvidenceMatch])] = []
    private var count = 0

    init(_ raw: String, concepts: SemanticConcepts, phrases: [VerseKey: [String]]) {
        self.concepts = concepts
        self.phrases = phrases
        query = EvidenceQuery(raw, concepts: concepts)
        frequency = Array(repeating: 0, count: query.letters.count)
    }

    func add(_ verse: Verse) {
        count += 1
        var texts = [verse.normalized]
        if !verse.gloss.isEmpty { texts.append(TextTools.normalize(verse.gloss)) }
        texts += (phrases[verse.key] ?? []).map { TextTools.normalize($0) }
        let matches = texts.flatMap { concepts.windows($0) }.compactMap { query.match($0) }
        guard !matches.isEmpty else { return }
        for index in frequency.indices where matches.contains(where: { $0.letters[index] }) { frequency[index] += 1 }
        documents.append((verse.key, matches))
    }

    func finish() -> Evidence {
        let score = query.scorer(documents: count, frequency: frequency)
        let rare = query.letters.indices.filter { query.scored[$0] && frequency[$0] > 0 }.sorted {
            (frequency[$0], query.letters[$0]) < (frequency[$1], query.letters[$1])
        }.prefix(2)
        var scores: [VerseKey: Double] = [:]
        var possible: [(key: VerseKey, score: Double)] = []
        for document in documents {
            let value = document.matches.map(score).max() ?? 0
            scores[document.key] = value
            if document.matches.contains(where: { match in match.concepts != 0 || rare.contains { match.letters[$0] } }) {
                possible.append((document.key, value))
            }
        }
        possible.sort { SemanticScore.precedes($0.score, $0.key, $1.score, $1.key) }
        return Evidence(scores: scores, seeds: Set(possible.prefix(32).filter { $0.score >= 0.1 }.map(\.key)))
    }

    struct Evidence {
        let scores: [VerseKey: Double]
        let seeds: Set<VerseKey>
        subscript(key: VerseKey) -> Double { scores[key] ?? 0 }
    }
}

enum SemanticScore {
    /// Weaker matches are dropped before word evidence is considered.
    static let minimumCosine = Double(Float(0.42))

    static func value(cosine: Double, evidence: Double) -> Double { cosine + 0.5 * evidence }

    /// An absolute floor rejects weak matches; the relative floor removes long, irrelevant tails.
    static func cutoff(best: Double) -> Double { max(0.5, best - 0.15) }

    /// Higher scores first; equal scores follow the encoded key, as on Android.
    static func precedes(_ leftScore: Double, _ leftKey: VerseKey, _ rightScore: Double, _ rightKey: VerseKey) -> Bool {
        if leftScore != rightScore { return leftScore > rightScore }
        return leftKey.encoded < rightKey.encoded
    }

    private struct Scored {
        let key: VerseKey
        let cosine: Double
        let score: Double
    }

    static func rank(_ candidates: [(VerseKey, Double)], evidence: StreamedEvidence.Evidence) -> [(VerseKey, Double)] {
        var scored: [Scored] = []
        scored.reserveCapacity(candidates.count)
        for (key, cosine) in candidates {
            scored.append(Scored(key: key, cosine: cosine, score: value(cosine: cosine, evidence: evidence[key])))
        }
        scored.sort { precedes($0.score, $0.key, $1.score, $1.key) }
        guard let best = scored.first?.score else { return [] }
        let floor = cutoff(best: best)
        var result: [(VerseKey, Double)] = []
        for item in scored where item.cosine >= minimumCosine && item.score >= floor { result.append((item.key, item.score)) }
        return result
    }
}
