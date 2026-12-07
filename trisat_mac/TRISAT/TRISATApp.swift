import SwiftUI

@main
struct TRISATApp: App {
    var body: some Scene {
        WindowGroup {
            MainTabView()
                .frame(minWidth: 1024, minHeight: 680)
        }
        .defaultSize(width: 1360, height: 880)
    }
}
