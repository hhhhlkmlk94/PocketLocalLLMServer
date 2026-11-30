#!/usr/bin/env bash
# Validates staged native shared libraries, Hexagon DSP skels, and 16KB ELF alignment.
set -euo pipefail

PROJECT_ROOT="${1:-$(cd "$(dirname "$0")/../.." && pwd)}"
JNI_DIR="$PROJECT_ROOT/app/src/main/jniLibs/arm64-v8a"
DSP_DIR="$PROJECT_ROOT/app/src/main/assets/hexagon"

[ -d "$JNI_DIR" ] || { echo "error: missing $JNI_DIR"; exit 1; }
[ -d "$DSP_DIR" ] || { echo "error: missing $DSP_DIR"; exit 1; }

required_jni=(
    libprobe_jni.so
    libllama_srv_jni.so
    libbmoe_srv_jni.so
    libggml.so
    libggml-base.so
    libllama.so
    libggml-hexagon.so
    libggml-opencl.so
    libggml-vulkan.so
    libc++_shared.so
)

for lib in "${required_jni[@]}"; do
    [ -f "$JNI_DIR/$lib" ] || { echo "error: missing required JNI lib $lib"; exit 1; }
done

cpu_variants="$(find "$JNI_DIR" -maxdepth 1 -name 'libggml-cpu-*.so' | wc -l)"
[ "$cpu_variants" -ge 2 ] || {
    echo "error: expected >= 2 libggml-cpu-* variants, found $cpu_variants"
    exit 1
}

if [ -e "$JNI_DIR/libOpenCL.so" ]; then
    echo "error: link-time libOpenCL.so must NOT be staged into APK jniLibs"
    exit 1
fi

for arch in v73 v75 v79 v81; do
    skel="$DSP_DIR/libggml-htp-$arch.so"
    [ -f "$skel" ] || { echo "error: missing Hexagon DSP skel $skel"; exit 1; }
    if [ -e "$JNI_DIR/libggml-htp-$arch.so" ]; then
        echo "error: DSP skel libggml-htp-$arch.so should stay in assets/hexagon, not jniLibs"
        exit 1
    fi
done

READELF="${LLVM_READELF:-$(command -v llvm-readelf || command -v readelf || true)}"
if [ -n "$READELF" ]; then
    python3 - "$READELF" "$JNI_DIR" <<'PY'
import pathlib
import subprocess
import sys

readelf = sys.argv[1]
jni_dir = pathlib.Path(sys.argv[2])

for so_path in sorted(jni_dir.glob("*.so")):
    if so_path.name == "libc++_shared.so":
        # NDK r27+/r28 libc++_shared.so is already 16KB aligned, skip if older readelf output differs
        pass
    out = subprocess.check_output([readelf, "-lW", str(so_path)], text=True)
    loads = [line for line in out.splitlines() if line.strip().startswith("LOAD")]
    assert loads, f"No PT_LOAD segments in {so_path.name}"
    for line in loads:
        align_token = line.split()[-1]
        align = int(align_token, 16)
        if align < 0x4000:
            raise SystemExit(
                f"ELF PT_LOAD alignment < 16KB ({hex(align)}) in {so_path.name}: {line}"
            )
print(f"Verified 16KB LOAD segment alignment for {len(list(jni_dir.glob('*.so')))} AArch64 libraries")
PY
else
    echo "warning: llvm-readelf / readelf not found; skipping ELF 16KB alignment check"
fi

echo "Native payload verification passed:"
ls -lh "$JNI_DIR" "$DSP_DIR"
