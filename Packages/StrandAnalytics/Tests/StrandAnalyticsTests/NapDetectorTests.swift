import XCTest
import WhoopProtocol
@testable import StrandAnalytics

/// Fork (DX23876): the nap detector moved from Android's Kotlin into the core keeps its tri-state verdict.
final class NapDetectorTests: XCTestCase {
    private func nap(_ start: Int, _ end: Int, hr: Int? = 63) -> NapDetector.Candidate {
        .init(start: start, end: end, meanHr: hr, confidence: 0.8)
    }

    func testReviewCollapsesSuccessiveExtensionsAndKeepsWholeSpanHeartRate() {
        let candidates = [nap(1_000, 5_800), nap(1_000, 4_780), nap(1_000, 3_760), nap(1_000, 2_800)]
        XCTAssertEqual(NapDetector.reconcileReview(Array(candidates.reversed()), dismissedIds: [], recordedSleep: []),
                       [candidates[0]])
    }

    func testReviewMergesAcrossFiveMinuteGapsAndKeepsDistinctNaps() {
        let candidates = [nap(1_000, 2_200), nap(4_000, 5_000), nap(2_500, 3_700), nap(5_301, 6_000)]
        XCTAssertEqual(NapDetector.reconcileReview(candidates, dismissedIds: [], recordedSleep: []),
                       [nap(5_301, 6_000), nap(1_000, 5_000, hr: nil)])
    }

    func testReviewClearsSleepOverlapsAndDismissedExtensions() {
        let candidates = [nap(1_000, 2_200), nap(2_400, 3_000), nap(6_000, 7_500), nap(9_000, 10_000)]
        let sleep: [NapDetector.ReviewSpan] = [.init(start: 2_200, end: 2_400), .init(start: 9_950, end: 12_000)]
        XCTAssertEqual(NapDetector.reconcileReview(candidates, dismissedIds: ["6000|7000"], recordedSleep: sleep),
                       [nap(2_400, 3_000), nap(1_000, 2_200)])
    }

    private let on = NapDetector.Config(enabled: true)

    /// A still wrist every 30 s for `minutes`, starting at `t0`.
    private func still(_ t0: Int, minutes: Int) -> [GravitySample] {
        (0..<(minutes * 2)).map { GravitySample(ts: t0 + $0 * 30, x: 0, y: 0, z: 1) }
    }

    func testAQuietSettledStretchIsANap() {
        let g = still(1_000, minutes: 40)
        let hr = (0..<80).map { HRSample(ts: 1_000 + $0 * 30, bpm: 52) }
        let d = NapDetector.evaluate(gravity: g, hr: hr, restingHr: 55, config: on)
        XCTAssertEqual(d.verdict, .nap)
        XCTAssertEqual(d.candidate?.meanHr, 52)
        XCTAssertGreaterThan(d.candidate?.confidence ?? 0, 0.4)
    }

    func testAnElevatedHeartRateMeansAwake() {
        let g = still(1_000, minutes: 40)
        let hr = (0..<80).map { HRSample(ts: 1_000 + $0 * 30, bpm: 80) }
        XCTAssertEqual(NapDetector.evaluate(gravity: g, hr: hr, restingHr: 55, config: on).verdict, .none)
    }

    func testTooShortIsNoneTooLongIsInconclusiveAndSparseCannotTell() {
        XCTAssertEqual(NapDetector.evaluate(gravity: still(0, minutes: 12), hr: [], restingHr: nil, config: on).verdict, .none)
        XCTAssertEqual(NapDetector.evaluate(gravity: still(0, minutes: 120), hr: [], restingHr: nil, config: on).verdict,
                       .inconclusive)
        let sparse = (0..<25).map { GravitySample(ts: $0 * 600, x: 0, y: 0, z: 1) }
        XCTAssertEqual(NapDetector.evaluate(gravity: sparse, hr: [], restingHr: nil, config: on).verdict, .inconclusive)
        XCTAssertEqual(NapDetector.evaluate(gravity: still(0, minutes: 40), hr: [], restingHr: nil,
                                            config: NapDetector.Config()).verdict, .inconclusive)
    }

    func testAnUnknownRestingBandCapsTheConfidence() {
        let d = NapDetector.evaluate(gravity: still(0, minutes: 90), hr: [], restingHr: nil, config: on)
        XCTAssertEqual(d.verdict, .nap)
        XCTAssertEqual(d.candidate?.confidence ?? 1, 0.7, accuracy: 1e-9)
    }
}
