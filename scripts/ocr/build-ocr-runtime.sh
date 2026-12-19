#!/usr/bin/env bash
#
# 组装独立 OCR 运行时目录并打成可选组件包（arm64）。
#
# OCR 运行时与 PostgreSQL 依赖闭包隔离：模型、字典、ONNX Runtime 库与可执行文件
# 放在独立目录，不写进 rootfs 的 Alpine/musl 包链。脚本固定 ORT 与模型版本，
# 打包后计算归档 SHA-256；可选的 --update-assets 会回填 assets/ocr/ocr-manifest.json
# 与 assets/linux-modules.json，避免清单与产物校验值不一致。
#
# 注意：当前 bin/ocr-runtime 为结构占位，真实 ONNX Runtime 推理二进制由 arm64 CI
# 产物替换后再执行打包与回填；未回填前应用显示组件产物待发布，不伪造识别结果。
#
# 用法（在 CI 的 arm64 构建环境执行）：
#   scripts/ocr/build-ocr-runtime.sh --version 1.0.0 --out dist/ocr [--update-assets]
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"

ARCH="aarch64"
ORT_VERSION="1.20.1"
MODEL_VERSION="PP-OCRv6-small"
VERSION=""
OUT_DIR="dist/ocr"
UPDATE_ASSETS=0

usage() {
  sed -n '2,17p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --version) VERSION="${2:-}"; shift 2 ;;
    --out) OUT_DIR="${2:-}"; shift 2 ;;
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
mkdir -p "$RUNTIME/bin" "$RUNTIME/models" "$RUNTIME/dict" "$RUNTIME/libs" "$RUNTIME/backups/models"

cat > "$RUNTIME/third-party-versions.env" <<EOF
OCR_ARCH=$ARCH
ORT_VERSION=$ORT_VERSION
MODEL_VERSION=$MODEL_VERSION
OCR_RUNTIME_VERSION=$VERSION
EOF

# 运行时入口与受控任务文件约定：
#   ocr-runtime --check --workdir <dir> --model <rec> --dict <dict>
#   ocr-runtime --task <task-file.json> --workdir <dir>
#   task-file 内声明 inputs、limits、tempDir；进程参数走 argv，不拼接 shell 字符串。
cat > "$RUNTIME/bin/ocr-runtime" <<'EOF'
#!/usr/bin/env sh
# 占位入口：真实 ONNX Runtime 推理二进制由 arm64 CI 产物替换。
echo "ocr-runtime: runtime not packaged" >&2
exit 1
EOF
chmod 0755 "$RUNTIME/bin/ocr-runtime"

# 运行时包内说明，便于真机排查当前包对应的模型与运行时版本。
cat > "$RUNTIME/module.json" <<EOF
{
  "schema": 1,
  "id": "ocr",
  "version": "$VERSION",
  "modelVersion": "$MODEL_VERSION",
  "arch": "$ARCH",
  "ortVersion": "$ORT_VERSION"
}
EOF

ARCHIVE="$OUT_DIR/riolu-ocr-${VERSION}-${ARCH}.tar.gz"
tar --owner=0 --group=0 --numeric-owner -czf "$ARCHIVE" \
  -C "$RUNTIME" bin models dict libs module.json third-party-versions.env

ARCHIVE_SHA="$(sha256sum "$ARCHIVE" | awk '{print $1}')"
ARCHIVE_SIZE="$(stat -c%s "$ARCHIVE" 2>/dev/null || wc -c < "$ARCHIVE")"

MANIFEST="$OUT_DIR/ocr-manifest.json"
ARCHIVE_SHA="$ARCHIVE_SHA" ARCHIVE_SIZE="$ARCHIVE_SIZE" RUNTIME="$RUNTIME" MANIFEST="$MANIFEST" \
  VERSION="$VERSION" ARCH="$ARCH" ORT_VERSION="$ORT_VERSION" MODEL_VERSION="$MODEL_VERSION" \
python3 - <<'PY'
import json, os

manifest = {
    "schema": 1,
    "module": "ocr",
    "version": os.environ["VERSION"],
    "engine": "onnxruntime",
    "modelVersion": os.environ["MODEL_VERSION"],
    "arm64": True,
    "detModel": "ch_PP-OCRv6_det_small.onnx",
    "recModel": "ch_PP-OCRv6_rec_small.onnx",
    "dict": "ppocr_keys_v1.txt",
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
        "det": "ch_PP-OCRv6_det_small.onnx",
        "rec": "ch_PP-OCRv6_rec_small.onnx",
        "dict": "ppocr_keys_v1.txt",
        "sha256": os.environ["ARCHIVE_SHA"],
    },
    "limits": {
        "maxThreads": 2, "maxMemoryMb": 512, "timeoutMs": 60000,
        "maxPages": 20, "concurrency": 1,
    },
    "notes": "由 scripts/ocr/build-ocr-runtime.sh 打包生成；替换真实推理二进制后重新打包并回填。",
}
with open(os.environ["MANIFEST"], "w", encoding="utf-8") as handle:
    json.dump(manifest, handle, ensure_ascii=False, indent=2)
    handle.write("\n")
PY

if [ "$UPDATE_ASSETS" -eq 1 ]; then
  ROOT_DIR="$ROOT_DIR" VERSION="$VERSION" ARCHIVE_SHA="$ARCHIVE_SHA" ARCHIVE_SIZE="$ARCHIVE_SIZE" \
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
if isinstance(ocr.get("models"), dict):
    ocr["models"]["sha256"] = sha
ocr["archive"] = {
    "file": "riolu-ocr-" + version + "-aarch64.tar.gz",
    "size": size,
}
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
