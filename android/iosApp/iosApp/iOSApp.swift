import ComposeApp
import SwiftUI
import WidgetKit

@main
struct iOSApp: App {
    init() {
        // The database, the notification buttons and the background refresh start here, before launch ends, so a
        // button on a notification is handled even when it wakes the app in the background with no screen.
        MainViewControllerKt.startWaypoint()
        // The Up next widget: the Kotlin side writes its rows into the app group's folder (WidgetBridge.kt) and calls
        // back here to have WidgetKit draw them, which only Swift can ask for.
        WidgetBridgeKt.connectWidget(appGroup: AppGroup.identifier) {
            WidgetCenter.shared.reloadAllTimelines()
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
