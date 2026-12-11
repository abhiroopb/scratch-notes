// swift-tools-version:5.9
import PackageDescription

// The notes, tags, dates, backup file and AI calls of Scratch, with no UI, so they build and test on Linux as well as
// on iOS. The SwiftUI app in ../Scratch uses this package.
let package = Package(
    name: "ScratchKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "ScratchKit", targets: ["ScratchKit"])],
    targets: [
        .target(name: "ScratchKit"),
        .testTarget(name: "ScratchKitTests", dependencies: ["ScratchKit"]),
    ]
)
