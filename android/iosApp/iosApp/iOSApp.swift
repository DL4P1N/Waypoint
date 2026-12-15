import ComposeApp
import SwiftUI

@main
struct iOSApp: App {
    init() {
        // Background refresh has to be registered before the app finishes launching.
        BackgroundRefresh.shared.register()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
