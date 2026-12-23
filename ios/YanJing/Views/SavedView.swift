import SwiftUI
import UniformTypeIdentifiers

struct SavedView: View {
    @EnvironmentObject private var model: AppModel
    @State private var group: String?
    @State private var tag: String?
    @State private var query = ""
    @State private var editing: SavedPassage?
    var body: some View {
        let tags = Set(model.saved.flatMap(\.tags)).sorted()
        let filtered = SavedBackup.filter(model.saved, group: group, tag: tag, query: query, reference: model.reference)
        List {
            Section {
                BackupActions()
                if !model.saved.isEmpty {
                    Picker(model.text("search.text.scope"), selection: $group) {
                        Text(model.text("all.texts")).tag(nil as String?)
                        ForEach(["bible", "quran", "confucian", "buddhist", "taoist"], id: \.self) { value in
                            Text(model.text("group.\(value)")).tag(Optional(value))
                        }
                    }
                    if !tags.isEmpty {
                        Picker(model.text("passage.tags"), selection: $tag) {
                            Text(model.text("any.tag")).tag(nil as String?)
                            ForEach(tags, id: \.self) { Text($0).tag(Optional($0)) }
                        }
                    }
                }
            }
            if model.saved.isEmpty {
                ContentUnavailableView(model.text("saved.empty"), systemImage: "bookmark", description: Text(model.text("saved.hint")))
            } else if filtered.isEmpty { Text(model.text("saved.no.matches")).foregroundStyle(.secondary) }
            ForEach(filtered) { item in
                let version = TextVersion.find(item.versionID)
                VStack(alignment: .leading, spacing: 8) {
                    PassageRow(verse: item.verse, version: version)
                    if !item.note.isEmpty { Text(item.note).font(.subheadline).lineLimit(3) }
                    if !item.tags.isEmpty {
                        ScrollView(.horizontal) {
                            HStack {
                                ForEach(item.tags, id: \.self) { value in
                                    Button(value) { tag = value }.font(.caption).buttonStyle(.bordered)
                                }
                            }
                        }.scrollIndicators(.hidden)
                    }
                    Button(model.text("edit.notes"), systemImage: "square.and.pencil") { editing = item }
                        .buttonStyle(.borderless).accessibilityIdentifier("saved.edit")
                }
                .swipeActions { Button(model.text("save.remove"), role: .destructive) { model.toggleSave(item.verse, version) } }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle(model.text("tab.saved"))
        .searchable(text: $query, prompt: model.text("saved.filter"))
        .onChange(of: tags) { _, values in if let tag, !values.contains(tag) { self.tag = nil } }
        .sheet(item: $editing) { item in NoteEditor(passage: item) { note, tags in _ = model.editSaved(item, note: note, tags: tags) } }
    }
}

struct NoteEditor: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var note: String
    @State private var tags: String
    let save: (String, [String]) -> Void
    init(passage: SavedPassage, save: @escaping (String, [String]) -> Void) {
        _note = State(initialValue: passage.note)
        _tags = State(initialValue: passage.tags.joined(separator: ", "))
        self.save = save
    }
    var body: some View {
        NavigationStack {
            Form {
                Section(model.text("passage.note")) {
                    TextEditor(text: $note).frame(minHeight: 130).accessibilityLabel(model.text("passage.note"))
                        .accessibilityIdentifier("note.text").onChange(of: note) { _, value in note = SavedBackup.note(value) }
                }
                Section {
                    TextField(model.text("passage.tags"), text: $tags).accessibilityIdentifier("note.tags")
                } footer: { Text(model.text("tag.hint")) }
            }
            .navigationTitle(model.text("edit.notes"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(model.text("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(model.text("done")) {
                        save(note, tags.components(separatedBy: CharacterSet(charactersIn: ",，、")))
                        dismiss()
                    }.accessibilityIdentifier("note.save")
                }
            }
        }
    }
}

private struct BackupDocument: FileDocument {
    static let markdownType = UTType(filenameExtension: "md", conformingTo: .plainText) ?? .plainText
    static var readableContentTypes: [UTType] { [.json, markdownType] }
    let data: Data
    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw SavedBackup.Failure.invalid }
        self.data = data
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

struct BackupActions: View {
    @EnvironmentObject private var model: AppModel
    @State private var exporter = false
    @State private var importer = false
    @State private var document: BackupDocument?
    @State private var markdown = false
    @State private var preview: BackupPreview?
    @State private var confirm = false
    @State private var message: String?
    @State private var busy = false
    var body: some View {
        Menu {
            Button(model.text("backup.export")) { export(markdown: false) }
            Button(model.text("notes.export")) { export(markdown: true) }
            Button(model.text("backup.import")) { importer = true }
        } label: { Label(model.text("backup.tools"), systemImage: "externaldrive") }
            .accessibilityIdentifier("saved.backup").disabled(busy)
            .fileExporter(isPresented: $exporter, document: document, contentType: markdown ? BackupDocument.markdownType : .json,
                          defaultFilename: markdown ? "yanjing-notes.md" : "yanjing-backup.json") { result in
                if case .failure = result { message = "backup.write.error" }
            }
            .fileImporter(isPresented: $importer, allowedContentTypes: [.json, .plainText, .data]) { result in
                switch result {
                case .success(let url): importBackup(url)
                case .failure: message = "backup.error"
                }
            }
            .alert(model.text("backup.confirm"), isPresented: $confirm, presenting: preview) { pending in
                Button(model.text("backup.confirm")) { model.mergeBackup(pending); preview = nil; message = "backup.done" }
                Button(model.text("cancel"), role: .cancel) { preview = nil }
            } message: { pending in
                let count = pending.summary(current: model.saved)
                let marks = pending.highlights.isEmpty ? "" : "\n" + model.text("backup.highlights", pending.highlights.count)
                Text(model.text("backup.summary", count.added, count.merged, count.skipped) + marks + "\n" + model.text("backup.merge.rule"))
            }
        if let message { Text(model.text(message)).font(.footnote).foregroundStyle(.secondary) }
    }

    private func export(markdown: Bool) {
        message = nil
        do {
            let data: Data
            if markdown {
                data = SavedBackup.markdown(model.saved, title: model.text("notes.title"), noteLabel: model.text("passage.note"),
                    tagLabel: model.text("passage.tags"), sourceLabel: model.text("text.source"), reference: model.reference, versionTitle: model.versionTitle)
            } else { data = try SavedBackup.json(model.saved, highlights: model.highlights) }
            self.markdown = markdown
            document = BackupDocument(data: data)
            exporter = true
        } catch { message = "backup.write.error" }
    }

    private func importBackup(_ url: URL) {
        message = nil; busy = true
        Task {
            defer { busy = false }
            do {
                let candidate = try await Task.detached(priority: .userInitiated) {
                    let scoped = url.startAccessingSecurityScopedResource()
                    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                    return try SavedBackup.decode(SavedBackup.read(url))
                }.value
                preview = try await model.validateBackup(candidate)
                confirm = true
            } catch { message = "backup.error" }
        }
    }
}
