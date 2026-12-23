import SwiftUI

struct DailyPassageSection: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.scenePhase) private var phase
    @State private var image: SharePassage?
    var body: some View {
        Section {
            if let daily = model.daily {
                PassageRow(verse: daily.verse, version: daily.version)
                Button(model.text("share.image"), systemImage: "photo") { image = model.sharePassage([daily.verse], daily.version) }
                    .accessibilityIdentifier("daily.image")
            }
            Picker(model.text("search.text.scope"), selection: Binding(get: { model.dailyScope }, set: { model.chooseDailyScope($0) })) {
                ForEach(DailyScope.allCases) { scope in Text(model.text(scope == .all ? "all.texts" : "group.\(scope.rawValue)")).tag(scope) }
            }.accessibilityIdentifier("daily.scope")
                // The app may stay open past midnight, or the preferred translation may have changed.
                .task(id: "\(phase == .active)/\(model.version.id)") { if phase == .active { await model.refreshDaily() } }
                .sheet(item: $image) { ShareImageSheet(passage: $0) }
        } header: { Text(model.text("daily.passage")) }
    }
}

struct ThemeSection: View {
    @EnvironmentObject private var model: AppModel
    var body: some View {
        if let themes = model.reading?.themes {
            Section(model.text("browse.themes")) {
                NavigationLink {
                    List(themes) { theme in
                        NavigationLink(theme.title.resolve(model.language.resolved)) { ThemeView(theme: theme) }
                            .accessibilityIdentifier("theme.\(theme.id)")
                    }.navigationTitle(model.text("browse.themes"))
                } label: { Label(themes.prefix(4).map { $0.title.resolve(model.language.resolved) }.joined(separator: " · ") + " …", systemImage: "square.grid.2x2") }
                    .accessibilityIdentifier("themes")
            }
        }
    }
}

struct ThemeView: View {
    @EnvironmentObject private var model: AppModel
    let theme: ReadingTheme
    @State private var groups: [SearchGroup]?
    @State private var failed = false
    var body: some View {
        List {
            Section { Text(model.text("theme.notice")).font(.footnote).foregroundStyle(.secondary) }
            if failed { Text(model.text("error.library")) }
            else if groups == nil { ProgressView(model.text("loading")) }
            ForEach(groups ?? []) { group in
                Section(model.groupTitle(group.version)) {
                    Text(group.version.credit).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
                    ForEach(group.hits) { hit in PassageRow(verse: hit.verse, version: group.version) }
                }
            }
        }
        .navigationTitle(theme.title.resolve(model.language.resolved))
        .task(id: theme.id) {
            do { groups = try await model.passages(theme.verses) }
            catch is CancellationError { }
            catch { failed = true }
        }
    }
}

struct PlanListView: View {
    @EnvironmentObject private var model: AppModel
    var body: some View {
        List {
            Section { Text(model.text("reading.plans.hint")).font(.footnote).foregroundStyle(.secondary) }
            ForEach(model.reading?.plans ?? []) { plan in
                let done = model.planProgress[plan.id] ?? []
                NavigationLink { PlanView(plan: plan) } label: {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(plan.title.resolve(model.language.resolved)).font(.headline)
                        Text(model.text("plan.progress", done.count, plan.days.count)).font(.subheadline).foregroundStyle(.secondary)
                        if !done.isEmpty { ProgressView(value: Double(done.count), total: Double(plan.days.count)) }
                    }.padding(.vertical, 6)
                }.accessibilityIdentifier("plan.\(plan.id)")
            }
        }.navigationTitle(model.text("reading.plans"))
    }
}

struct PlanView: View {
    @EnvironmentObject private var model: AppModel
    let plan: ReadingPlan
    @State private var reset = false
    var body: some View {
        let done = model.planProgress[plan.id] ?? []
        List {
            Section {
                VStack(alignment: .leading, spacing: 12) {
                    Text(model.text("plan.progress", done.count, plan.days.count)).accessibilityIdentifier("plan.progress")
                    ProgressView(value: Double(done.count), total: Double(plan.days.count))
                    if let next = plan.nextDay(done) {
                        Text(model.text("plan.day", next) + " · " + title(next)).font(.headline)
                    } else { Text(model.text("plan.finished")).font(.headline) }
                }.padding(.vertical, 8)
                if let next = plan.nextDay(done) {
                    Button(model.text("plan.read"), systemImage: "book") { read(next) }.accessibilityIdentifier("plan.read")
                    Button(model.text("plan.mark.done"), systemImage: "checkmark.circle") { model.markPlan(plan, day: next, done: true) }
                        .accessibilityIdentifier("plan.done")
                }
            }
            Section {
                ForEach(plan.days.indices, id: \.self) { index in
                    let day = index + 1
                    HStack(spacing: 16) {
                        Button { model.markPlan(plan, day: day, done: !done.contains(day)) } label: {
                            Image(systemName: done.contains(day) ? "checkmark.circle.fill" : "circle").frame(minWidth: 44, minHeight: 44)
                        }.accessibilityLabel(model.text("plan.day", day)).accessibilityAddTraits(done.contains(day) ? .isSelected : [])
                        Button { read(day) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(model.text("plan.day", day)).foregroundStyle(.primary)
                                Text(title(day)).font(.subheadline).foregroundStyle(.secondary)
                            }.frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }.buttonStyle(.borderless)
                }
            }
            if !done.isEmpty { Section { Button(model.text("plan.reset"), role: .destructive) { reset = true } } }
        }
        .navigationTitle(plan.title.resolve(model.language.resolved))
        .alert(model.text("plan.reset"), isPresented: $reset) {
            Button(model.text("cancel"), role: .cancel) { }
            Button(model.text("plan.reset"), role: .destructive) { model.resetPlan(plan) }
        } message: { Text(model.text("plan.reset.hint")) }
    }
    private func read(_ day: Int) {
        guard let first = plan.days[day - 1].first else { return }
        Task { await model.openCanonical(first.start) }
    }
    /// Plans split by verse always show verse numbers, so a day never looks longer than it is.
    private func title(_ day: Int) -> String {
        plan.days[day - 1].map { segment in
            let book = model.bookName(segment.book)
            let next = plan.days.indices.contains(day) ? plan.days[day].first : nil
            let splits = next.map { $0.book == segment.book && $0.firstVerse != 1 && $0.firstChapter == segment.lastChapter } ?? false
            if segment.firstVerse == 1 && !splits {
                return segment.firstChapter == segment.lastChapter ? "\(book) \(segment.firstChapter)" : "\(book) \(segment.firstChapter)-\(segment.lastChapter)"
            }
            let end = segment.firstChapter == segment.lastChapter && segment.firstVerse != 1 ? "\(segment.lastVerse)" : "\(segment.lastChapter):\(segment.lastVerse)"
            return "\(book) \(segment.firstChapter):\(segment.firstVerse)-\(end)"
        }.joined(separator: " · ")
    }
}

struct ShareImageSheet: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let passage: SharePassage
    @State private var style = ShareStyle.paper
    @State private var image: UIImage?
    @State private var finished = false
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    Picker(model.text("share.image"), selection: $style) {
                        ForEach(ShareStyle.allCases.filter { $0 != .vertical || passage.allowsVertical }) { Text(model.text($0.titleKey)).tag($0) }
                    }.pickerStyle(.segmented).accessibilityIdentifier("image.style")
                    if let image {
                        Image(uiImage: image).resizable().scaledToFit().accessibilityLabel(passage.reference + " · " + passage.versionTitle)
                            .accessibilityIdentifier("image.preview")
                    } else if finished { Text(model.text("image.too.long")) }
                    else { ProgressView() }
                }.padding()
            }
            .navigationTitle(model.text("share.image")).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(model.text("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if let image {
                        ShareLink(item: Image(uiImage: image), preview: SharePreview(passage.reference, image: Image(uiImage: image))) { Text(model.text("share")) }
                            .accessibilityIdentifier("image.share")
                    }
                }
            }
            .task(id: style) {
                image = nil
                finished = false
                await Task.yield()
                image = ShareImage.render(passage, style: style)
                finished = true
            }
        }
    }
}

struct SpeechButton: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var speech: SpeechReader
    let start: () -> Void
    var body: some View {
        Button(model.text(speech.active ? "speech.stop" : "speech.start"), systemImage: speech.active ? "stop.fill" : "speaker.wave.2") {
            if speech.active { speech.stop() } else { start() }
        }
    }
}

extension HighlightColor {
    var color: Color {
        switch self { case .yellow: return .yellow; case .green: return .green; case .blue: return .blue; case .pink: return .pink }
    }
}
