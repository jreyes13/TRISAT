// swift-tools-version: 6.2
import PackageDescription

// Tests of the Apple app's own sources, run on a Mac with `swift test --package-path trisat_ios`.
// The app itself is built only by TRISAT.xcodeproj: this package never ships anything and does not touch the project.
let package = Package(
    name: "TRISATAppTests",
    platforms: [.macOS(.v14)],
    targets: [
        .target(
            name: "TRISAT",
            path: "TRISAT",
            exclude: ["TRISATApp.swift", "Info.plist", "TRISAT-Bridging-Header.h", "TRISAT-iOS.entitlements", "PrivacyInfo.xcprivacy",
                      "AppIcon.icns", "Assets.xcassets", "Settings.bundle"],
            swiftSettings: [.defaultIsolation(MainActor.self), .swiftLanguageMode(.v5)]
        ),
        .testTarget(name: "TRISATTests", dependencies: ["TRISAT"], path: "Tests",
                    swiftSettings: [.defaultIsolation(MainActor.self), .swiftLanguageMode(.v5)]),
    ]
)
