// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "CapgoCapacitorTwilioVideo",
    platforms: [.iOS(.v16)],
    products: [
        .library(
            name: "CapgoCapacitorTwilioVideo",
            targets: ["CapacitorTwilioVideoPlugin"])
    ],
    dependencies: [
        .package(url: "https://github.com/ionic-team/capacitor.git", from: "9.0.0"),
        .package(url: "https://github.com/twilio/twilio-video-ios", from: "5.11.3"),
        .package(url: "https://github.com/Cap-go/capacitor-native-surface.git", from: "9.0.0")
    ],
    targets: [
        .target(
            name: "CapacitorTwilioVideoPlugin",
            dependencies: [
                .product(name: "Capacitor", package: "capacitor"),
                .product(name: "TwilioVideo", package: "twilio-video-ios"),
                .product(name: "CapgoNativeSurfaceCore", package: "capacitor-native-surface")
            ],
            path: "ios/Sources/CapacitorTwilioVideoPlugin"),
        .testTarget(
            name: "CapacitorTwilioVideoPluginTests",
            dependencies: ["CapacitorTwilioVideoPlugin"],
            path: "ios/Tests/CapacitorTwilioVideoPluginTests")
    ]
)
