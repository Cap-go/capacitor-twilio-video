import CapgoNativeSurfaceCore
import CoreMedia
import CoreVideo
import TwilioVideo
import XCTest
@testable import CapacitorTwilioVideoPlugin

final class TwilioVideoSurfaceProducerTests: XCTestCase {
    func testObserverPausedDuringResolveCannotAttachAfterSetTrack() throws {
        let first = FakeTrack()
        let second = FakeTrack()
        let resolvedFirst = DispatchSemaphore(value: 0)
        let resumeFirst = DispatchSemaphore(value: 0)
        let pauseOnce = Flag()
        let producer = TwilioVideoSurfaceProducer { _, sid in
            if sid == "B" {
                return second
            }
            // Pause the first resolution between reading the selector and replacing the renderer.
            if pauseOnce.setIfUnset() {
                resolvedFirst.signal()
                resumeFirst.wait()
            }
            return first
        }
        let sink = FakeSink()

        let started = expectation(description: "start finished")
        DispatchQueue.global().async {
            try? producer.start(config: Self.config(participant: "A"), sink: sink)
            started.fulfill()
        }
        XCTAssertEqual(resolvedFirst.wait(timeout: .now() + 5), .success)

        let switched = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            _ = producer.handleCommand("setTrack", payload: ["participantSid": "B"])
            switched.signal()
        }
        XCTAssertEqual(switched.wait(timeout: .now() + 0.3), .timedOut, "setTrack must wait for the transition")

        resumeFirst.signal()
        wait(for: [started], timeout: 5)
        XCTAssertEqual(switched.wait(timeout: .now() + 5), .success)

        XCTAssertEqual(first.renderers.count, 0)
        XCTAssertEqual(second.renderers.count, 1)
        producer.stop()
        XCTAssertEqual(second.renderers.count, 0)
    }

    func testConcurrentTransitionsLeaveAtMostOneRenderer() throws {
        let tracks = ["A": FakeTrack(), "B": FakeTrack()]
        let producer = TwilioVideoSurfaceProducer { _, sid in sid.flatMap { tracks[$0] } }
        let sink = FakeSink()
        try producer.start(config: Self.config(participant: "A"), sink: sink)

        DispatchQueue.concurrentPerform(iterations: 400) { index in
            _ = producer.handleCommand("setTrack", payload: ["participantSid": index % 2 == 0 ? "A" : "B"])
        }
        XCTAssertEqual(tracks.values.reduce(0) { $0 + $1.renderers.count }, 1)

        DispatchQueue.concurrentPerform(iterations: 50) { index in
            if index == 25 {
                producer.stop()
            } else {
                _ = producer.handleCommand("setTrack", payload: ["participantSid": index % 2 == 0 ? "A" : "B"])
            }
        }
        XCTAssertEqual(tracks.values.reduce(0) { $0 + $1.renderers.count }, 0)
    }

    func testSizeResetsOnTrackChangeAndLateFramesAreIgnored() throws {
        let tracks = ["A": FakeTrack(), "B": FakeTrack()]
        let producer = TwilioVideoSurfaceProducer { _, sid in sid.flatMap { tracks[$0] } }
        let sink = FakeSink()
        try producer.start(config: Self.config(participant: "A"), sink: sink)

        let staleRenderer = try XCTUnwrap(tracks["A"]?.renderers.first)
        staleRenderer.renderFrame(try makeFrame(width: 128, height: 64))
        assertSize(producer.handleCommand("getState", payload: [:]), width: 128, height: 64)
        XCTAssertEqual(sink.pushedFrames, 1)

        assertSize(producer.handleCommand("setTrack", payload: ["participantSid": "B"]), width: 0, height: 0)
        staleRenderer.renderFrame(try makeFrame(width: 128, height: 64))
        assertSize(producer.handleCommand("getState", payload: [:]), width: 0, height: 0)
        XCTAssertEqual(sink.pushedFrames, 1)

        let currentRenderer = try XCTUnwrap(tracks["B"]?.renderers.first)
        currentRenderer.renderFrame(try makeFrame(width: 64, height: 96))
        assertSize(producer.handleCommand("getState", payload: [:]), width: 64, height: 96)
        XCTAssertEqual(sink.pushedFrames, 2)

        let detached = producer.handleCommand("setTrack", payload: ["participantSid": "missing"])
        assertSize(detached, width: 0, height: 0)
        XCTAssertEqual(detached?["attached"] as? Bool, false)
        // Detaching to no track clears the canvas once, and late frames cannot bring the picture back.
        XCTAssertEqual(sink.pushedFrames, 3)
        currentRenderer.renderFrame(try makeFrame(width: 64, height: 96))
        XCTAssertEqual(sink.pushedFrames, 3)
        producer.stop()
    }

    private static func config(participant: String) -> NativeSurfaceConfig {
        NativeSurfaceConfig(surfaceId: "test", width: 128, height: 64, options: ["participantSid": participant])
    }

    private func assertSize(_ state: [String: Any]?, width: Int, height: Int, line: UInt = #line) {
        XCTAssertEqual(state?["width"] as? Int, width, line: line)
        XCTAssertEqual(state?["height"] as? Int, height, line: line)
    }

    private func makeFrame(width: Int, height: Int) throws -> VideoFrame {
        var buffer: CVPixelBuffer?
        CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, nil, &buffer)
        return try XCTUnwrap(
            VideoFrame(timestamp: CMTime(value: 1, timescale: 30), buffer: try XCTUnwrap(buffer), orientation: .up)
        )
    }
}

private final class FakeTrack: TwilioVideoRenderableTrack {
    private let lock = NSLock()
    private var attached: [VideoRenderer] = []

    var renderers: [VideoRenderer] {
        lock.lock()
        defer { lock.unlock() }
        return attached
    }

    func addRenderer(_ renderer: VideoRenderer) {
        lock.lock()
        attached.append(renderer)
        lock.unlock()
    }

    func removeRenderer(_ renderer: VideoRenderer) {
        lock.lock()
        attached.removeAll { $0 === renderer }
        lock.unlock()
    }
}

private final class FakeSink: NativeSurfaceSink {
    private(set) var pushedFrames = 0

    func pushPixelBuffer(_ pixelBuffer: CVPixelBuffer, presentationTimeMs: Double) {
        pushedFrames += 1
    }

    func requestKeyFrame() {}
}

private final class Flag {
    private let lock = NSLock()
    private var isSet = false

    func setIfUnset() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let wasUnset = !isSet
        isSet = true
        return wasUnset
    }
}
