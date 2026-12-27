import ComposeApp
import SwiftUI
import UIKit

/// Hosts the shared Compose screen from the Kotlin `ComposeApp` framework.
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct ContentView: View {
    var body: some View {
        ComposeView()
            .ignoresSafeArea()
            // Behind the shared screen until it has drawn, so there's no white between the launch screen and it.
            .background(Color.black.ignoresSafeArea())
    }
}
