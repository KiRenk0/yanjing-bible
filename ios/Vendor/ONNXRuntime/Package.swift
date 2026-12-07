// swift-tools-version: 5.6
import PackageDescription

let package = Package(
    name: "onnxruntime",
    platforms: [.iOS(.v13), .macOS(.v11)],
    products: [
        .library(name: "onnxruntime", type: .static, targets: ["OnnxRuntimeBindings"]),
    ],
    targets: [
        .binaryTarget(
            name: "onnxruntime",
            path: "build/onnxruntime.xcframework.zip"
        ),
        .target(
            name: "OnnxRuntimeBindings",
            dependencies: ["onnxruntime"],
            path: "objectivec",
            cxxSettings: [.define("SPM_BUILD")]
        ),
    ],
    cxxLanguageStandard: .cxx17
)
