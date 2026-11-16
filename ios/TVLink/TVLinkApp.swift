import SwiftUI

@main
struct TVLinkApp: App {
    @StateObject private var model = TVLinkModel()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(model)
                .preferredColorScheme(.dark)
        }
    }
}
