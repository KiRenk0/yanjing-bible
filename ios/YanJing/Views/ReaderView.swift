import SwiftUI

struct ReaderView: View {
    @EnvironmentObject private var model: AppModel
    @State private var picker = false
    var body: some View {
        ScrollViewReader { proxy in
            List {
                Section {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(model.chapterTitle(book: model.readerBook, chapter: model.readerChapter)).font(.title.weight(.medium)).fontDesign(.serif).id("chapterTop")
                        Text(model.versionTitle(model.version)).font(.subheadline).foregroundStyle(.tint)
                        Text(model.version.credit).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
                        if let peer = model.parallelVersion {
                            Text(model.versionTitle(peer)).font(.subheadline).foregroundStyle(.tint)
                            Text(peer.credit).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
                        }
                    }.padding(.vertical, 16)
                }
                if model.loading { ProgressView(model.text("loading")) }
                if let error = model.errorKey { Text(model.text(error)); Button(model.text("retry")) { model.load() } }
                if model.version.isRTL, model.readerChapter != 1, model.readerChapter != 9 {
                    Text("بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ").font(.title2).frame(maxWidth: .infinity).padding(.vertical).accessibilityLabel("بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ")
                }
                Section {
                    ForEach(model.readerVerses) { verse in
                        let highlighted = model.readerHighlight == verse.key
                        Button {
                            if !highlighted { model.clearHighlight() }
                            model.selection = SavedPassage(versionID: model.version.id, verse: verse, date: .now)
                        } label: {
                            VStack(alignment: .leading, spacing: 10) {
                                HStack(alignment: .firstTextBaseline, spacing: 16) {
                                    Text(String(verse.key.verse)).font(.caption.monospacedDigit()).foregroundStyle(.tint).frame(minWidth: 22)
                                    PassageText(verse: verse, version: model.version).foregroundStyle(.primary)
                                    if model.isSaved(verse, model.version) { Image(systemName: "bookmark.fill").font(.caption).foregroundStyle(.tint).accessibilityLabel(model.text("saved")) }
                                }
                                if let target = model.parallelVersion, let alignment = model.parallel {
                                    let matches = alignment[verse.key, default: []]
                                    if matches.isEmpty { Text(model.text("parallel.missing")).font(.footnote).foregroundStyle(.secondary) }
                                    ForEach(matches) { match in
                                        Text(model.reference(match.key)).font(.caption).foregroundStyle(.tint)
                                        PassageText(verse: match, version: target).foregroundStyle(.primary)
                                            .accessibilityIdentifier("reader.parallel.\(match.id)")
                                    }
                                }
                            }.padding(.vertical, 10)
                        }.buttonStyle(.plain).id(verse.id)
                            .accessibilityIdentifier(highlighted ? "reader.highlight" : "reader.verse.\(verse.id)")
                            .listRowBackground(highlighted ? Color.accentColor.opacity(0.16) : Color.clear)
                    }
                }
                Section { Text(model.text("reader.hint")).font(.footnote).foregroundStyle(.secondary) }
            }
            .listStyle(.plain)
            .navigationTitle(model.text("tab.read"))
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button(model.text("reader.previous"), systemImage: "chevron.left") { model.read(book: model.readerBook, chapter: model.readerChapter - 1) }.disabled(model.loading || model.readerChapter <= 1).accessibilityIdentifier("reader.previous")
                }
                ToolbarItem(placement: .principal) {
                    Button { picker = true } label: { Label("\(model.readerChapter) / \(model.chapterCounts[model.readerBook] ?? 1)", systemImage: "list.bullet") }.disabled(model.loading).accessibilityLabel(model.text("reader.choose")).accessibilityIdentifier("reader.chooseChapter")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button(model.text("reader.next"), systemImage: "chevron.right") { model.read(book: model.readerBook, chapter: model.readerChapter + 1) }.disabled(model.loading || model.readerChapter >= (model.chapterCounts[model.readerBook] ?? 1)).accessibilityIdentifier("reader.next")
                }
                if !model.version.isClassical {
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu {
                            Picker(model.text("parallel.version"), selection: Binding(get: { model.parallelVersion }, set: { model.chooseParallel($0) })) {
                                Text(model.text("parallel.off")).tag(nil as TextVersion?)
                                ForEach(TextVersion.all.filter { $0.group == model.version.group && $0 != model.version }) { peer in
                                    Text(model.versionTitle(peer)).tag(Optional(peer))
                                }
                            }
                        } label: { Image(systemName: "rectangle.split.2x1") }
                            .accessibilityLabel(model.text("parallel.version")).accessibilityIdentifier("reader.parallel")
                    }
                }
            }
            .task(id: model.readerJump) {
                await Task.yield()
                guard !Task.isCancelled, !model.loading, !model.readerVerses.isEmpty else { return }
                if let target = model.readerHighlight, model.readerVerses.contains(where: { $0.key == target }) {
                    withAnimation { proxy.scrollTo(target.encoded, anchor: .center) }
                } else { proxy.scrollTo("chapterTop", anchor: .top) }
            }
            .sheet(isPresented: $picker) { ChapterPicker() }
        }
    }
}
struct ChapterPicker: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var book = 0
    var body: some View {
        NavigationStack {
            Form {
                if model.chapterCounts.count > 1 {
                    Picker(model.text("reader.book"), selection: $book) {
                        ForEach(model.chapterCounts.keys.sorted(), id: \.self) { id in Text(model.bookName(id)).tag(id) }
                    }
                }
                Section(model.text("reader.chapters")) {
                    ForEach(1...max(1, model.chapterCounts[book] ?? 1), id: \.self) { chapter in
                        Button { model.read(book: book, chapter: chapter); dismiss() } label: {
                            HStack { Text(model.chapterTitle(book: book, chapter: chapter)); Spacer(); if book == model.readerBook && chapter == model.readerChapter { Image(systemName: "checkmark") } }
                        }
                    }
                }
            }.navigationTitle(model.text("reader.choose"))
                .onAppear { book = model.readerBook }
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button(model.text("cancel")) { dismiss() } } }
        }
    }
}
