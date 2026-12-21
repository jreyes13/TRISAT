// swift-tools-version: 6.2
import PackageDescription

// Tests of the Mac app's sources: `swift test --package-path trisat_mac`. The app itself is built only by
// TRISAT.xcodeproj. `Shared` is a link to `trisat_ios/TRISAT`, the sources both apps are built from.
let package = Package(
    name: "TRISATMacTests",
    platforms: [.macOS(.v14)],
    targets: [
        .target(
            name: "TRISAT",
            path: ".",
            exclude: ["Tests", "TRISAT.xcodeproj", "TRISAT/Assets.xcassets", "TRISAT/TRISATMacApp.swift",
                      "Shared/TRISATApp.swift", "Shared/Info.plist", "Shared/TRISAT-Bridging-Header.h",
                      "Shared/TRISAT-iOS.entitlements", "Shared/PrivacyInfo.xcprivacy", "Shared/AppIcon.icns",
                      "Shared/Assets.xcassets", "Shared/Settings.bundle"],
            sources: ["TRISAT", "Shared"],
            swiftSettings: [.defaultIsolation(MainActor.self), .swiftLanguageMode(.v5)]
        ),
        .testTarget(name: "TRISATMacTests", dependencies: ["TRISAT"], path: "Tests",
                    swiftSettings: [.defaultIsolation(MainActor.self), .swiftLanguageMode(.v5)]),
    ]
)
