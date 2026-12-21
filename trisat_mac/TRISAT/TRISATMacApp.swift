import AppKit
import SwiftUI

@main
enum Launcher {
    static func main() {
        // The log analysis runs each log in a copy of the app without a window (SessionReport.swift)
        if CommandLine.arguments.contains(SessionReport.argument) {
            exit(SessionReport.runCommandLine(CommandLine.arguments))
        }
        TRISATMacApp.main()
    }
}

struct TRISATMacApp: App {
    var body: some Scene {
        WindowGroup {
            MacMainView()
                .frame(minWidth: 1080, idealWidth: 1360, minHeight: 720, idealHeight: 880)
        }
        .defaultSize(width: 1360, height: 880)
    }
}
