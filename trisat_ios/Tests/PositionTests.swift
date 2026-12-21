import XCTest
@testable import TRISAT

final class PositionTests: XCTestCase {
    /// Audit F05 (192 pushed ranges), F08 (one PDOP definition) and F10 (both sides of 10 and 20): the same cases, answers
    /// and limits as on Android and .NET.
    func testSharedCasesGetTheIndependentAnswer() throws {
        let ephemerides = try Fixtures.verifierAfterSlowMac().currentAuthenticatedEphemerides()
        let solver = GalileoPvtSolver()
        let cases = try PvtCase.all()
        var greenFarOff = 0
        for c in cases {
            let fix = solver.solve(epoch: c.epoch(), authenticated: ephemerides, receiverReference: nil).fix
            guard c.level != "none" else { XCTAssertNil(fix, c.name); continue }
            let f = try XCTUnwrap(fix, c.name)
            XCTAssertEqual(f.usedSvids, c.used, c.name)
            XCTAssertEqual(f.pdop, c.pdop, accuracy: 0.002, c.name)
            XCTAssertEqual(f.mode == .dualFrequencyIonoFree, c.dual, c.name)
            let state = switch f.consistency {
            case .notTestable: "unchecked"
            case .passed: "passed"
            case .failed: "failed"
            case .ambiguous: "ambiguous"
            }
            XCTAssertEqual(state, c.state, c.name)
            XCTAssertEqual(PositionTrust.isAdmissible(f), c.level == "green", c.name)
            let at = Geodesy.llhToEcef(f.latitudeDeg, f.longitudeDeg, f.heightM)
            let error = sqrt(zip(at, c.receiver).reduce(0) { $0 + ($1.0 - $1.1) * ($1.0 - $1.1) })
            XCTAssertEqual(error, c.errorM, accuracy: 0.05 + c.errorM * 1e-3, c.name)
            if PositionTrust.isAdmissible(f) && error > 100 {
                greenFarOff += 1
                XCTAssertTrue([PositionTrust.noRedundancy, PositionTrust.limitedCheck].contains(PositionTrust.redundancyText(f)), c.name)
            }
        }
        XCTAssertEqual(cases.filter { $0.name.hasPrefix("push") }.count, 192)
        XCTAssertEqual(greenFarOff, cases.filter { $0.level == "green" && $0.errorM > 100 }.count)
    }

    /// Audit F09: the logged PDOP passes "<= 10" exactly when the fix did.
    func testLoggedPdopKeepsTheCategory() throws {
        for pdop in [9.994, 9.996, 10.0, 10.0001, 10.004, 10.01, 10.04, 10.06, 19.999] {
            XCTAssertEqual(try XCTUnwrap(Double(PositionTrust.logPdop(pdop))) <= PositionTrust.maxPdop, pdop <= PositionTrust.maxPdop, "\(pdop)")
        }
        // End to end: the written line of the shared cases next to the limit, read back as the web certifier does
        let ephemerides = try Fixtures.verifierAfterSlowMac().currentAuthenticatedEphemerides()
        for c in try PvtCase.all() where c.name.hasPrefix("limit10") {
            let fix = try XCTUnwrap(GalileoPvtSolver().solve(epoch: c.epoch(), authenticated: ephemerides, receiverReference: nil).fix)
            let line = SessionLogWriter.fixLine(fix)
            let logged = try XCTUnwrap(line.firstMatch(of: #/PDOP ([\d.]+)/#).flatMap { Double($0.1) })
            XCTAssertEqual(logged <= 10, c.level == "green", "\(c.name): \(line)")
        }
    }

    /// Audit F11: the fix says which floor was applied and which weak satellites were used, not which option was chosen.
    func testWeakSignalsThatWereUsedMakeTheFixApproximate() throws {
        let ephemerides = try Fixtures.verifierAfterSlowMac().currentAuthenticatedEphemerides()
        let c = try XCTUnwrap(PvtCase.all().first { $0.name == "control_e1" })
        let weak = c.used[0]
        for floor in [30, 34] {
            let solver = GalileoPvtSolver()
            solver.minCnoDbHz = floor
            let strong = try XCTUnwrap(solver.solve(epoch: c.epoch(), authenticated: ephemerides, receiverReference: nil).fix)
            XCTAssertFalse(strong.approximate)
            XCTAssertTrue(PositionTrust.isAdmissible(strong))
            XCTAssertTrue(SessionLogWriter.fixLine(strong).contains(" · min C/N0 \(floor) dB-Hz"))

            let fix = try XCTUnwrap(solver.solve(epoch: c.epoch(cno: { $0 == weak ? 34 : 40 }), authenticated: ephemerides, receiverReference: nil).fix)
            XCTAssertEqual(fix.weakSvids, [weak])
            XCTAssertFalse(PositionTrust.isAdmissible(fix))
            XCTAssertTrue(SessionLogWriter.fixLine(fix).contains(String(format: " · weak signals used: E%02d", weak)))
        }
        // With the default floor the weak satellite is left out, and the fix is not approximate
        let fix = try XCTUnwrap(GalileoPvtSolver().solve(epoch: c.epoch(cno: { $0 == weak ? 34 : 40 }), authenticated: ephemerides, receiverReference: nil).fix)
        XCTAssertTrue(fix.excludedSvids.contains(weak))
        XCTAssertFalse(fix.approximate)
    }

    /// Audit F27: iono-free ranges too noisy, E1 good enough: a fix in E1, and it says so.
    func testFallsBackToE1WhenTheDualRangesAreNotGoodEnough() throws {
        let ephemerides = try Fixtures.verifierAfterSlowMac().currentAuthenticatedEphemerides()
        let c = try XCTUnwrap(PvtCase.all().first { $0.dual && $0.level == "green" })
        let dual = try XCTUnwrap(GalileoPvtSolver().solve(epoch: c.epoch(), authenticated: ephemerides, receiverReference: nil).fix)
        XCTAssertEqual(dual.mode, .dualFrequencyIonoFree)
        let fix = try XCTUnwrap(GalileoPvtSolver().solve(epoch: c.epoch(e5bSigma: 5), authenticated: ephemerides, receiverReference: nil).fix)
        XCTAssertEqual(fix.mode, .singleFrequencyE1NoIono)
        XCTAssertTrue(SessionLogWriter.fixLine(fix).contains("no iono model"))
    }
}
