import SwiftUI

@main
struct T2CANConfigApp: App {
    @StateObject private var bluetooth = BLETransport()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(bluetooth)
        }
    }
}

