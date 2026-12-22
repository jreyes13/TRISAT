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

    func testParserReadsCelestrakTextAndDropsBadSets() throws {
        let sets = try elementSets().filter { $0.constellation == "GALILEO" }.map(\.tle)
        var text = sets.map { "\($0.name)  \r\n\($0.line1)\r\n\($0.line2)" }.joined(separator: "\r\n")
        XCTAssertEqual(TleDownloader.parse(text, constellation: "GALILEO").map(\.number), sets.map(\.number))
        text = text.replacingOccurrences(of: sets[0].line1, with: String(sets[0].line1.dropLast()) + "x")
        XCTAssertEqual(TleDownloader.parse(text, constellation: "GALILEO").count, sets.count - 1)
        XCTAssertTrue(TleDownloader.parse("GP data has not updated since your last successful download", constellation: "GALILEO").isEmpty)
    }
}
