import SwiftUI

struct PassageDetail: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var passage: SavedPassage
    @State private var section = 0
    @State private var context: [Verse] = []
    @State private var comparisons: [Comparison] = []
    @State private var loading = true
    @State private var failed = false
    @State private var across = false
    @State private var related: [SearchGroup]?
    @State private var relatedFinished = false
    @State private var relatedFailed = false
    @State private var editing = false
    @State private var added = false
    init(passage: SavedPassage) { _passage = State(initialValue: passage) }
    private var version: TextVersion { TextVersion.find(passage.versionID) }
    var body: some View {
        NavigationStack {
            List {
                Section {
                    PassageRow(verse: passage.verse, version: version, onOpen: {})
                    Button(model.text("edit.notes"), systemImage: "square.and.pencil") { editing = true }
                        .accessibilityIdentifier("detail.editNote")
                    Button(model.text("detail.readChapter"), systemImage: "book") { model.openInReader(passage); dismiss() }
                        .accessibilityIdentifier("detail.readChapter")
                    Text(version.credit).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
                    if !passage.verse.gloss.isEmpty {
                        Text(model.text("detail.gloss")).font(.headline)
                        Text(passage.verse.gloss).textSelection(.enabled)
                        Text(model.text("detail.glossHint")).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Section {
                    Picker(model.text("detail.title"), selection: $section) {
                        Text(model.text("detail.context")).tag(0)
                        if !version.isClassical { Text(model.text("detail.compare")).tag(1) }
                        Text(model.text("related.passages")).tag(2).accessibilityIdentifier("detail.related")
                    }.pickerStyle(.segmented).accessibilityIdentifier("detail.sections")
                }
                if section == 2 { relatedSection }
                else if loading { ProgressView(model.text("loading")) }
                else if failed { Text(model.text("error.library")); Button(model.text("retry")) { Task { await load() } } }
                else if section == 0 {
                    Section(model.text("detail.context")) {
                        ForEach(context.filter { abs($0.key.verse - passage.verse.key.verse) <= 3 }) { verse in
                            VStack(alignment: .leading, spacing: 12) {
                                Text(model.reference(verse.key)).font(.caption).foregroundStyle(.tint)
                                PassageText(verse: verse, version: version)
                            }.padding(.vertical, 8).listRowBackground(verse.key == passage.verse.key ? Color.accentColor.opacity(0.09) : Color(.secondarySystemGroupedBackground))
                        }
                    }
                } else {
                    Section {
                        Text(model.text("detail.numbering")).font(.footnote).foregroundStyle(.secondary)
                        ForEach(comparisons) { item in
                            VStack(alignment: .leading, spacing: 12) {
                                Text(model.versionTitle(item.version)).font(.headline).foregroundStyle(.tint)
                                if let verse = item.verse {
                                    Text(model.reference(verse.key)).font(.caption).foregroundStyle(.secondary)
                                    PassageText(verse: verse, version: item.version)
                                    ShareLink(item: model.exported(verse, item.version)) { Label(model.text("share"), systemImage: "square.and.arrow.up") }
                                } else { Text(model.text("detail.noCorrespondence")).foregroundStyle(.secondary) }
                            }.padding(.vertical, 8)
                        }
                    }
                }
            }
            .navigationTitle(model.text("detail.title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(model.text("done")) { dismiss() } } }
            .task(id: passage.id) { await load() }
            .task(id: "\(passage.id)/\(section)/\(across)") {
                if section == 2 { await loadRelated() }
            }
            .sheet(isPresented: $editing) {
                let item = model.saved.first(where: { $0.id == passage.id }) ?? passage
                NoteEditor(passage: item) { note, tags in added = model.editSaved(item, note: note, tags: tags) }
            }
            .alert(model.text("saved.note.added"), isPresented: $added) { Button(model.text("done"), role: .cancel) {} }
        }
    }

    @ViewBuilder private var relatedSection: some View {
        Section {
            Text(model.text("offline.similarity")).font(.footnote).foregroundStyle(.secondary)
            Picker(model.text("related.passages"), selection: $across) {
                Text(model.text("same.text")).tag(false)
                Text(model.text("across.texts")).tag(true)
            }.pickerStyle(.segmented).accessibilityIdentifier("detail.related.scope")
            if !relatedFinished { ProgressView(model.text("loading")) }
            else if relatedFailed { Text(model.text("error.library")) }
            else if related == nil { Text(model.text("no.semantic.index")) }
            else if related?.isEmpty == true { Text(model.text("no.related.passages")) }
        }
        ForEach(related ?? []) { group in
            Section(model.groupTitle(group.version) + " · " + model.text("hit.count", group.hits.count)) {
                Text(group.version.credit).font(.caption).foregroundStyle(.secondary)
                ForEach(group.hits) { hit in
                    PassageRow(verse: hit.verse, version: group.version, modes: hit.modes, onOpen: {
                        passage = SavedPassage(versionID: group.version.id, verse: hit.verse, date: .now)
                        section = 0
                    })
                    Button(model.text("detail.readChapter"), systemImage: "book") {
                        model.openInReader(SavedPassage(versionID: group.version.id, verse: hit.verse, date: .now)); dismiss()
                    }
                }
            }
        }
    }
    private func loadRelated() async {
        related = nil; relatedFinished = false; relatedFailed = false
        do {
            let result = try await model.library.related(version, key: passage.verse.key, across: across, versions: model.versionsForSearch())
            try Task.checkCancellation()
            related = result
            relatedFinished = true
        } catch is CancellationError { }
        catch {
            if !Task.isCancelled { relatedFailed = true; relatedFinished = true }
        }
    }
    private func load() async {
        loading = true; failed = false
        do {
            let source = version, key = passage.verse.key
            let verses = try await model.library.chapter(source, book: key.book, chapter: key.chapter)
            let mapped = try await model.library.comparisons(source, key: key)
            try Task.checkCancellation()
            context = verses
            comparisons = mapped
            loading = false
        } catch is CancellationError { }
        catch { failed = true; loading = false }
    }
}
