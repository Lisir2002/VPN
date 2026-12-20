#!/usr/bin/env bash
#
# 组装独立 OCR 运行时目录并打成可选组件包（arm64）。
#
# OCR 运行时与 PostgreSQL 依赖闭包隔离：模型、字典、ONNX Runtime 库与可执行文件
# 放在独立目录，不写进 rootfs 的 Alpine/musl 包链。脚本支持两种来源：
#   1. 从 ocr-runtime/ 源码交叉编译（需要 Android NDK clang 与 Alpine aarch64 sysroot）；
#   2. 通过 --runtime-dir 使用已准备好的运行时目录直接打包。
# 打包后计算归档 SHA-256；可选的 --update-assets 会回填 assets/ocr/ocr-manifest.json
# 与 assets/linux-modules.json，避免清单与产物校验值不一致。
#
# 用法：
#   scripts/ocr/build-ocr-runtime.sh --version 1.0.0 --out dist/ocr \
#     --models-dir dist/ocr-models --sysroot /path/to/alpine-sysroot --ndk /path/to/ndk \
#     [--update-assets]
# 或：
#   scripts/ocr/build-ocr-runtime.sh --version 1.0.0 --out dist/ocr \
#     --runtime-dir dist/ocr/riolu-ocr-1.0.0-aarch64 [--update-assets]
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"

ARCH="aarch64"
ORT_VERSION="1.30.0"
MODEL_VERSION="PP-OCRv6-small"
VERSION=""
OUT_DIR="dist/ocr"
UPDATE_ASSETS=0
RUNTIME_SRC=""
MODELS_DIR=""
SYSROOT="${ALPINE_SYSROOT:-}"
NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${NDK_DIR:-}}}"
DET_NAME="ch_PP-OCRv6_det_small.onnx"
REC_NAME="ch_PP-OCRv6_rec_small.onnx"
DICT_NAME="ppocr_keys_v1.txt"
DET_SHA="d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e"
REC_SHA="5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634"
DICT_SHA="b5f2bfe2bdd9448429e3e82b51c789775d9b42f2403d082b00662eb77e401c5d"

usage() {
  sed -n '2,18p' "${BASH_SOURCE[0]}" | sed 's/^# \\{0,1\\}//'
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --version) VERSION="${2:-}"; shift 2 ;;
    --out) OUT_DIR="${2:-}"; shift 2 ;;
    --runtime-dir) RUNTIME_SRC="${2:-}"; shift 2 ;;
    --models-dir) MODELS_DIR="${2:-}"; shift 2 ;;
    --sysroot) SYSROOT="${2:-}"; shift 2 ;;
    --ndk) NDK_DIR="${2:-}"; shift 2 ;;
    --update-assets) UPDATE_ASSETS=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数：$1" >&2; usage >&2; exit 2 ;;
  esac
done

if [ -z "$VERSION" ]; then
  echo "必须通过 --version 指定 OCR 运行时版本号" >&2
  exit 2
fi

mkdir -p "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"
RUNTIME="$OUT_DIR/riolu-ocr-${VERSION}-${ARCH}"
rm -rf "$RUNTIME"
mkdir -p "$RUNTIME/bin" "$RUNTIME/lib" "$RUNTIME/models" "$RUNTIME/dict"

write_entry() {
  cat > "$RUNTIME/bin/ocr-runtime" <<'EOF'
#!/bin/sh
# Riolu OCR 独立运行时入口：使用模块目录内 libs 与模型，不依赖 rootfs 额外安装包。
DIR=/var/lib/riolu/ocr
LD_LIBRARY_PATH="$DIR/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" exec "$DIR/lib/ocr-runtime-bin" "$@"
EOF
  chmod 0755 "$RUNTIME/bin/ocr-runtime"
}

if [ -n "$RUNTIME_SRC" ]; then
  if [ ! -d "$RUNTIME_SRC" ]; then
    echo "运行时目录不存在：$RUNTIME_SRC" >&2
    exit 2
  fi
  RUNTIME_SRC="$(cd "$RUNTIME_SRC" && pwd)"
  if [ ! -x "$RUNTIME_SRC/lib/ocr-runtime-bin" ]; then
    echo "运行时目录缺少可执行文件 lib/ocr-runtime-bin：$RUNTIME_SRC" >&2
    exit 2
  fi
  cp -a "$RUNTIME_SRC/bin/ocr-runtime" "$RUNTIME/bin/ocr-runtime" 2>/dev/null || write_entry
  chmod 0755 "$RUNTIME/bin/ocr-runtime"
  cp -a "$RUNTIME_SRC/lib/." "$RUNTIME/lib/"
  cp -a "$RUNTIME_SRC/models/." "$RUNTIME/models/"
  cp -a "$RUNTIME_SRC/dict/." "$RUNTIME/dict/"
else
  if [ -z "$SYSROOT" ] || [ ! -d "$SYSROOT" ]; then
    echo "交叉编译需要 --sysroot 或 ALPINE_SYSROOT 指向 Alpine aarch64 sysroot" >&2
    exit 2
  fi
  if [ -z "$NDK_DIR" ] || [ ! -d "$NDK_DIR" ]; then
    echo "交叉编译需要 --ndk 或 ANDROID_NDK_HOME 指向 Android NDK" >&2
    exit 2
  fi
  if [ -z "$MODELS_DIR" ]; then
    echo "交叉编译需要 --models-dir 指向模型目录（含 ${DET_NAME}、${REC_NAME}、${DICT_NAME}）" >&2
    exit 2
  fi
  if [ ! -f "$MODELS_DIR/$DET_NAME" ] || [ ! -f "$MODELS_DIR/$REC_NAME" ] || [ ! -f "$MODELS_DIR/$DICT_NAME" ]; then
    echo "模型目录缺少文件：需要 ${DET_NAME}、${REC_NAME}、${DICT_NAME}" >&2
    exit 2
  fi
  check_sha() {
    local path="$1" expected="$2"
    local actual
    actual="$(sha256sum "$path" | awk '{print $1}')"
    if [ "$actual" != "$expected" ]; then
      echo "SHA-256 不一致：$path（期望 $expected，实际 $actual）" >&2
      exit 1
    fi
  }
  check_sha "$MODELS_DIR/$DET_NAME" "$DET_SHA"
  check_sha "$MODELS_DIR/$REC_NAME" "$REC_SHA"
  check_sha "$MODELS_DIR/$DICT_NAME" "$DICT_SHA"

  CLANG=""
  for candidate in \
    "$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" \
    "$NDK_DIR/bin/clang"; do
    if [ -x "$candidate" ]; then CLANG="$candidate"; break; fi
  done
  if [ -z "$CLANG" ]; then
    echo "在 NDK 中找不到 clang：$NDK_DIR" >&2
    exit 2
  fi
  READELF="$(dirname "$CLANG")/llvm-readelf"
  STRIP="$(dirname "$CLANG")/llvm-strip"
  GCC_DIR="$(ls -d "$SYSROOT"/usr/lib/gcc/aarch64-alpine-linux-musl/* 2>/dev/null | head -1 || true)"
  if [ -z "$GCC_DIR" ] || [ ! -d "$GCC_DIR" ]; then
    echo "sysroot 缺少 aarch64 gcc 运行库目录：$SYSROOT/usr/lib/gcc/aarch64-alpine-linux-musl" >&2
    exit 2
  fi
  if [ ! -f "$SYSROOT/usr/include/onnxruntime/onnxruntime_c_api.h" ]; then
    echo "sysroot 缺少 onnxruntime-dev 头文件：$SYSROOT/usr/include/onnxruntime" >&2
    exit 2
  fi

  SOURCES=("$ROOT_DIR/ocr-runtime/main.c" "$ROOT_DIR/ocr-runtime/engine.c" "$ROOT_DIR/ocr-runtime/image.c" "$ROOT_DIR/ocr-runtime/third_party/cJSON.c")
  "$CLANG" --target=aarch64-linux-musl --sysroot="$SYSROOT" \
    -B "$GCC_DIR" -L "$GCC_DIR" -L "$SYSROOT/usr/lib" \
    -I "$ROOT_DIR/ocr-runtime" -I "$SYSROOT/usr/include/onnxruntime" \
    -DOCR_HAVE_WEBP -O2 -std=gnu11 -Wall -Wextra \
    "${SOURCES[@]}" -lonnxruntime -lwebp -lm \
    -o "$RUNTIME/lib/ocr-runtime-bin"
  if [ -x "$STRIP" ]; then
    "$STRIP" --strip-unneeded "$RUNTIME/lib/ocr-runtime-bin"
  fi
  chmod 0755 "$RUNTIME/lib/ocr-runtime-bin"

  python3 "$SCRIPT_DIR/collect-libs.py" \
    --sysroot "$SYSROOT" --out "$RUNTIME/lib" --readelf "$READELF" \
    "$RUNTIME/lib/ocr-runtime-bin" "$SYSROOT/usr/lib/libonnxruntime.so.1" "$SYSROOT/usr/lib/libwebp.so.7" >/dev/null

  cp "$MODELS_DIR/$DET_NAME" "$RUNTIME/models/$DET_NAME"
  cp "$MODELS_DIR/$REC_NAME" "$RUNTIME/models/$REC_NAME"
  cp "$MODELS_DIR/$DICT_NAME" "$RUNTIME/dict/$DICT_NAME"
  write_entry
fi

for required in "bin/ocr-runtime" "lib/ocr-runtime-bin" "models/$DET_NAME" "models/$REC_NAME" "dict/$DICT_NAME"; do
  if [ ! -f "$RUNTIME/$required" ]; then
    echo "运行时目录缺少必需文件：$required" >&2
    exit 1
  fi
done

cat > "$RUNTIME/third-party-versions.env" <<EOF
OCR_ARCH=$ARCH
ORT_VERSION=$ORT_VERSION
MODEL_VERSION=$MODEL_VERSION
OCR_RUNTIME_VERSION=$VERSION
DET_MODEL=$DET_NAME
DET_MODEL_SHA256=$DET_SHA
REC_MODEL=$REC_NAME
REC_MODEL_SHA256=$REC_SHA
DICT=$DICT_NAME
DICT_SHA256=$DICT_SHA
EOF

cat > "$RUNTIME/module.json" <<EOF
{
  "schema": 1,
  "id": "ocr",
  "version": "$VERSION",
  "modelVersion": "$MODEL_VERSION",
  "arch": "$ARCH",
  "engine": "onnxruntime",
  "ortVersion": "$ORT_VERSION",
  "detModel": "$DET_NAME",
  "detSha256": "$DET_SHA",
  "recModel": "$REC_NAME",
  "recSha256": "$REC_SHA",
  "dict": "$DICT_NAME",
  "dictSha256": "$DICT_SHA"
}
EOF

ARCHIVE="$OUT_DIR/riolu-ocr-${VERSION}-${ARCH}.tar.gz"
tar --owner=0 --group=0 --numeric-owner -czf "$ARCHIVE" \
  -C "$RUNTIME" bin lib models dict module.json third-party-versions.env

ARCHIVE_SHA="$(sha256sum "$ARCHIVE" | awk '{print $1}')"
ARCHIVE_SIZE="$(stat -c%s "$ARCHIVE" 2>/dev/null || wc -c < "$ARCHIVE")"

MANIFEST="$OUT_DIR/ocr-manifest.json"
ARCHIVE_SHA="$ARCHIVE_SHA" ARCHIVE_SIZE="$ARCHIVE_SIZE" MANIFEST="$MANIFEST" \
  VERSION="$VERSION" ARCH="$ARCH" ORT_VERSION="$ORT_VERSION" MODEL_VERSION="$MODEL_VERSION" \
  DET_NAME="$DET_NAME" REC_NAME="$REC_NAME" DICT_NAME="$DICT_NAME" \
  DET_SHA="$DET_SHA" REC_SHA="$REC_SHA" DICT_SHA="$DICT_SHA" \
python3 - <<'PY'
import json, os

manifest = {
    "schema": 1,
    "module": "ocr",
    "version": os.environ["VERSION"],
    "engine": "onnxruntime",
    "modelVersion": os.environ["MODEL_VERSION"],
    "arm64": True,
    "detModel": os.environ["DET_NAME"],
    "recModel": os.environ["REC_NAME"],
    "dict": os.environ["DICT_NAME"],
    "sha256": os.environ["ARCHIVE_SHA"],
    "sourceUrl": "https://www.paddleocr.ai/main/en/version3.x/module_usage/text_detection.html",
    "license": "Apache-2.0 (PaddleOCR models); ONNX Runtime MIT",
    "arch": os.environ["ARCH"],
    "ortVersion": os.environ["ORT_VERSION"],
    "dataDir": "/var/lib/riolu/ocr",
    "logDir": "/var/lib/riolu/ocr/logs",
    "isolated": True,
    "archive": {
        "file": "riolu-ocr-" + os.environ["VERSION"] + "-" + os.environ["ARCH"] + ".tar.gz",
        "size": int(os.environ["ARCHIVE_SIZE"]),
    },
    "models": {
        "det": os.environ["DET_NAME"],
        "rec": os.environ["REC_NAME"],
        "dict": os.environ["DICT_NAME"],
        "sha256": os.environ["ARCHIVE_SHA"],
        "detSha256": os.environ["DET_SHA"],
        "recSha256": os.environ["REC_SHA"],
        "dictSha256": os.environ["DICT_SHA"],
    },
    "limits": {
        "maxThreads": 2,
        "maxMemoryMb": 512,
        "timeoutMs": 60000,
        "maxPages": 20,
        "concurrency": 1,
    },
    "notes": "由 scripts/ocr/build-ocr-runtime.sh 编译打包；包含 ONNX Runtime 1.30.0 (Alpine musl aarch64) 与 PaddlePaddle PP-OCRv6 small ONNX 检测/识别模型；目录内 lib/ 自带全部运行时库。",
}
with open(os.environ["MANIFEST"], "w", encoding="utf-8") as handle:
    json.dump(manifest, handle, ensure_ascii=False, indent=2)
    handle.write("\n")
PY

if [ "$UPDATE_ASSETS" -eq 1 ]; then
  ROOT_DIR="$ROOT_DIR" VERSION="$VERSION" ARCHIVE_SHA="$ARCHIVE_SHA" ARCHIVE_SIZE="$ARCHIVE_SIZE" \
  ORT_VERSION="$ORT_VERSION" DET_NAME="$DET_NAME" REC_NAME="$REC_NAME" DICT_NAME="$DICT_NAME" \
  DET_SHA="$DET_SHA" REC_SHA="$REC_SHA" DICT_SHA="$DICT_SHA" \
  python3 - <<'PY'
import json, os

root = os.environ["ROOT_DIR"]
version = os.environ["VERSION"]
sha = os.environ["ARCHIVE_SHA"]
size = int(os.environ["ARCHIVE_SIZE"])

ocr_path = os.path.join(root, "app/src/main/assets/ocr/ocr-manifest.json")
with open(ocr_path, encoding="utf-8") as handle:
    ocr = json.load(handle)
ocr["version"] = version
ocr["sha256"] = sha
ocr["engine"] = "onnxruntime"
ocr["ortVersion"] = os.environ["ORT_VERSION"]
ocr["detModel"] = os.environ["DET_NAME"]
ocr["recModel"] = os.environ["REC_NAME"]
ocr["dict"] = os.environ["DICT_NAME"]
models = ocr.setdefault("models", {})
models.update({
    "det": os.environ["DET_NAME"],
    "rec": os.environ["REC_NAME"],
    "dict": os.environ["DICT_NAME"],
    "sha256": sha,
    "detSha256": os.environ["DET_SHA"],
    "recSha256": os.environ["REC_SHA"],
    "dictSha256": os.environ["DICT_SHA"],
})
ocr["archive"] = {
    "file": "riolu-ocr-" + version + "-aarch64.tar.gz",
    "size": size,
}
ocr["notes"] = "由 scripts/ocr/build-ocr-runtime.sh 从 ocr-runtime/ 源码交叉编译并回填 SHA-256、体积与模型哈希；模型为 PaddlePaddle 官方 PP-OCRv6 small ONNX，运行时为 Alpine musl aarch64 ONNX Runtime " + os.environ["ORT_VERSION"] + "。"
with open(ocr_path, "w", encoding="utf-8") as handle:
    json.dump(ocr, handle, ensure_ascii=False, indent=2)
    handle.write("\n")

modules_path = os.path.join(root, "app/src/main/assets/linux-modules.json")
with open(modules_path, encoding="utf-8") as handle:
    modules = json.load(handle)
for item in modules.get("modules", []):
    if item.get("id") == "ocr":
        item["version"] = version
        item["sha256"] = sha
        item["sizeBytes"] = size
        required = item.get("requiredFiles", [])
        for entry in ["bin/ocr-runtime", "lib/ocr-runtime-bin", "models/" + os.environ["DET_NAME"],
                      "models/" + os.environ["REC_NAME"], "dict/" + os.environ["DICT_NAME"]]:
            if entry not in required:
                required.append(entry)
        item["requiredFiles"] = required
with open(modules_path, "w", encoding="utf-8") as handle:
    json.dump(modules, handle, ensure_ascii=False, indent=2)
    handle.write("\n")
print("已回填 assets/ocr/ocr-manifest.json 与 assets/linux-modules.json")
PY
fi

echo "OCR 运行时目录已生成：$RUNTIME"
echo "组件包：$ARCHIVE"
echo "SHA-256：$ARCHIVE_SHA"
echo "体积：$ARCHIVE_SIZE 字节"
echo "清单：$MANIFEST"
if [ "$UPDATE_ASSETS" -ne 1 ]; then
  echo "提示：加 --update-assets 可把校验值与体积回填到 assets 清单。"
fi
