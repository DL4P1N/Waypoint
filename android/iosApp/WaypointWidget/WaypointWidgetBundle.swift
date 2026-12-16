import SwiftUI
import WidgetKit

/// The widget extension's entry point. Kept on its own so the render tests can compile the rest without a second @main.
@main
struct WaypointWidgetBundle: WidgetBundle {
    var body: some Widget {
        UpNextWidget()
    }
}
