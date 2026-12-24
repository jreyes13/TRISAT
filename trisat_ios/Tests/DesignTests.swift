import XCTest
@testable import TRISAT

/// What the iPhone and iPad header and Home may say about the position, and the function search.
final class DesignTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    private func fix(age: TimeInterval = 0) -> NavFix {
        NavFix(time: now.addingTimeInterval(-age), latitude: 0, longitude: 0, mslAltitudeM: nil, ellipsoidAltitudeM: nil, speedMps: nil,
               courseDeg: nil, horizontalAccuracyM: nil, verticalAccuracyM: nil, satellitesInFix: nil, sourceLabel: "test", isSimulated: false)
    }

    private func status(_ level: PositionTrust.Level, fix: NavFix?, mode: Int = 1, simulated: Bool = false, replay: Bool = false) -> HomeStatus {
        HomeStatus.make(trust: PositionTrust(level: level, title: "", detail: ""), fix: fix, mode: mode, simulated: simulated, replay: replay, now: now)
    }

    func testOnlyTheTrustMakesThePositionGreen() {
        XCTAssertEqual(status(.authenticated, fix: fix()).tone, .authenticated)
        for level in [PositionTrust.Level.notAuthenticated, .caution, .alert] {
            XCTAssertNotEqual(status(level, fix: fix()).tone, .authenticated)
        }
        XCTAssertEqual(status(.alert, fix: nil).tone, .alert)
    }

    func testSimulatedAndReplayedDataSaySo() {
        for level in [PositionTrust.Level.notAuthenticated, .authenticated, .caution, .alert] {
            XCTAssertEqual(status(level, fix: fix(), mode: 2, simulated: true).badge, "SIMULATED")
            XCTAssertTrue(status(level, fix: fix(), mode: 2, replay: true).badge.hasPrefix("REPLAY"))
        }
        XCTAssertTrue(status(.notAuthenticated, fix: nil, mode: 2, replay: true).badge.hasPrefix("REPLAY"))
    }

    func testAnOldPositionIsNotCurrent() {
        XCTAssertEqual(status(.notAuthenticated, fix: fix(age: 9)).badge, "FIX")
        XCTAssertEqual(status(.notAuthenticated, fix: fix(age: 11)).badge, "NO FIX")
        XCTAssertEqual(status(.notAuthenticated, fix: fix(), mode: 0).badge, "DEVICE")
        // The location of the device lasts longer, and says its age
        XCTAssertTrue(status(.notAuthenticated, fix: fix(age: 30), mode: 0).detail.contains("30 s ago"))
        XCTAssertEqual(status(.notAuthenticated, fix: fix(age: 61), mode: 0).badge, "NO FIX")
    }

    func testSearchNeedsEveryWordInAnyOrder() {
        XCTAssertEqual(AppFunction.matching("route gpx").map(\.title), ["Record a GPX route"])
        XCTAssertEqual(AppFunction.matching("").count, AppFunction.all.count)
        XCTAssertTrue(AppFunction.matching("nothing like this").isEmpty)
        XCTAssertEqual(Set(AppFunction.all.map(\.id)).count, AppFunction.all.count)
    }
}
