import CoreLocation
import XCTest
@testable import TRISAT

/// Predicted sky against `testdata/tle`, whose answers come from satellite.js, the library of the website.
final class TleTests: XCTestCase {
    private func elementSets() throws -> [(constellation: String, number: Int?, tle: TleData)] {
        try Fixtures.lines("tle/tle_set.csv").dropFirst().map { line in
            let f = line.components(separatedBy: ",")
            return (f[0], Int(f[1]), TleData(name: f[2], constellation: f[0], line1: f[3], line2: f[4]))
        }
    }

    func testPositionsAndAnglesMatchTheReference() throws {
        var orbits: [Int: Sgp4DeepSpace] = [:]
        for set in try elementSets() {
            let orbit = try XCTUnwrap(set.tle.orbit, set.tle.name)
            orbits[orbit.catalogNumber] = orbit
        }
        let cases = try Fixtures.lines("tle/tle_cases.csv").dropFirst()
        XCTAssertEqual(cases.count, 378)
        for line in cases {
            let f = line.components(separatedBy: ",").compactMap(Double.init)
            let orbit = try XCTUnwrap(orbits[Int(f[0])])
            let date = Date(timeIntervalSince1970: f[1] / 1000)
            let r = try XCTUnwrap(orbit.position(at: date))
            XCTAssertEqual(r.x, f[5], accuracy: 0.01, line)
            XCTAssertEqual(r.y, f[6], accuracy: 0.01, line)
            XCTAssertEqual(r.z, f[7], accuracy: 0.01, line)
            let look = try XCTUnwrap(orbit.lookAngles(at: date, latitude: f[2], longitude: f[3], heightM: f[4]))
            XCTAssertEqual(look.elevation, f[9], accuracy: 1e-4, line)
            XCTAssertLessThan(abs(remainder(look.azimuth - f[8], 360)) * cos(f[9] * .pi / 180), 1e-4, line)
        }
    }

    func testNumbersAreTheOnesReceiversUse() throws {
        for set in try elementSets() { XCTAssertEqual(set.tle.number, set.number, set.tle.name) }
        XCTAssertNil(GnssSatelliteNumbers.number(name: "GSAT0999 (GALILEO 99)", constellation: "GALILEO"))
    }

    func testDamagedOrForeignElementSetsAreRefused() throws {
        let tle = try elementSets()[0].tle
        XCTAssertNil(Sgp4DeepSpace(line1: tle.line1, line2: tle.line2.replacingOccurrences(of: "56.9", with: "57.9")))
        XCTAssertNil(Sgp4DeepSpace(line1: tle.line1, line2: try elementSets()[1].tle.line2))
        XCTAssertNil(Sgp4DeepSpace(line1: "", line2: ""))
        // The International Space Station: a near-Earth orbit, outside this model
        XCTAssertNil(Sgp4DeepSpace(line1: "1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927",
                                   line2: "2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537"))
    }

    /// The whole sky for one place and time, and nothing at all without element sets.
    func testSkyplotShowsEverySatelliteAboveTheMask() throws {
        let sets = try elementSets()
        let numbered = Set(sets.filter { $0.number != nil }.compactMap { $0.tle.orbit?.catalogNumber })
        var rows: [[Double]] = []
        for line in try Fixtures.lines("tle/tle_cases.csv").dropFirst() {
            let f = line.components(separatedBy: ",").compactMap(Double.init)
            if f[2] == -35, f[9] >= 10, numbered.contains(Int(f[0])) { rows.append(f) }
        }
        let place = CLLocationCoordinate2D(latitude: -35, longitude: -60)
        let sky = Sgp4OrbitPropagator.propagateToSkyplot(tles: sets.map(\.tle), at: Date(timeIntervalSince1970: rows[0][1] / 1000), observerLocation: place)
        XCTAssertEqual(sky.count, rows.count)
        XCTAssertGreaterThan(sky.count, 24)
        XCTAssertFalse(sky.contains { $0.isGalileo && $0.usedInFix && GnssSatelliteNumbers.galileoOutOfService.contains($0.svid) })
        XCTAssertTrue(Sgp4OrbitPropagator.propagateToSkyplot(tles: [], at: Date(), observerLocation: place).isEmpty)
    }

    private func satellite(_ n: Int, _ elevation: Double, _ azimuth: Double) -> SatelliteInfo {
        SatelliteInfo(id: "Galileo_\(n)", svid: n, elevation: elevation, azimuth: azimuth, cno: 40, cnoSecondary: 0, isGalileo: true,
                      constellation: .galileo, usedInFix: true, hasInav: true, trackedBands: ["E1"])
    }

    /// One satellite overhead and three on the horizon, 120 degrees apart: HDOP = sqrt(4/3), VDOP = sqrt(4/3) by hand.
    func testDopOfAKnownGeometry() throws {
        let sky = [satellite(1, 90, 0), satellite(2, 0, 0), satellite(3, 0, 120), satellite(4, 0, 240)]
        let dop = try XCTUnwrap(Sgp4OrbitPropagator.dop(sky))
        XCTAssertEqual(dop.hdop, (4.0 / 3).squareRoot(), accuracy: 1e-9)
        XCTAssertEqual(dop.vdop, (4.0 / 3).squareRoot(), accuracy: 1e-9)
        XCTAssertEqual(dop.pdop, (8.0 / 3).squareRoot(), accuracy: 1e-9)
        XCTAssertNil(Sgp4OrbitPropagator.dop(Array(sky.prefix(3))))
        // All at one elevation: height and clock cannot be told apart
        XCTAssertNil(Sgp4OrbitPropagator.dop((0..<6).map { satellite($0, 45, Double($0) * 60) }))
    }

    /// The DOP and error shown come from the predicted geometry or from the receiver, and never outlive their source.
    func testPrecisionMetricsAreNeverMadeUp() throws {
        let directory = try Fixtures.temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let vm = GnssViewModel(sessionLog: SessionLogWriter(directory: directory, appLabel: "TRISAT Test"))
        func shown() -> [String] { [vm.hdopValue, vm.vdopValue, vm.pdopValue, vm.gstRmsError] }
        let nothing = ["--", "--", "--", "--"]

        vm.tleDownloader.parsedTles = []
        vm.updateSatellites()
        XCTAssertEqual(shown(), nothing)
        XCTAssertEqual(vm.dopQualityLabel, "NO DATA")

        // Orbits near their epoch, whatever the date of the test
        vm.tleDownloader.parsedTles = try elementSets().map(\.tle)
        vm.updateSatellites()
        let dop = try XCTUnwrap(Sgp4OrbitPropagator.dop(vm.displayedSatellites.filter { $0.usedInFix }))
        XCTAssertEqual(shown(), [dop.hdop, dop.vdop, dop.pdop].map { String(format: "%.2f", $0) } + ["--"])
        XCTAssertTrue(vm.dopQualityLabel.hasPrefix("PREDICTED"))

        vm.selectedMode = 1
        XCTAssertEqual(shown(), nothing)
        vm.parseGsaSentence("$GNGSA,A,3,02,07,11,,,,,,,,,,6.20,3.10,5.37,3*00")
        vm.parseGstSentence("$GNGST,120000.00,12,,,,0.30,0.40,0.90*00")
        XCTAssertEqual(shown(), ["3.10", "5.37", "6.20", "±12.00 m"])
        XCTAssertEqual(vm.dopQualityLabel, "MODERATE")

        // A simulated attack leaves nothing behind
        vm.simulatedThreatMode = .jamming
        vm.updateSatellites()
        XCTAssertEqual(vm.dopQualityLabel, "DEGRADED GEOMETRY")
        vm.simulatedThreatMode = .nominal
        vm.updateSatellites()
        XCTAssertEqual(shown(), nothing)

        // From the predicted sky to a receiver that sends no GSA: no predicted value remains
        vm.selectedMode = 2
        vm.updateSatellites()
        XCTAssertTrue(vm.dopQualityLabel.hasPrefix("PREDICTED"))
        vm.parseGgaSentence("$GNGGA,120000.00,3000.000,N,04000.000,E,1,08,1.40,500.0,M,0.0,M,,*00")
        XCTAssertEqual(shown(), ["1.40", "--", "--", "--"])
    }

    /// The threat cards say what was checked: nothing is "clear" without data, and a simulation is never an alert.
    func testThreatCardsNameOnlyTheChecksMade() throws {
        let directory = try Fixtures.temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let vm = GnssViewModel(sessionLog: SessionLogWriter(directory: directory, appLabel: "TRISAT Test"))
        func tones() -> [ThreatFinding.Tone] {
            [ThreatFinding.jamming(vm, rf: .off, rfDetail: ""), .spoofing(vm), .meaconing(vm)].map(\.tone)
        }
        func overall() -> ThreatFinding { .overall([.spoofing(vm), .jamming(vm, rf: .off, rfDetail: ""), .meaconing(vm)]) }

        vm.selectedMode = 2 // predicted sky
        XCTAssertEqual(tones(), [.notChecked, .notChecked, .notChecked])
        vm.selectedMode = 1 // receiver chosen, nothing received
        XCTAssertEqual(tones(), [.notChecked, .notChecked, .notChecked])
        XCTAssertEqual(overall().status, "NOT CHECKED")

        // Good signals, no OSNMA and no time: only the levels were checked
        vm.displayedSatellites = (1...6).map { satellite($0, 45, Double($0) * 60) }
        XCTAssertEqual(tones(), [.clear, .notChecked, .notChecked])
        XCTAssertEqual(overall().status, "NO ALERTS, NOT ALL CHECKED")

        vm.gstClockDifferenceSeconds = 0.4
        vm.osnmaLiveSummary.status = .authenticated
        vm.osnmaLiveSummary.verifiedTags = 12
        XCTAssertEqual(tones(), [.clear, .clear, .clear])
        XCTAssertEqual(overall().status, "NO ALERTS")

        vm.gstClockDifferenceSeconds = 8
        XCTAssertEqual(tones(), [.clear, .caution, .caution])
        vm.osnmaLiveSummary.failedTags = 1
        XCTAssertEqual(ThreatFinding.spoofing(vm).tone, .alert)
        XCTAssertEqual(overall().status, "OSNMA CHECK FAILED")
        XCTAssertEqual(ThreatFinding.jamming(vm, rf: .interference, rfDetail: "").tone, .alert)

        // A simulated attack does not hide a real failure
        vm.simulatedThreatMode = .spoofing
        XCTAssertEqual(overall().status, "OSNMA CHECK FAILED")

        vm.osnmaLiveSummary = OsnmaLiveSummary()
        vm.gstClockDifferenceSeconds = nil
        for mode in [SimulatedThreatMode.jamming, .spoofing, .meaconing] {
            vm.simulatedThreatMode = mode
            XCTAssertEqual(overall().tone, .simulated)
            XCTAssertTrue(overall().status.hasPrefix("SIMULATED"))
        }
        vm.simulatedThreatMode = .nominal
        vm.isSimulatedTelemetry = true
        XCTAssertEqual(tones(), [.simulated, .simulated, .simulated])
    }

    /// A phone set by the network and a real receiver agree well inside the limit of the clock check.
    func testClockCheckAcceptsARealCapture() throws {
        let differences = try Fixtures.phoneCapture("osnma/s22_zedf9p_e1b_inav_slowmac.csv").compactMap { sample in
            sample.page.decodedGst.map { abs(Double($0.totalSeconds - GstTime.fromUtc(sample.at).totalSeconds)) }
        }
        XCTAssertGreaterThan(differences.count, 20)
        XCTAssertLessThan(try XCTUnwrap(differences.max()), ThreatFinding.maxClockDifference)
    }

    func testParserReadsCelestrakTextAndDropsBadSets() throws {
        let sets = try elementSets().filter { $0.constellation == "GALILEO" }.map(\.tle)
        var text = sets.map { "\($0.name)  \r\n\($0.line1)\r\n\($0.line2)" }.joined(separator: "\r\n")
        XCTAssertEqual(TleDownloader.parse(text, constellation: "GALILEO").map(\.number), sets.map(\.number))
        text = text.replacingOccurrences(of: sets[0].line1, with: String(sets[0].line1.dropLast()) + "x")
        XCTAssertEqual(TleDownloader.parse(text, constellation: "GALILEO").count, sets.count - 1)
        XCTAssertTrue(TleDownloader.parse("GP data has not updated since your last successful download", constellation: "GALILEO").isEmpty)
    }
}
