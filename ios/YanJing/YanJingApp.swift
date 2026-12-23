import SwiftUI

@main struct YanJingApp: App {
    @StateObject private var model = AppModel()
    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .environmentObject(model.speech)
                .environmentObject(model.englishPack)
                .environment(\.locale, Locale(identifier: model.language.resolved))
                .preferredColorScheme(model.appearance == "system" ? nil : model.appearance == "dark" ? .dark : .light)
                .task { model.load() }
                .onOpenURL { model.open($0) }
                .onReceive(LookupRequest.shared.$text) { text in
                    guard let text else { return }
                    LookupRequest.shared.text = nil
                    model.lookUp(text)
                }
        }
    }
}
