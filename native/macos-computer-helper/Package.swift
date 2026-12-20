// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "OviAgentComputerHelper",
    platforms: [.macOS(.v13)],
    products: [
        .library(name: "OviAgentComputerCore", targets: ["OviAgentComputerCore"]),
        .executable(name: "ovi-agent-computer-helper", targets: ["OviAgentComputerHelper"]),
    ],
    targets: [
        .target(name: "OviAgentComputerCore"),
        .executableTarget(name: "OviAgentComputerHelper", dependencies: ["OviAgentComputerCore"]),
        .testTarget(name: "OviAgentComputerCoreTests", dependencies: ["OviAgentComputerCore"]),
    ]
)

