import Foundation

/// A single actor owns the loaded corpora and ONNX session; no inference or TSV parsing runs on the UI thread.
actor Library {
    let root: URL
    private var cache: [String: [Verse]] = [:]
    private var semantic: SemanticSearch?
    private var english: SemanticSearch?
    private let pack: EnglishManifest?
    private var latinMap: [VerseKey: [VerseKey]]?
    private var inverseLatinMap: [VerseKey: [VerseKey]]?
    private var bridges: [String: String]?
    private var concepts: SemanticConcepts?
    private var expressions: [Expression]?
    private let encodeQuery: (@Sendable (String) throws -> [Float])?
    init(root: URL, encodeQuery: (@Sendable (String) throws -> [Float])? = nil) {
        self.root = root
        self.encodeQuery = encodeQuery
        pack = try? EnglishManifest.load(root: root)
    }

    /// English questions use the English pack when it is installed. A Vulgate reader may well be typing Latin.
    private func usesEnglish(_ raw: String, _ version: TextVersion) -> Bool {
        version.group == "bible" && version.id != "vulgate" && pack?.installed == true && EnglishManifest.accepts(raw)
    }
    private func englishCandidates(_ raw: String, limit: Int, accepts: (VerseKey) -> Bool) throws -> [(VerseKey, Double)] {
        guard let pack else { throw LibraryError.invalidData("english pack") }
        // One native model at a time keeps memory use the same as before the English pack.
        semantic = nil
        let encoder: SemanticSearch
        if let english { encoder = english } else { encoder = try SemanticSearch(english: pack); english = encoder }
        let found = try SemanticIndex.nearest(file: pack.file("kjv.i8"), dimensions: pack.dimensions, vectors: [encoder.embedding(raw)],
                                              limit: limit, minimum: EnglishManifest.minimumCosine, accepts: accepts)
        let floor = (found.first?.1 ?? 0) - EnglishManifest.maximumGap
        return found.filter { $0.1 >= floor }
    }
    func releaseEnglish() { english = nil }

    private func scanVerses(_ version: TextVersion, visit: (Verse) -> Bool) throws {
        let file = try FileHandle(forReadingFrom: root.appendingPathComponent("bibles/\(version.id).tsv"))
        defer { try? file.close() }
        var remainder = Data()
        while true {
            try Task.checkCancellation()
            let bytes = try file.read(upToCount: 64 * 1024) ?? Data()
            remainder.append(bytes)
            let rows = remainder.split(separator: 10, omittingEmptySubsequences: false)
            for row in bytes.isEmpty ? rows[...] : rows.dropLast() {
                try Task.checkCancellation()
                let line = String(decoding: row, as: UTF8.self)
                if line.isEmpty || line.hasPrefix("#") { continue }
                let fields = line.split(separator: "\t", omittingEmptySubsequences: false)
                guard fields.count >= 5, let book = Int(fields[0]), let chapter = Int(fields[1]), let verse = Int(fields[2]) else {
                    throw LibraryError.invalidData(version.id)
                }
                if !visit(Verse(key: VerseKey(book, chapter, verse), text: String(fields[3]), normalized: String(fields[4]),
                                gloss: fields.count > 5 ? String(fields[5]) : "")) { return }
            }
            if bytes.isEmpty { return }
            remainder = rows.last.map { Data($0) } ?? Data()
        }
    }

    func verses(_ version: TextVersion) throws -> [Verse] {
        if let cached = cache[version.id] { return cached }
        var result: [Verse] = []
        try scanVerses(version) { result.append($0); return true }
        guard !result.isEmpty else { throw LibraryError.invalidData(version.id) }
        // Bound memory while keeping a few comparison versions resident.
        if cache.count >= 3 { cache.removeAll(keepingCapacity: true) }
        cache[version.id] = result
        return result
    }

    func chapter(_ version: TextVersion, book: Int, chapter: Int) throws -> [Verse] {
        if let cached = cache[version.id] { return cached.filter { $0.key.book == book && $0.key.chapter == chapter } }
        var result: [Verse] = []
        try scanVerses(version) { verse in
            if verse.key.book == book && verse.key.chapter == chapter { result.append(verse) }
            return true
        }
        return result
    }

    func versesAt(_ version: TextVersion, keys: Set<VerseKey>) throws -> [VerseKey: Verse] {
        guard !keys.isEmpty else { return [:] }
        var result: [VerseKey: Verse] = [:]
        try scanVerses(version) { verse in
            if keys.contains(verse.key) { result[verse.key] = verse }
            return result.count < keys.count
        }
        return result
    }

    private func canonicalKeys(_ version: TextVersion, _ key: VerseKey) throws -> [VerseKey] {
        if version.id == "vulgate" { return try latinMappings()[key] ?? [] }
        if version.id == "wenli", key == VerseKey(40, 6, 33) { return [key, VerseKey(40, 6, 34)] }
        if ["cuvs", "cuvt"].contains(version.id) {
            try loadBridges()
            let merged = bridges?.filter { $0.value == key.encoded }.keys.compactMap(VerseKey.init(encoded:)) ?? []
            return [key] + merged.sorted { $0.verse < $1.verse }
        }
        return [key]
    }

    private func displayKeys(_ version: TextVersion, _ key: VerseKey) throws -> [VerseKey] {
        if version.id == "vulgate" {
            if inverseLatinMap == nil {
                var reverse: [VerseKey: [VerseKey]] = [:]
                let mapping = try latinMappings()
                for latin in mapping.keys.sorted(by: { ($0.book, $0.chapter, $0.verse) < ($1.book, $1.chapter, $1.verse) }) {
                    for canonical in mapping[latin, default: []] { reverse[canonical, default: []].append(latin) }
                }
                inverseLatinMap = reverse
            }
            return inverseLatinMap?[key] ?? []
        }
        return [try resolvedKey(version, key: key)]
    }

    func canonicalPassage(_ version: TextVersion, keys: [VerseKey]) throws -> [Verse] {
        var seen = Set<VerseKey>()
        let display = try keys.flatMap { try displayKeys(version, $0) }.filter { seen.insert($0).inserted }
        let texts = try versesAt(version, keys: Set(display))
        return display.compactMap { texts[$0] }
    }

    func parallelVerses(_ source: TextVersion, target: TextVersion, keys: [VerseKey]) throws -> [VerseKey: [Verse]] {
        guard source != target, !source.isClassical, source.group == target.group else { return [:] }
        var alignment: [VerseKey: [VerseKey]] = [:]
        for key in keys {
            try Task.checkCancellation()
            var seen = Set<VerseKey>()
            alignment[key] = try canonicalKeys(source, key).flatMap { try displayKeys(target, $0) }.filter { seen.insert($0).inserted }
        }
        let texts = try versesAt(target, keys: Set(alignment.values.flatMap { $0 }))
        return alignment.mapValues { $0.compactMap { texts[$0] } }
    }

    private func expressionGroups(_ version: TextVersion) throws -> [Expression] {
        if expressions == nil {
            expressions = try JSONDecoder().decode([Expression].self, from: Data(contentsOf: root.appendingPathComponent("expressions.json")))
        }
        return (expressions ?? []).filter { $0.version == version.index || (version.group == "bible" && $0.version == "bible") }
    }

    private func queryVector(_ raw: String) throws -> [Float] {
        if let encodeQuery { return try encodeQuery(raw) }
        english = nil
        if let semantic { return try semantic.embedding(raw) }
        let created = try SemanticSearch(root: root)
        semantic = created
        return try created.embedding(raw)
    }

    /// The Chinese text that a translation's shared index was built from.
    private func canonicalVersion(_ version: TextVersion) -> TextVersion {
        switch version.group {
        case "bible": return TextVersion.find("cuvs")
        case "quran": return TextVersion.find("quran_zh")
        default: return version
        }
    }

    /// Canonical keys ranked by meaning plus bounded word evidence, as in Android's SemanticRepository.
    /// Rejected verses are filtered before the candidate limit, so they cannot crowd out accepted ones.
    private func ranked(_ version: TextVersion, raw: String, vector: [Float], accepts: (VerseKey) -> Bool) throws -> [(VerseKey, Double)] {
        let table: SemanticConcepts
        if let concepts { table = concepts } else {
            table = try SemanticConcepts(contents: String(contentsOf: root.appendingPathComponent("semantic/concepts.txt"), encoding: .utf8))
            concepts = table
        }
        let canonical = canonicalVersion(version)
        var phrases: [VerseKey: [String]] = [:]
        for group in try expressionGroups(canonical) {
            for key in group.keys.compactMap(VerseKey.init(encoded:)) { phrases[key, default: []] += group.phrases }
        }
        let stream = StreamedEvidence(raw, concepts: table, phrases: phrases)
        if let cached = cache[canonical.id] {
            for (index, verse) in cached.enumerated() {
                if index % 128 == 0 { try Task.checkCancellation() }
                stream.add(verse)
            }
        } else { try scanVerses(canonical) { stream.add($0); return true } }
        let evidence = stream.finish()
        let candidates = try SemanticIndex.nearest(root: root, index: version.index, vectors: [vector], limit: 120,
                                                   minimum: SemanticScore.minimumCosine, include: evidence.seeds, accepts: accepts)
        return SemanticScore.rank(candidates, evidence: evidence)
    }

    private func nearest(_ version: TextVersion, vectors: [[Float]], excluded: Set<VerseKey> = []) throws -> [SearchHit] {
        if version.id == "vulgate" { _ = try displayKeys(version, VerseKey(1, 1, 1)) }
        let reverse = version.id == "vulgate" ? inverseLatinMap : nil
        let candidates = try SemanticIndex.nearest(root: root, index: version.index, vectors: vectors, excluded: excluded) {
            reverse == nil || reverse?[$0] != nil
        }
        return try semanticHits(version, candidates: candidates)
    }

    private func semanticHits(_ version: TextVersion, candidates: [(VerseKey, Double)]) throws -> [SearchHit] {
        let alignments = try candidates.map { try displayKeys(version, $0.0) }
        let texts = try versesAt(version, keys: Set(alignments.flatMap { $0 }))
        var seen = Set<VerseKey>()
        var hits: [SearchHit] = []
        for (candidate, keys) in zip(candidates, alignments) {
            for key in keys {
                guard let verse = texts[key], seen.insert(key).inserted else { continue }
                hits.append(SearchHit(verse: verse, modes: [.semantic], score: candidate.1))
            }
        }
        return Array(hits.prefix(5))
    }

    private func strongGroups(_ groups: [SearchGroup], cutoff: Double) -> [SearchGroup] {
        groups.map { SearchGroup(version: $0.version, hits: $0.hits.filter { $0.score >= cutoff }) }
    }

    func related(_ version: TextVersion, key: VerseKey, across: Bool, versions: [TextVersion]) throws -> [SearchGroup]? {
        let source = Set(try canonicalKeys(version, key))
        guard !source.isEmpty else { return nil }
        let vectors = try SemanticIndex.vectors(root: root, index: version.index, keys: source)
        guard !vectors.isEmpty else { return nil }
        let targets = across ? versions.filter { $0.index != version.index } : [version]
        let groups = try targets.map { target -> SearchGroup in
            try Task.checkCancellation()
            let hits = try nearest(target, vectors: vectors, excluded: across ? [] : source)
            return SearchGroup(version: target, hits: hits.filter { $0.verse.key != key })
        }
        let best = groups.flatMap(\.hits).map(\.score).max() ?? 1
        return strongGroups(groups, cutoff: max(SemanticIndex.minimum, best - SemanticIndex.scoreGap)).filter { !$0.hits.isEmpty }
    }

    func searchAll(_ raw: String, versions: [TextVersion], modes: Set<SearchMode>) throws -> SearchResult {
        try Task.checkCancellation()
        guard !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, raw.count <= 200 else {
            return SearchResult(hits: [], semanticUnavailable: false)
        }
        for version in versions {
            try Task.checkCancellation()
            let parser = version.id == "vulgate" ? TextVersion.find("cuvs") : version
            let canonical = try ReferenceParser.parse(raw, version: parser, root: root, requiresTitle: true)
            let reference = try canonical ?? (version != parser ? ReferenceParser.parse(raw, version: version, root: root, requiresTitle: true) : nil)
            guard let reference else { continue }
            let source = canonical == nil ? version : parser
            let keys: [VerseKey]
            if let start = reference.start, let end = reference.end, start <= end && end <= 999 {
                let boundaries = try Set([start, end].map {
                    try resolvedKey(source, key: VerseKey(reference.book, reference.chapter, $0))
                })
                let located = try versesAt(source, keys: boundaries)
                keys = located.count == boundaries.count ? (start...end).map { VerseKey(reference.book, reference.chapter, $0) } : []
            } else if reference.start == nil && reference.chapter > 0 {
                keys = try chapter(source, book: reference.book, chapter: reference.chapter).map(\.key)
            } else { keys = [] }
            let verses: [Verse]
            if source.id == "vulgate" {
                let found = try versesAt(source, keys: Set(keys))
                verses = keys.compactMap { found[$0] }
            } else { verses = try canonicalPassage(version, keys: keys) }
            let hits = verses.map { SearchHit(verse: $0, modes: [], score: 1) }
            return SearchResult(hits: hits, semanticUnavailable: false,
                                groups: hits.isEmpty ? [] : [SearchGroup(version: version, hits: hits)])
        }
        let wantsSemantic = modes.contains(.semantic)
        var vector: [Float]?
        var unavailable = false
        var englishGroup: SearchGroup?
        // The Chinese model cannot judge an English question, so the other texts are searched by their words only.
        let englishVersion = wantsSemantic ? versions.first { usesEnglish(raw, $0) } : nil
        if let englishVersion {
            do {
                let candidates = try englishCandidates(raw, limit: 5) { _ in true }
                englishGroup = SearchGroup(version: englishVersion, hits: try semanticHits(englishVersion, candidates: candidates))
            } catch is CancellationError { throw CancellationError() }
            catch { unavailable = true }
        } else if wantsSemantic {
            do {
                vector = try queryVector(raw)
                try Task.checkCancellation()
            } catch is CancellationError { throw CancellationError() }
            catch { unavailable = true }
        }
        var semanticGroups: [SearchGroup] = []
        if let vector {
            for version in versions {
                do {
                    if version.id == "vulgate" { _ = try displayKeys(version, VerseKey(1, 1, 1)) }
                    let reverse = version.id == "vulgate" ? inverseLatinMap : nil
                    let candidates = try ranked(version, raw: raw, vector: vector) { reverse == nil || reverse?[$0] != nil }
                    semanticGroups.append(SearchGroup(version: version, hits: try semanticHits(version, candidates: Array(candidates.prefix(5)))))
                }
                catch is CancellationError { throw CancellationError() }
                catch { unavailable = true }
            }
        }
        let cutoff = SemanticScore.cutoff(best: semanticGroups.flatMap(\.hits).map(\.score).max() ?? 1)
        var meaning = Dictionary(uniqueKeysWithValues: strongGroups(semanticGroups, cutoff: cutoff).map { ($0.id, $0.hits) })
        if let englishGroup { for version in versions { meaning[version.id] = version == englishGroup.version ? englishGroup.hits : [] } }
        var groups: [SearchGroup] = []
        for version in versions {
            try Task.checkCancellation()
            var selected = modes.subtracting([.semantic])
            if selected.isEmpty && wantsSemantic && meaning[version.id] == nil { selected = [.expression] }
            let lexical = selected.isEmpty ? [] : try streamedTextSearch(raw, version: version, modes: selected)
            var combined: [SearchHit] = meaning[version.id] ?? []
            for hit in lexical {
                if let index = combined.firstIndex(where: { $0.id == hit.id }) {
                    let old = combined[index]
                    combined[index] = SearchHit(verse: old.verse, modes: old.modes.union(hit.modes), score: old.score)
                } else { combined.append(hit) }
            }
            if !combined.isEmpty { groups.append(SearchGroup(version: version, hits: Array(combined.prefix(5)))) }
        }
        return SearchResult(hits: groups.flatMap(\.hits), semanticUnavailable: unavailable, groups: groups)
    }

    private func streamedTextSearch(_ raw: String, version: TextVersion, modes: Set<SearchMode>) throws -> [SearchHit] {
        let query = TextTools.normalize(raw, arabic: version.isRTL, latin: version.id == "vulgate")
        guard !query.isEmpty else { return [] }
        let queryTokens = TextTools.tokens(query)
        var expanded = Set<VerseKey>()
        if modes.contains(.expression) {
            for group in try expressionGroups(version) {
                if group.phrases.contains(where: { phrase in
                    let normalized = TextTools.normalize(phrase)
                    return query.count >= 2 && (query.contains(normalized) || normalized.contains(query))
                }) {
                    for key in group.keys.compactMap(VerseKey.init(encoded:)) {
                        expanded.formUnion(try displayKeys(version, key))
                    }
                }
            }
        }
        var hits: [SearchHit] = []
        try scanVerses(version) { verse in
            let exact = verse.normalized.contains(query)
            var matched = Set<SearchMode>()
            var score = 0.0
            if exact && modes.contains(.keyword) { matched.insert(.keyword); score += 2 }
            if modes.contains(.expression) {
                let candidate = TextTools.tokens(verse.normalized + TextTools.normalize(verse.gloss))
                let overlap = Double(queryTokens.intersection(candidate).count) / Double(max(1, queryTokens.count))
                if exact || expanded.contains(verse.key) || (queryTokens.count >= 2 && overlap >= 0.55) {
                    matched.insert(.expression); score += exact || expanded.contains(verse.key) ? 2 : overlap * 0.4
                }
            }
            if !matched.isEmpty {
                hits.append(SearchHit(verse: verse, modes: matched, score: score))
                hits.sort { $0.score == $1.score ? $0.id < $1.id : $0.score > $1.score }
                if hits.count > 5 { hits.removeLast() }
            }
            return true
        }
        return hits
    }

    func search(_ raw: String, version: TextVersion, modes: Set<SearchMode>, testament: Int) throws -> SearchResult {
        try Task.checkCancellation()
        let all = try verses(version)
        let corpus = all.filter { verse in
            guard version.group == "bible", testament != 0 else { return true }
            return testament == 1 ? verse.key.book < (version.id == "vulgate" ? 147 : 40) : verse.key.book >= (version.id == "vulgate" ? 147 : 40)
        }
        if let ref = try ReferenceParser.parse(raw, version: version, root: root) {
            let matches = corpus.filter { $0.key.book == ref.book && $0.key.chapter == ref.chapter && (ref.start == nil || ($0.key.verse >= ref.start! && $0.key.verse <= (ref.end ?? ref.start!))) }
            if !matches.isEmpty || ref.start == nil { return SearchResult(hits: matches.map { .init(verse: $0, modes: [], score: 1) }, semanticUnavailable: false) }
            if let start = ref.start, start == ref.end, let verse = try resolved(version, key: VerseKey(ref.book, ref.chapter, start)) {
                return SearchResult(hits: [.init(verse: verse, modes: [], score: 1)], semanticUnavailable: false)
            }
            return SearchResult(hits: [], semanticUnavailable: false)
        }
        let query = TextTools.normalize(raw, arabic: version.isRTL, latin: version.id == "vulgate")
        guard !query.isEmpty, raw.count <= 200 else { return SearchResult(hits: [], semanticUnavailable: false) }
        let byKey = Dictionary(uniqueKeysWithValues: corpus.map { ($0.key, $0) })
        var keywords: [VerseKey] = []
        var expressionScores: [VerseKey: Double] = [:]
        var strongExpressions = Set<VerseKey>()
        var exactExpressions = Set<VerseKey>()
        if modes.contains(.keyword) || modes.contains(.expression) {
            let queryTokens = TextTools.tokens(query)
            for (i, verse) in corpus.enumerated() {
                if i % 128 == 0 { try Task.checkCancellation() }
                let exact = verse.normalized.contains(query)
                if modes.contains(.keyword), exact { keywords.append(verse.key) }
                if modes.contains(.expression) {
                    let candidate = TextTools.tokens(verse.normalized + TextTools.normalize(verse.gloss))
                    let overlap = Double(queryTokens.intersection(candidate).count) / Double(max(1, queryTokens.count))
                    if exact { expressionScores[verse.key] = 2; strongExpressions.insert(verse.key) }
                    else if queryTokens.count >= 2 && overlap >= 0.55 { expressionScores[verse.key] = overlap * 0.4 }
                }
            }
            if modes.contains(.expression) {
                for group in try expressionGroups(version) {
                    let phrases = group.phrases.map { TextTools.normalize($0) }
                    guard query.count >= 2, phrases.contains(where: { query.contains($0) || $0.contains(query) }) else { continue }
                    for key in try group.keys.compactMap(VerseKey.init(encoded:)).flatMap({ try displayKeys(version, $0) }) where byKey[key] != nil {
                        expressionScores[key, default: 0] += 2
                        strongExpressions.insert(key)
                        if phrases.contains(query) { exactExpressions.insert(key) }
                    }
                }
            }
        }
        var unavailable = false
        var meaning: [(key: VerseKey, score: Double)]?
        if modes.contains(.semantic) {
            do {
                var display: [VerseKey: [VerseKey]] = [:]
                func accepts(_ key: VerseKey) -> Bool {
                    if display[key] == nil { display[key] = ((try? displayKeys(version, key)) ?? []).filter { byKey[$0] != nil } }
                    return display[key]?.isEmpty == false
                }
                let candidates: [(VerseKey, Double)]
                if usesEnglish(raw, version) { candidates = try englishCandidates(raw, limit: 60, accepts: accepts) }
                else {
                    let vector = try queryVector(raw)
                    try Task.checkCancellation()
                    candidates = try ranked(version, raw: raw, vector: vector, accepts: accepts)
                }
                var seen = Set<VerseKey>()
                meaning = candidates.flatMap { candidate in
                    (display[candidate.0] ?? []).filter { seen.insert($0).inserted }.map { (key: $0, score: candidate.1) }
                }
            } catch is CancellationError { throw CancellationError() }
            catch { unavailable = true }
        }
        try Task.checkCancellation()
        // The same fusion as Android's HybridSearch: weak word overlap cannot bring back a verse that
        // the available semantic ranking rejected, and exact text or exact expressions stay on top.
        var accepted: Set<VerseKey>?
        if let meaning { accepted = Set(meaning.map { $0.key }) }
        var kept: [(key: VerseKey, score: Double)] = []
        for (key, score) in expressionScores {
            if let accepted, !accepted.contains(key), !strongExpressions.contains(key) { continue }
            kept.append((key: key, score: score))
        }
        kept.sort { SemanticScore.precedes($0.score, $0.key, $1.score, $1.key) }
        let expressions: [VerseKey] = kept.map { $0.key }
        var matches: [VerseKey: Set<SearchMode>] = [:]
        var fusion: [VerseKey: Double] = [:]
        func add(_ keys: [VerseKey], mode: SearchMode, weight: Double) {
            for (rank, key) in keys.enumerated() {
                matches[key, default: []].insert(mode)
                fusion[key, default: 0] += weight / Double(41 + rank)
            }
        }
        add(keywords, mode: .keyword, weight: 1.1)
        add(expressions, mode: .expression, weight: 1)
        if let meaning { add(meaning.map(\.key), mode: .semantic, weight: 1.2) }
        let semanticScores = Dictionary(uniqueKeysWithValues: (meaning ?? []).map { ($0.key, $0.score) })
        var ranking: [(key: VerseKey, priority: Int, score: Double)] = []
        for (key, found) in matches {
            var priority = 0
            if found.contains(.keyword) { priority = 2 } else if exactExpressions.contains(key) { priority = 1 }
            let fused: Double = fusion[key] ?? 0
            var score = fused
            if meaning != nil {
                let base: Double = semanticScores[key] ?? 0
                score = base + 0.02 * fused
            }
            ranking.append((key: key, priority: priority, score: score))
        }
        ranking.sort { left, right in
            if left.priority != right.priority { return left.priority > right.priority }
            return SemanticScore.precedes(left.score, left.key, right.score, right.key)
        }
        let hits = ranking.prefix(80).compactMap { item in
            byKey[item.key].map { SearchHit(verse: $0, modes: matches[item.key] ?? [], score: item.score) }
        }
        return SearchResult(hits: hits, semanticUnavailable: unavailable)
    }

    private func latinMappings() throws -> [VerseKey: [VerseKey]] {
        if let latinMap { return latinMap }
        let contents = try String(contentsOf: root.appendingPathComponent("latin/mapping.tsv"), encoding: .utf8)
        var result: [VerseKey: [VerseKey]] = [:]
        for row in contents.split(whereSeparator: \.isNewline) where !row.hasPrefix("#") {
            let fields = row.split(separator: "\t")
            if fields.count == 2, let key = VerseKey(encoded: String(fields[0])) { result[key] = fields[1].split(separator: "|").compactMap { VerseKey(encoded: String($0)) } }
        }
        latinMap = result
        return result
    }

    private func loadBridges() throws {
        if bridges == nil { bridges = try JSONDecoder().decode([String: String].self, from: Data(contentsOf: root.appendingPathComponent("bridges.json"))) }
    }

    private func resolvedKey(_ version: TextVersion, key: VerseKey) throws -> VerseKey {
        guard version.group == "bible" else { return key }
        try loadBridges()
        var actual = key
        if ["cuvs", "cuvt"].contains(version.id), let mapped = bridges?[key.encoded], let bridge = VerseKey(encoded: mapped) { actual = bridge }
        if version.id == "wenli", key == VerseKey(40, 6, 34) { actual = VerseKey(40, 6, 33) }
        return actual
    }

    func resolved(_ version: TextVersion, key: VerseKey) throws -> Verse? {
        let actual = try resolvedKey(version, key: key)
        return try versesAt(version, keys: [actual])[actual]
    }

    func comparisons(_ version: TextVersion, key: VerseKey) throws -> [Comparison] {
        guard !version.isClassical else { return [] }
        let mapping = try latinMappings()
        let canonical = version.id == "vulgate" ? mapping[key]?.first : key
        return try TextVersion.all.filter { $0.group == version.group }.map { peer in
            let requested: VerseKey?
            if peer.id == "vulgate" { requested = version.id == "vulgate" ? key : mapping.keys.sorted { $0.encoded < $1.encoded }.first { mapping[$0]!.contains(key) } }
            else { requested = canonical }
            return Comparison(version: peer, verse: try requested.flatMap { try resolved(peer, key: $0) })
        }
    }
}

struct Comparison: Identifiable, Sendable { let version: TextVersion; let verse: Verse?; var id: String { version.id } }
private struct Expression: Codable { let version: String; let phrases: [String]; let keys: [String] }

enum TextTools {
    static func simplified(_ text: String) -> String { text.precomposedStringWithCompatibilityMapping.applyingTransform(StringTransform("Traditional-Simplified"), reverse: false) ?? text }
    static func normalize(_ text: String, arabic: Bool = false, latin: Bool = false) -> String {
        var value = simplified(text).lowercased()
        if arabic || latin { value = value.folding(options: [.diacriticInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX")) }
        if latin { value = value.replacingOccurrences(of: "æ", with: "ae").replacingOccurrences(of: "œ", with: "oe") }
        if arabic { for c in ["ٱ", "أ", "إ", "آ"] { value = value.replacingOccurrences(of: c, with: "ا") }; value = value.replacingOccurrences(of: "ى", with: "ي") }
        return String(value.unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) && (!arabic || !["ـ", "ۥ", "ۦ"].contains(String($0))) })
    }
    static func tokens(_ text: String) -> Set<String> {
        let chars = Array(text)
        guard chars.count > 1 else { return Set(chars.map(String.init)) }
        return Set((0..<chars.count - 1).map { String(chars[$0...$0+1]) })
    }
}
