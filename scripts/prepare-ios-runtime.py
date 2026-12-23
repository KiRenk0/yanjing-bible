"""Extract the pinned iOS runtime archive from Microsoft's NuGet package."""

import base64
import hashlib
from pathlib import Path
import shutil
import tempfile
import time
from urllib.request import urlopen
from zipfile import ZipFile


PACKAGE_URL = (
    "https://api.nuget.org/v3-flatcontainer/microsoft.ml.onnxruntime/1.19.2/"
    "microsoft.ml.onnxruntime.1.19.2.nupkg"
)
PACKAGE_SHA512 = "aDzUYFe+9m2OyjLXEyQfLw3kMGB0CUWSuTSIaNGOuymyG5u12UZqnSdCK1IWP4ygLz6x9PFtIXQPcE0sgFj25A=="
FRAMEWORK_SHA256 = "15975a75786db902718460d855e21e5d959fb9e179f9cd5dff9af6c7e713cb83"
ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "ios/Vendor/ONNXRuntime/build/onnxruntime.xcframework.zip"


def download(target, attempts=4):
    """Retry a dropped or stalled connection. The caller still checks the pinned hash."""
    for attempt in range(1, attempts + 1):
        try:
            with urlopen(PACKAGE_URL, timeout=60) as response, target.open("wb") as local:
                shutil.copyfileobj(response, local)
                expected = response.headers.get("Content-Length")
                if expected and local.tell() != int(expected):
                    raise OSError(f"incomplete download: {local.tell()} of {expected} bytes")
            return
        except OSError as error:
            if attempt == attempts:
                raise
            print(f"Download attempt {attempt} failed ({error}); retrying", flush=True)
            time.sleep(10 * attempt)


def main():
    if OUTPUT.is_file() and hashlib.sha256(OUTPUT.read_bytes()).hexdigest() == FRAMEWORK_SHA256:
        print("Verified cached ONNX Runtime 1.19.2 iOS XCFramework")
        return

    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUTPUT.parent) as temp_dir:
        package = Path(temp_dir) / "onnxruntime.nupkg"
        download(package)
        digest = hashlib.sha512(package.read_bytes()).digest()
        if base64.b64encode(digest).decode("ascii") != PACKAGE_SHA512:
            raise ValueError("ONNX Runtime NuGet package SHA-512 mismatch")

        with ZipFile(package) as archive:
            framework = archive.read(f"runtimes/ios/native/{OUTPUT.name}")
        if hashlib.sha256(framework).hexdigest() != FRAMEWORK_SHA256:
            raise ValueError("ONNX Runtime iOS XCFramework SHA-256 mismatch")

        staged = Path(temp_dir) / OUTPUT.name
        staged.write_bytes(framework)
        staged.replace(OUTPUT)
    print("Prepared verified ONNX Runtime 1.19.2 iOS XCFramework")


if __name__ == "__main__":
    main()
