import XCTest
@testable import TRISAT

final class SessionLogWriterTests: XCTestCase {
    /// The last reference can go while lines are still queued, so the writer may be released on its own queue. That
    /// aborted the app, and the lines still queued were lost.
    func testReleasingTheWriterWithLinesQueuedClosesTheCompleteLog() throws {
        let directory = try Fixtures.temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        var files: [URL] = []
        for i in 0..<300 {
            let log = SessionLogWriter(directory: directory, start: Date(timeIntervalSince1970: Double(i)))
            for line in 1...(i % 20 + 1) { log.write("SYS", "line \(line)") }
            files.append(log.fileURL)
        }
        let deadline = Date().addingTimeInterval(10)
        for (i, file) in files.enumerated() {
            var text = ""
            repeat {
                text = try String(contentsOf: file, encoding: .utf8)
                if text.contains("# session closed") { break }
                usleep(2_000)
            } while Date() < deadline
            XCTAssertEqual(text.components(separatedBy: "[SYS] line ").count - 1, i % 20 + 1, file.lastPathComponent)
            XCTAssertEqual(text.components(separatedBy: "# session closed").count - 1, 1, file.lastPathComponent)
        }
    }
}
