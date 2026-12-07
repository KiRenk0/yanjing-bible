# ONNX Runtime 1.19.2 for iOS

The `objectivec` inference bindings and MIT license come from Microsoft’s `onnxruntime-swift-package-manager` revision `bbc428e168a0374eb7d0503cdb7c73fdc1d99751`, recorded in the v1.8.0 release’s Xcode package lockfile. `scripts/prepare-ios-runtime.py` extracts the matching iOS XCFramework from Microsoft’s signed `Microsoft.ML.OnnxRuntime` 1.19.2 NuGet package. It verifies the NuGet package’s published SHA-512 and pins the extracted archive’s SHA-256.
