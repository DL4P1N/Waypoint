import ComposeApp
import SwiftUI

@main
struct iOSApp: App {
    init() {
        // The database, the notification buttons and the background refresh start here, before launch ends, so a
        // button on a notification is handled even when it wakes the app in the background with no screen.
        MainViewControllerKt.startWaypoint()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
