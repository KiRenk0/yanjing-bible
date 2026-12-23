import Foundation
import Accelerate
import CryptoKit
import OnnxRuntimeBindings

/// Uses the same pinned BGE models, WordPiece vocabularies and quantized corpus indexes as Android.
final class SemanticSearch {
    private let dimensions: Int
    private let prefix: String
    private let uncased: Bool
    private let env: ORTEnv
    private let session: ORTSession
    private let tokenizer: WordPieceTokenizer
    convenience init(root: URL) throws {
        try self.init(model: root.appendingPathComponent("semantic/bge-small-zh-int8.onnx"), vocabulary: root.appendingPathComponent("semantic/vocab.txt"),
                      sha256: "15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc", dimensions: 512,
                      prefix: "为这个句子生成表示以用于检索相关文章：", uncased: false)
    }
    convenience init(english pack: EnglishManifest) throws {
        guard let part = pack.files.first(where: { $0.name == "model.onnx" }) else { throw LibraryError.invalidData("english model") }
        try self.init(model: pack.file("model.onnx"), vocabulary: pack.file("vocab.txt"), sha256: part.sha256,
                      dimensions: pack.dimensions, prefix: pack.queryPrefix, uncased: true)
    }
    private init(model: URL, vocabulary: URL, sha256: String, dimensions: Int, prefix: String, uncased: Bool) throws {
        self.dimensions = dimensions
        self.prefix = prefix
        self.uncased = uncased
        let bytes = try Data(contentsOf: model, options: .mappedIfSafe)
        guard SHA256.hash(data: bytes).map({ String(format: "%02x", $0) }).joined() == sha256 else { throw LibraryError.invalidData("model") }
        env = try ORTEnv(loggingLevel: .error)
        let options = try ORTSessionOptions()
        try options.setIntraOpNumThreads(2)
        session = try ORTSession(env: env, modelPath: model.path, sessionOptions: options)
        tokenizer = try WordPieceTokenizer(vocabulary: String(contentsOf: vocabulary, encoding: .utf8).components(separatedBy: "\n"), uncased: uncased)
    }
    func embedding(_ text: String) throws -> [Float] {
        let ids = tokenizer.encode(prefix + (uncased ? text.trimmingCharacters(in: .whitespacesAndNewlines) : TextTools.simplified(text)))
        func tensor(_ values: [Int64]) throws -> ORTValue {
            let bytes = values.withUnsafeBytes { NSMutableData(bytes: $0.baseAddress!, length: $0.count) }
            return try ORTValue(tensorData: bytes, elementType: .int64, shape: [1, NSNumber(value: ids.count)])
        }
        let names = try session.outputNames()
        guard let outputName = names.first else { throw LibraryError.invalidData("model output") }
        let output = try session.run(withInputs: ["input_ids": tensor(ids), "attention_mask": tensor(Array(repeating: 1, count: ids.count)), "token_type_ids": tensor(Array(repeating: 0, count: ids.count))], outputNames: Set([outputName]), runOptions: nil)
        guard let value = output[outputName] else { throw LibraryError.invalidData("embedding") }
        let raw = try value.tensorData() as Data
        guard raw.count >= dimensions * MemoryLayout<Float>.size else { throw LibraryError.invalidData("embedding size") }
        var vector = raw.prefix(dimensions * 4).withUnsafeBytes { Array($0.bindMemory(to: Float.self)) }
        let norm = sqrt(vector.reduce(Float(0)) { $0 + $1 * $1 })
        guard norm.isFinite, norm > 0, vector.allSatisfy(\.isFinite) else { throw LibraryError.invalidData("embedding norm") }
        for i in vector.indices { vector[i] /= norm }
        return vector
    }
}

enum SemanticIndex {
    static let minimum = Double(Float(0.53))
    static let scoreGap = Double(Float(0.10))

    // All dequantized unit blocks are kept in source file order. Scoring uses
    // the maximum cosine across every source and candidate block for a verse.
    static func vectors(root: URL, index: String, keys: Set<VerseKey>) throws -> [[Float]] {
        var result: [[Float]] = []
        try scan(file: root.appendingPathComponent("semantic/\(index).i8"), dimensions: 512) { key, inverse, bytes in
            guard keys.contains(key) else { return }
            var floats = [Float](repeating: 0, count: 512)
            vDSP_vflt8(bytes, 1, &floats, 1, 512)
            result.append(floats.map { $0 * inverse })
        }
        return result
    }

    static func nearest(root: URL, index: String, vectors: [[Float]], excluded: Set<VerseKey> = [],
                        limit: Int = 5, minimum: Double = SemanticIndex.minimum, include: Set<VerseKey> = [], accepts: (VerseKey) -> Bool = { _ in true }) throws -> [(VerseKey, Double)] {
        try nearest(file: root.appendingPathComponent("semantic/\(index).i8"), dimensions: 512, vectors: vectors, excluded: excluded,
                    limit: limit, minimum: minimum, include: include, accepts: accepts)
    }

    static func nearest(file: URL, dimensions: Int, vectors: [[Float]], excluded: Set<VerseKey> = [], limit: Int, minimum: Double,
                        include: Set<VerseKey> = [], accepts: (VerseKey) -> Bool) throws -> [(VerseKey, Double)] {
        guard !vectors.isEmpty, vectors.allSatisfy({ $0.count == dimensions && $0.allSatisfy(\.isFinite) }) else {
            throw LibraryError.invalidData("query vector")
        }
        var best: [VerseKey: Double] = [:]
        var recalled: [VerseKey: Double] = [:]
        var floats = [Float](repeating: 0, count: dimensions)
        try scan(file: file, dimensions: dimensions) { key, inverse, bytes in
            guard !excluded.contains(key), accepts(key) else { return }
            vDSP_vflt8(bytes, 1, &floats, 1, vDSP_Length(dimensions))
            for query in vectors {
                var dot: Float = 0
                vDSP_dotpr(floats, 1, query, 1, &dot, vDSP_Length(dimensions))
                let score = Double(min(1, max(-1, dot * inverse)))
                if score >= minimum && score > best[key, default: -.infinity] { best[key] = score }
                if include.contains(key) && score > recalled[key, default: -.infinity] { recalled[key] = score }
            }
        }
        let nearest = best.sorted { left, right in
            if left.value != right.value { return left.value > right.value }
            return (left.key.book, left.key.chapter, left.key.verse) < (right.key.book, right.key.chapter, right.key.verse)
        }.prefix(limit).map { ($0.key, $0.value) }
        let found = Set(nearest.map { $0.0 })
        return nearest + recalled.filter { !found.contains($0.key) }.map { ($0.key, $0.value) }
    }

    private static func scan(file: URL, dimensions expected: Int, visit: (VerseKey, Float, UnsafePointer<Int8>) -> Void) throws {
        let data = try Data(contentsOf: file, options: .alwaysMapped)
        guard data.count >= 20, String(data: data.prefix(8), encoding: .ascii) == "YJSEM001" else { throw LibraryError.invalidData("index header") }
        try data.withUnsafeBytes { buffer in
            let count = Int(UInt32(littleEndian: buffer.loadUnaligned(fromByteOffset: 8, as: UInt32.self)))
            let dimensions = UInt32(littleEndian: buffer.loadUnaligned(fromByteOffset: 12, as: UInt32.self))
            let tokens = UInt32(littleEndian: buffer.loadUnaligned(fromByteOffset: 16, as: UInt32.self))
            let stride = expected + 8
            guard count > 0, count <= 60000, dimensions == UInt32(expected), tokens == 256, data.count == 20 + count * stride else { throw LibraryError.invalidData("index dimensions") }
            for row in 0..<count {
                if row % 128 == 0 { try Task.checkCancellation() }
                let offset = 20 + row * stride
                let encoded = Int(UInt32(littleEndian: buffer.loadUnaligned(fromByteOffset: offset, as: UInt32.self)))
                let inverse = Float(bitPattern: UInt32(littleEndian: buffer.loadUnaligned(fromByteOffset: offset + 4, as: UInt32.self)))
                guard inverse.isFinite, inverse > 0 else { throw LibraryError.invalidData("index norm") }
                let bytes = buffer.baseAddress!.advanced(by: offset + 8).assumingMemoryBound(to: Int8.self)
                let key = VerseKey(encoded / 1_000_000, (encoded / 1000) % 1000, encoded % 1000)
                visit(key, inverse, bytes)
            }
            try Task.checkCancellation()
        }
    }
}

struct WordPieceTokenizer {
    private let vocab: [String: Int64]
    private let uncased: Bool
    /// The Chinese model is case-sensitive and keeps accents; the English one is uncased.
    init(vocabulary: [String], uncased: Bool = false) throws {
        self.uncased = uncased
        var result: [String: Int64] = [:]
        for (index, token) in vocabulary.enumerated() where !token.isEmpty { result[token] = Int64(index) }
        guard ["[UNK]", "[CLS]", "[SEP]"].allSatisfy({ result[$0] != nil }) else { throw LibraryError.invalidData("vocabulary") }
        vocab = result
    }
    func encode(_ text: String) -> [Int64] {
        var output = [vocab["[CLS]"]!]
        var word = ""
        func flush() {
            guard !word.isEmpty else { return }
            output += pieces(word).prefix(max(0, 255 - output.count)); word = ""
        }
        let special = try! NSRegularExpression(pattern: "\\[PAD\\]|\\[UNK\\]|\\[CLS\\]|\\[SEP\\]|\\[MASK\\]")
        let matches = special.matches(in: text, range: NSRange(text.startIndex..., in: text))
        var from = text.startIndex
        func append(_ raw: Substring) {
            let part = uncased ? String(String.UnicodeScalarView(raw.decomposedStringWithCanonicalMapping.unicodeScalars
                .filter { $0.properties.generalCategory != .nonspacingMark })).lowercased() : String(raw)
            for scalar in part.unicodeScalars {
                guard output.count < 255 else { break }
                let cp = scalar.value
                if cp == 0 || cp == 0xfffd || ((CharacterSet.controlCharacters.contains(scalar) || scalar.properties.generalCategory == .format) && ![9, 10, 13].contains(cp)) { continue }
                if CharacterSet.whitespacesAndNewlines.contains(scalar) { flush() }
                else if Self.isChinese(cp) || CharacterSet.punctuationCharacters.contains(scalar) || (33...47).contains(cp) || (58...64).contains(cp) || (91...96).contains(cp) || (123...126).contains(cp) {
                    flush(); if output.count < 255 { output.append(vocab[String(scalar)] ?? vocab["[UNK]"]!) }
                } else { word.unicodeScalars.append(scalar) }
            }
            flush()
        }
        for match in matches {
            guard let range = Range(match.range, in: text) else { continue }
            append(text[from..<range.lowerBound]); if output.count < 255 { output.append(vocab[String(text[range])]!) }; from = range.upperBound
        }
        append(text[from...]); output.append(vocab["[SEP]"]!)
        return output
    }
    private func pieces(_ word: String) -> [Int64] {
        let scalars = Array(word.unicodeScalars)
        guard scalars.count <= 100 else { return [vocab["[UNK]"]!] }
        var result: [Int64] = [], start = 0
        while start < scalars.count {
            var end = scalars.count, found: Int64?
            while end > start {
                let piece = (start > 0 ? "##" : "") + String(String.UnicodeScalarView(scalars[start..<end]))
                if let id = vocab[piece] { found = id; break }; end -= 1
            }
            guard let id = found else { return [vocab["[UNK]"]!] }
            result.append(id); start = end
        }
        return result
    }
    private static func isChinese(_ cp: UInt32) -> Bool {
        let ranges: [ClosedRange<UInt32>] = [0x4e00...0x9fff, 0x3400...0x4dbf, 0x20000...0x2a6df, 0x2a700...0x2b73f, 0x2b740...0x2b81f, 0x2b820...0x2ceaf, 0xf900...0xfaff, 0x2f800...0x2fa1f]
        return ranges.contains { $0.contains(cp) }
    }
}
