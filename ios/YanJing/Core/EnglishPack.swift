import Combine
import CryptoKit
import Foundation

/// The optional English search pack: one file whose size and SHA-256 are fixed in the app. It is fetched only
/// when the reader asks for it, and searching with it afterwards is offline like everything else.
struct EnglishManifest: Decodable, Sendable {
    struct Part: Decodable, Sendable {
        let name: String
        let offset: Int
        let bytes: Int
        let sha256: String
    }
    let bytes: Int
    let sha256: String
    let url: URL
    let dimensions: Int
    let queryPrefix: String
    let files: [Part]

    /// Lowest similarity worth showing; the same values as Android's EnglishPack.
    static let minimumCosine = Double(Float(0.62))
    static let maximumGap = Double(Float(0.10))

    static func load(root: URL) throws -> EnglishManifest {
        try JSONDecoder().decode(EnglishManifest.self, from: Data(contentsOf: root.appendingPathComponent("semantic/english-pack.json")))
    }

    var base: URL { URL.applicationSupportDirectory.appendingPathComponent("english") }
    var directory: URL { base.appendingPathComponent(String(sha256.prefix(16))) }
    func file(_ name: String) -> URL { directory.appendingPathComponent(name) }
    /// Every part was verified before the directory was put in place, so sizes are enough here.
    var installed: Bool {
        files.allSatisfy { part in
            (try? FileManager.default.attributesOfItem(atPath: file(part.name).path)[.size] as? Int) == part.bytes
        }
    }

    /// English letters without Chinese, Arabic or other scripts.
    static func accepts(_ query: String) -> Bool {
        let letters = query.unicodeScalars.filter(\.properties.isAlphabetic)
        let latin = letters.filter { $0.isASCII || (0xC0...0x24F).contains($0.value) }
        return letters.count == latin.count && letters.filter(\.isASCII).count >= 3
    }

    static func digest(_ url: URL) throws -> String {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var hash = SHA256()
        while let chunk = try file.read(upToCount: 1 << 20), !chunk.isEmpty {
            try Task.checkCancellation()
            hash.update(data: chunk)
        }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }

    /// Verifies the download, splits it and puts the finished directory in place in one step.
    func unpack(_ download: URL) throws {
        guard try Self.digest(download) == sha256 else { throw LibraryError.invalidData("english pack") }
        let manager = FileManager.default
        let temporary = base.appendingPathComponent("unpacking")
        try? manager.removeItem(at: temporary)
        try manager.createDirectory(at: temporary, withIntermediateDirectories: true)
        defer { try? manager.removeItem(at: temporary) }
        let input = try FileHandle(forReadingFrom: download)
        defer { try? input.close() }
        for part in files {
            let target = temporary.appendingPathComponent(part.name)
            guard manager.createFile(atPath: target.path, contents: nil) else { throw LibraryError.invalidData("english pack") }
            let output = try FileHandle(forWritingTo: target)
            try input.seek(toOffset: UInt64(part.offset))
            var left = part.bytes
            while left > 0 {
                try Task.checkCancellation()
                guard let chunk = try input.read(upToCount: min(left, 1 << 20)), !chunk.isEmpty else { throw LibraryError.invalidData("english pack") }
                try output.write(contentsOf: chunk)
                left -= chunk.count
            }
            try output.close()
            guard try Self.digest(target) == part.sha256 else { throw LibraryError.invalidData("english pack") }
        }
        try? manager.removeItem(at: directory)
        try manager.moveItem(at: temporary, to: directory)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var folder = base
        try? folder.setResourceValues(values)
    }
}

@MainActor final class EnglishPack: ObservableObject {
    @Published private(set) var installed = false
    @Published private(set) var progress: Int?
    @Published private(set) var messageKey: String?
    let manifest: EnglishManifest?
    private var work: Task<Void, Never>?
    private var resume: Data?

    init(root: URL) {
        manifest = try? EnglishManifest.load(root: root)
        installed = manifest?.installed ?? false
    }

    func install(completion: @escaping @MainActor () -> Void) {
        guard let manifest, work == nil, !installed else { return }
        progress = 0
        messageKey = nil
        work = Task {
            defer { work = nil; progress = nil }
            do {
                let free = try URL.applicationSupportDirectory.deletingLastPathComponent()
                    .resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? .max
                guard free > Int64(2 * manifest.bytes) else { messageKey = "english.no.space"; return }
                let download = try await fetch(manifest)
                defer { try? FileManager.default.removeItem(at: download) }
                try await Task.detached(priority: .userInitiated) { try manifest.unpack(download) }.value
                resume = nil
                installed = manifest.installed
                completion()
            } catch {
                if !Task.isCancelled { messageKey = "english.download.failed" }
            }
        }
    }
    func cancel() { work?.cancel() }
    func remove() {
        guard let manifest else { return }
        try? FileManager.default.removeItem(at: manifest.base)
        installed = manifest.installed
    }

    /// Cancelling keeps the resume data for the rest of this session.
    private func fetch(_ manifest: EnglishManifest) async throws -> URL {
        let observer = DownloadObserver { [weak self] value in Task { @MainActor in if let current = self?.progress, value > current { self?.progress = value } } }
        do {
            let result: (URL, URLResponse)
            if let data = resume { result = try await URLSession.shared.download(resumeFrom: data, delegate: observer) }
            else { result = try await URLSession.shared.download(from: manifest.url, delegate: observer) }
            guard (result.1 as? HTTPURLResponse).map({ (200...299).contains($0.statusCode) }) == true else { throw LibraryError.invalidData("english download") }
            // The system may delete its temporary file once this call returns, so move it aside first.
            let kept = FileManager.default.temporaryDirectory.appendingPathComponent("english-\(UUID().uuidString)")
            try FileManager.default.moveItem(at: result.0, to: kept)
            return kept
        } catch {
            resume = (error as? URLError)?.downloadTaskResumeData
            throw error
        }
    }
}

/// Asynchronous downloads report progress through the task itself rather than the download delegate.
private final class DownloadObserver: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let report: @Sendable (Int) -> Void
    private var observation: NSKeyValueObservation?
    init(_ report: @escaping @Sendable (Int) -> Void) { self.report = report }
    func urlSession(_ session: URLSession, didCreateTask task: URLSessionTask) {
        let report = report
        observation = task.progress.observe(\.fractionCompleted) { progress, _ in
            report(Int((min(1, max(0, progress.fractionCompleted)) * 100).rounded(.down)))
        }
    }
}
