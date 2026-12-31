import CoreVideo
import XCTest
@testable import CapacitorTwilioVideoPlugin

class CapacitorTwilioVideoTests: XCTestCase {
    private let validToken =
        "eyJhbGciOiJub25lIn0.eyJleHAiOjQxMDI0NDQ4MDAsImdyYW50cyI6eyJpZGVudGl0eSI6InRlc3QifX0.x"
    private let expiredToken =
        "eyJhbGciOiJub25lIn0.eyJleHAiOjEsImdyYW50cyI6eyJpZGVudGl0eSI6InRlc3QifX0.x"

    func testEcho() {
        let implementation = CapacitorTwilioVideo()
        let value = "Hello, World!"
        let result = implementation.echo(value)

        XCTAssertEqual(value, result)
    }

    func testTokenValidationAcceptsFutureExpiration() {
        let implementation = CapacitorTwilioVideo()
        XCTAssertTrue(implementation.isTokenValid(validToken))
    }

    func testTokenValidationRejectsExpiredToken() {
        let implementation = CapacitorTwilioVideo()
        XCTAssertFalse(implementation.isTokenValid(expiredToken))
    }

    func testExtractIdentityFromGrant() {
        let implementation = CapacitorTwilioVideo()
        XCTAssertEqual(implementation.extractIdentity(from: validToken), "test")
    }

    func testSurfaceBridgeNormalizationAndIdentifiers() {
        XCTAssertEqual(TwilioVideoSurfaceBridge.normalizeTrackType("local"), "local")
        XCTAssertEqual(TwilioVideoSurfaceBridge.normalizeTrackType(" LOCAL "), "local")
        XCTAssertEqual(TwilioVideoSurfaceBridge.normalizeTrackType("remote"), "remote")
        XCTAssertEqual(TwilioVideoSurfaceBridge.normalizeTrackType(nil), "remote")
        XCTAssertNil(TwilioVideoSurfaceBridge.normalizeParticipantSid("   "))
        XCTAssertEqual(TwilioVideoSurfaceBridge.normalizeParticipantSid(" PA123 "), "PA123")

        let producer = TwilioVideoSurfaceProducer()
        XCTAssertEqual(producer.producerType, "twilio-video")
        XCTAssertTrue(producer.allowsDynamicBufferSize)
        XCTAssertEqual(TwilioVideoViewProvider.shared.viewType, "twilio-video-view")
    }

    func testMirrorDefaultFollowsTrackTypeUnlessOverridden() {
        let unset = TwilioVideoSurfaceBridge.parseMirrorOverride("  ")
        XCTAssertNil(unset)
        XCTAssertTrue(TwilioVideoSurfaceBridge.resolveMirror(unset, trackType: "local"))
        XCTAssertFalse(TwilioVideoSurfaceBridge.resolveMirror(unset, trackType: "remote"))
        let explicit = TwilioVideoSurfaceBridge.parseMirrorOverride(" TRUE ")
        XCTAssertTrue(TwilioVideoSurfaceBridge.resolveMirror(explicit, trackType: "remote"))
        let disabled = TwilioVideoSurfaceBridge.parseMirrorOverride("false")
        XCTAssertFalse(TwilioVideoSurfaceBridge.resolveMirror(disabled, trackType: "local"))
    }

    func testResizeModeTargetRects() {
        let frame = CGSize(width: 1920, height: 1080)
        let square = CGSize(width: 720, height: 720)
        XCTAssertEqual(
            TwilioVideoResizeMode(option: "contain").targetRect(frame: frame, output: square),
            CGRect(x: 0, y: 157, width: 720, height: 405)
        )
        XCTAssertEqual(
            TwilioVideoResizeMode(option: nil).targetRect(frame: frame, output: square),
            CGRect(x: -280, y: 0, width: 1280, height: 720)
        )
        XCTAssertEqual(
            TwilioVideoResizeMode(option: "fill").targetRect(frame: frame, output: square),
            CGRect(origin: .zero, size: square)
        )
    }

    func testFrameProcessorRotatesMirrorsAndLetterboxes() throws {
        // Only the top-left quadrant of the 128x64 source is bright.
        let source = try makeTopLeftMarkedBuffer(width: 128, height: 64)
        let processor = TwilioVideoFrameProcessor()

        func brightCorners(turns: Int, mirror: Bool, width: Int, height: Int) throws -> [Bool] {
            let layout = TwilioVideoFrameLayout(
                quarterTurns: turns, mirror: mirror, resizeMode: .contain, width: width, height: height
            )
            let output = try XCTUnwrap(processor.process(source, layout: layout))
            XCTAssertEqual(CVPixelBufferGetWidth(output), width)
            XCTAssertEqual(CVPixelBufferGetHeight(output), height)
            // Top-left, top-right, bottom-left, bottom-right.
            return [(8, 8), (width - 9, 8), (8, height - 9), (width - 9, height - 9)].map {
                bluePixel(output, column: $0.0, row: $0.1) > 128
            }
        }

        XCTAssertEqual(try brightCorners(turns: 0, mirror: false, width: 128, height: 64), [true, false, false, false])
        XCTAssertEqual(try brightCorners(turns: 0, mirror: true, width: 128, height: 64), [false, true, false, false])
        XCTAssertEqual(try brightCorners(turns: 1, mirror: false, width: 64, height: 128), [false, true, false, false])
        XCTAssertEqual(try brightCorners(turns: 2, mirror: false, width: 128, height: 64), [false, false, false, true])
        XCTAssertEqual(try brightCorners(turns: 3, mirror: false, width: 64, height: 128), [false, false, true, false])
        // Square output: the corners fall into the black bands.
        XCTAssertEqual(try brightCorners(turns: 0, mirror: false, width: 128, height: 128), [false, false, false, false])
        let square = TwilioVideoFrameLayout(quarterTurns: 0, mirror: false, resizeMode: .contain, width: 128, height: 128)
        let letterboxed = try XCTUnwrap(processor.process(source, layout: square))
        XCTAssertGreaterThan(bluePixel(letterboxed, column: 8, row: 40), 128)
        XCTAssertLessThan(bluePixel(letterboxed, column: 8, row: 88), 128)
    }

    func testBlackFrameIsOpaqueBlack() throws {
        let output = try XCTUnwrap(TwilioVideoFrameProcessor().makeBlackFrame(width: 128, height: 64))
        XCTAssertEqual(CVPixelBufferGetWidth(output), 128)
        XCTAssertEqual(CVPixelBufferGetHeight(output), 64)
        XCTAssertEqual(bluePixel(output, column: 64, row: 32), 0)
    }

    private func makeTopLeftMarkedBuffer(width: Int, height: Int) throws -> CVPixelBuffer {
        var created: CVPixelBuffer?
        CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, nil, &created)
        let buffer = try XCTUnwrap(created)
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        let bytes = try XCTUnwrap(CVPixelBufferGetBaseAddress(buffer)).assumingMemoryBound(to: UInt8.self)
        let bytesPerRow = CVPixelBufferGetBytesPerRow(buffer)
        for row in 0..<height {
            for column in 0..<width {
                let value: UInt8 = row < height / 2 && column < width / 2 ? 255 : 0
                let offset = row * bytesPerRow + column * 4
                bytes[offset] = value
                bytes[offset + 1] = value
                bytes[offset + 2] = value
                bytes[offset + 3] = 255
            }
        }
        return buffer
    }

    private func bluePixel(_ buffer: CVPixelBuffer, column: Int, row: Int) -> UInt8 {
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else {
            return 0
        }
        return base.load(fromByteOffset: row * CVPixelBufferGetBytesPerRow(buffer) + column * 4, as: UInt8.self)
    }
}
