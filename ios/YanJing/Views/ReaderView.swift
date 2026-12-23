import SwiftUI

struct ReaderView: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var speech: SpeechReader
    @State private var picker = false
    @State private var selecting = false
    @State private var selection = Set<VerseKey>()
    @State private var visible = Set<VerseKey>()
    @State private var image: SharePassage?
    private var selected: [Verse] { model.readerVerses.filter { selection.contains($0.key) } }
    private func speechID(_ verse: Verse) -> String { "\(model.version.id)/\(verse.id)" }
    private func speak(_ verses: [Verse]) {
        speech.speak(verses.map { SpeechItem(id: speechID($0), text: $0.text) }, language: SpeechReader.language(model.version))
    }
    private func endSelection() { selecting = false; selection = [] }
    private func background(_ verse: Verse, highlighted: Bool) -> Color {
        if selection.contains(verse.key) { return Color.accentColor.opacity(0.28) }
        if speech.current == speechID(verse) { return Color.secondary.opacity(0.2) }
        if highlighted { return Color.accentColor.opacity(0.16) }
        return model.highlight(verse, model.version)?.color.opacity(0.28) ?? .clear
    }
    var body: some View {
        ScrollViewReader { proxy in
            List {
                Section {
                    heading
                }
                if model.loading { ProgressView(model.text("loading")) }
                if let error = model.errorKey { Text(model.text(error)); Button(model.text("retry")) { model.load() } }
                if model.version.isRTL, model.readerChapter != 1, model.readerChapter != 9 {
                    Text("بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ").font(.title2).frame(maxWidth: .infinity).padding(.vertical).accessibilityLabel("بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ")
                }
                Section {
                    ForEach(model.readerVerses) { verse in
                        verseRow(verse)
                    }
                }
                if let next = model.nextChapter, !model.loading {
                    Section {
                        Button(model.text("continue.reading", model.chapterTitle(book: next.book, chapter: next.chapter)), systemImage: "arrow.right") { model.open(next) }
                            .accessibilityIdentifier("reader.continue")
                    }
                }
                Section { Text(model.text("reader.hint")).font(.footnote).foregroundStyle(.secondary) }
            }
            .listStyle(.plain)
            .navigationTitle(model.text("tab.read"))
            .toolbar {
                readerToolbar
            }
            .safeAreaInset(edge: .bottom) { if selecting { selectionBar } else { speechBar } }
            .task(id: model.readerJump) {
                await Task.yield()
                guard !Task.isCancelled, !model.loading, !model.readerVerses.isEmpty else { return }
                endSelection()
                if let start = model.readerStart(), model.readerVerses.contains(where: { $0.key == start.verse }) {
                    if start.requested { withAnimation { proxy.scrollTo(start.verse.encoded, anchor: .center) } }
                    else { proxy.scrollTo(start.verse.encoded, anchor: .top) }
                } else { proxy.scrollTo("chapterTop", anchor: .top) }
            }
            // Record the first visible verse once scrolling settles.
            .task(id: visible) {
                do { try await Task.sleep(for: .milliseconds(400)) } catch { return }
                guard !model.loading, let first = visible.min(by: { $0.verse < $1.verse }),
                      first.book == model.readerBook, first.chapter == model.readerChapter else { return }
                model.keepPosition(first.verse == model.readerVerses.first?.key.verse ? nil : first)
            }
            .onChange(of: speech.current) { _, current in
                if let verse = model.readerVerses.first(where: { speechID($0) == current }), !visible.contains(verse.key) {
                    withAnimation { proxy.scrollTo(verse.id, anchor: .center) }
                }
            }
            .sheet(item: $image) { ShareImageSheet(passage: $0) }
            .sheet(isPresented: $picker) { ChapterPicker() }
        }
    }

    private var heading: some View {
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
    @ToolbarContentBuilder private var readerToolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Button(model.text("reader.previous"), systemImage: "chevron.left") { if let target = model.previousChapter { model.open(target) } }.disabled(model.loading || model.previousChapter == nil).accessibilityIdentifier("reader.previous")
        }
        ToolbarItem(placement: .principal) {
            Button { picker = true } label: { Label("\(model.readerChapter) / \(model.chapterCounts[model.readerBook] ?? 1)", systemImage: "list.bullet") }.disabled(model.loading).accessibilityLabel(model.text("reader.choose")).accessibilityIdentifier("reader.chooseChapter")
        }
        ToolbarItem(placement: .topBarTrailing) {
            Button(model.text("reader.next"), systemImage: "chevron.right") { if let target = model.nextChapter { model.open(target) } }.disabled(model.loading || model.nextChapter == nil).accessibilityIdentifier("reader.next")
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
    @ViewBuilder private func verseRow(_ verse: Verse) -> some View {
        let highlighted = model.readerHighlight == verse.key
        Button {
            if selecting {
                if selection.remove(verse.key) == nil { selection.insert(verse.key) }
                return
            }
            if !highlighted { model.clearHighlight() }
            model.selection = SavedPassage(versionID: model.version.id, verse: verse, date: .now)
        } label: {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .firstTextBaseline, spacing: 16) {
                    Text(String(verse.key.verse)).font(.caption.monospacedDigit()).foregroundStyle(.tint).frame(minWidth: 22)
                    PassageText(verse: verse, version: model.version, selectable: false).foregroundStyle(.primary)
                    if model.isSaved(verse, model.version) { Image(systemName: "bookmark.fill").font(.caption).foregroundStyle(.tint).accessibilityLabel(model.text("saved")) }
                }
                if let target = model.parallelVersion, let alignment = model.parallel {
                    let matches = alignment[verse.key, default: []]
                    if matches.isEmpty { Text(model.text("parallel.missing")).font(.footnote).foregroundStyle(.secondary) }
                    ForEach(matches) { match in
                        Text(model.reference(match.key)).font(.caption).foregroundStyle(.tint)
                        PassageText(verse: match, version: target, selectable: false).foregroundStyle(.primary)
                            .accessibilityIdentifier("reader.parallel.\(match.id)")
                    }
                }
            }.padding(.vertical, 10)
        }.buttonStyle(.plain).id(verse.id)
            .accessibilityIdentifier(highlighted ? "reader.highlight" : "reader.verse.\(verse.id)")
            .accessibilityAddTraits(selection.contains(verse.key) ? .isSelected : [])
            .listRowBackground(background(verse, highlighted: highlighted))
            .onAppear { visible.insert(verse.key) }
            .onDisappear { visible.remove(verse.key) }
            .contextMenu { verseMenu(verse) }
    }

    @ViewBuilder private func verseMenu(_ verse: Verse) -> some View {
        Button(model.text("select.verses"), systemImage: "checkmark.circle") { selecting = true; selection.insert(verse.key) }
        Menu(model.text("highlight.menu")) { colorButtons([verse]) }
        Button(model.text("copy"), systemImage: "doc.on.doc") { UIPasteboard.general.string = model.exported(verse, model.version) }
        ShareLink(item: model.exported(verse, model.version)) { Label(model.text("share"), systemImage: "square.and.arrow.up") }
        Button(model.text("share.image"), systemImage: "photo") { image = model.sharePassage([verse], model.version) }
        Button(model.text("speech.start"), systemImage: "speaker.wave.2") { speak(model.readerVerses.filter { $0.key.verse >= verse.key.verse }) }
    }
    @ViewBuilder private func colorButtons(_ verses: [Verse]) -> some View {
        ForEach(HighlightColor.allCases) { color in
            Button(model.text("color.\(color.rawValue)"), systemImage: "circle.fill") { model.setHighlight(verses, model.version, color); endSelection() }
                .tint(color.color).accessibilityLabel(model.text("highlight.color", model.text("color.\(color.rawValue)")))
                .accessibilityIdentifier("highlight.\(color.rawValue)")
        }
        if verses.contains(where: { model.highlight($0, model.version) != nil }) {
            Button(model.text("highlight.remove"), systemImage: "eraser") { model.setHighlight(verses, model.version, nil); endSelection() }
                .accessibilityIdentifier("highlight.none")
        }
    }
    @ViewBuilder private var speechBar: some View {
        if !model.readerVerses.isEmpty && !model.loading {
            HStack {
                if let message = speech.messageKey { Text(model.text(message)).font(.footnote).foregroundStyle(.red) }
                Spacer()
                SpeechButton {
                    let first = visible.map(\.verse).min() ?? 1
                    speak(model.readerVerses.filter { $0.key.verse >= first })
                }.labelStyle(.iconOnly).buttonStyle(.bordered).buttonBorderShape(.circle).accessibilityIdentifier("reader.speak")
            }.padding(.horizontal).padding(.bottom, 8)
        }
    }
    private var selectionBar: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(model.rangeReference(selected)).font(.headline).accessibilityIdentifier("reader.selection")
                Spacer()
                Button(model.text("select.clear"), systemImage: "xmark") { endSelection() }.labelStyle(.iconOnly)
            }
            if !selection.isEmpty {
                ScrollView(.horizontal) {
                    HStack(spacing: 18) {
                        colorButtons(selected)
                        Button(model.text("copy"), systemImage: "doc.on.doc") { UIPasteboard.general.string = model.exported(selected, model.version); endSelection() }
                        Button(model.text("save.passage.range"), systemImage: "bookmark") { model.saveRange(selected, model.version); endSelection() }
                        ShareLink(item: model.exported(selected, model.version)) { Label(model.text("share"), systemImage: "square.and.arrow.up") }
                        Button(model.text("share.image"), systemImage: "photo") { image = model.sharePassage(selected, model.version) }
                        Button(model.text("speech.start"), systemImage: "speaker.wave.2") { speak(selected); endSelection() }
                    }.labelStyle(.iconOnly).font(.title3).padding(.vertical, 6)
                }.scrollIndicators(.hidden)
            }
        }.padding().background(.bar)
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
