import AVFoundation
import Combine

struct SpeechItem: Sendable {
    let id: String
    let text: String
}

/// Reads passages with the system's own voices, one utterance per verse.
@MainActor final class SpeechReader: NSObject, ObservableObject {
    @Published private(set) var active = false
    @Published private(set) var current: String?
    @Published var messageKey: String?
    private let synthesizer = AVSpeechSynthesizer()
    private var items: [ObjectIdentifier: String] = [:]
    private var utterances: [AVSpeechUtterance] = []

    override init() {
        super.init()
        synthesizer.delegate = self
    }

    func speak(_ passages: [SpeechItem], language: String) {
        stop()
        let spoken = passages.filter { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        guard !spoken.isEmpty else { return }
        guard let voice = AVSpeechSynthesisVoice(language: language) else { messageKey = "speech.language.unavailable"; return }
        do {
            try AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
            try AVAudioSession.sharedInstance().setActive(true)
        } catch { messageKey = "speech.unavailable"; return }
        messageKey = nil
        active = true
        for passage in spoken {
            let utterance = AVSpeechUtterance(string: passage.text)
            utterance.voice = voice
            utterance.postUtteranceDelay = 0.25
            items[ObjectIdentifier(utterance)] = passage.id
            // Keep the objects alive so an identifier cannot be reused while speaking.
            utterances.append(utterance)
            synthesizer.speak(utterance)
        }
    }

    func stop() {
        guard active || !utterances.isEmpty else { return }
        utterances = []
        items = [:]
        active = false
        current = nil
        synthesizer.stopSpeaking(at: .immediate)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func started(_ id: ObjectIdentifier) { if let item = items[id] { current = item } }
    private func finished(_ id: ObjectIdentifier) {
        if let last = utterances.last, ObjectIdentifier(last) == id { stop() }
    }

    static func language(_ version: TextVersion) -> String {
        switch version.id {
        case "kjv": return "en-US"
        case "vulgate": return "la"
        case "quran_ar": return "ar-SA"
        case "cuvt": return "zh-TW"
        default: return "zh-CN"
        }
    }
}

extension SpeechReader: AVSpeechSynthesizerDelegate {
    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didStart utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor in self.started(id) }
    }
    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        let id = ObjectIdentifier(utterance)
        Task { @MainActor in self.finished(id) }
    }
}
