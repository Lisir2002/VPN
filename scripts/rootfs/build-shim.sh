#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUTPUT="${1:-$SCRIPT_DIR/../../app/src/main/jniLibs/arm64-v8a/libriolu_shm.so}"
CC="${RIOLU_CC:-aarch64-linux-gnu-gcc}"

mkdir -p "$(dirname "$OUTPUT")"

"$CC" \
  -shared \
  -fPIC \
  -O2 \
  -fno-builtin \
  -fno-stack-protector \
  -fno-asynchronous-unwind-tables \
  -nostdlib \
  -Wl,-soname,libriolu_shm.so \
  -o "$OUTPUT" \
  "$SCRIPT_DIR/riolu_shm.c"

aarch64-linux-gnu-strip --strip-unneeded "$OUTPUT" 2>/dev/null || true
file "$OUTPUT"
aarch64-linux-gnu-readelf -d "$OUTPUT" | grep -E 'NEEDED|SONAME' || true
