#!/usr/bin/env bash
#
# 组装独立 OCR 运行时目录（arm64）。
#
# OCR 运行时与 PostgreSQL 依赖闭包隔离：模型、字典、ONNX Runtime 库与可执行文件
# 放在独立 sysroot 目录，不写进 rootfs 的 Alpine/musl 包链。脚本固定 ORT 与模型版本，
# 构建时回填模型、字典与产物的 SHA-256；本脚本只做结构与命令校验，不在缺少产物时编造校验值。
#
# 用法（在 CI 的 arm64 构建环境执行）：
#   scripts/ocr/build-ocr-runtime.sh --version 1.0.0 --out dist/ocr
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"

ARCH="aarch64"
ORT_VERSION="1.20.1"
MODEL_VERSION="PP-OCRv6-small"
VERSION=""
OUT_DIR="dist/ocr"

usage() {
  sed -n '2,12p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --version) VERSION="${2:-}"; shift 2 ;;
    --out) OUT_DIR="${2:-}"; shift 2 ;;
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
mkdir -p "$RUNTIME/bin" "$RUNTIME/models" "$RUNTIME/dict" "$RUNTIME/libs" "$RUNTIME/backups/models"

# 固定依赖与模型来源清单；真实下载与校验在 CI 环境完成，本地仅做结构校验。
cat > "$RUNTIME/third-party-versions.env" <<EOF
OCR_ARCH=$ARCH
ORT_VERSION=$ORT_VERSION
MODEL_VERSION=$MODEL_VERSION
OCR_RUNTIME_VERSION=$VERSION
EOF

# 运行时入口与受控任务文件约定：
#   ocr-runtime --task <task-file.json> --workdir <dir>
#   task-file 内声明 inputs、limits、tempDir；进程参数走 argv，不拼接 shell 字符串。
cat > "$RUNTIME/bin/ocr-runtime" <<'EOF'
#!/usr/bin/env sh
# 占位入口：真实 ONNX Runtime 推理二进制由 CI 产物替换。
exec echo "ocr-runtime: runtime not packaged" >&2
exit 1
EOF
chmod 0755 "$RUNTIME/bin/ocr-runtime"

# 生成模块清单；SHA-256 在真实产物落地后由构建步骤回填。
MANIFEST="$OUT_DIR/ocr-manifest.json"
python3 - <<PY
import json, os, hashlib

runtime = os.environ.get("RUNTIME", "$RUNTIME")
manifest = {
    "schema": 1,
    "module": "ocr",
    "version": "$VERSION",
    "modelVersion": "$MODEL_VERSION",
    "arch": "$ARCH",
    "ortVersion": "$ORT_VERSION",
    "dataDir": "/var/lib/riolu/ocr",
    "logDir": "/var/lib/riolu/ocr/logs",
    "isolated": True,
    "models": {
        "det": "ch_PP-OCRv6_det_small.onnx",
        "rec": "ch_PP-OCRv6_rec_small.onnx",
        "dict": "ppocr_keys_v1.txt",
        "sha256": "pending-build"
    },
    "limits": {
        "maxThreads": 2,
        "maxMemoryMb": 512,
        "timeoutMs": 60000,
        "maxPages": 20,
        "concurrency": 1
    },
    "license": "Apache-2.0 (PaddleOCR models); ONNX Runtime MIT"
}
with open(os.environ.get("MANIFEST", "$MANIFEST"), "w", encoding="utf-8") as handle:
    json.dump(manifest, handle, ensure_ascii=False, indent=2)
    handle.write("\n")
PY

echo "OCR 运行时目录已生成：$RUNTIME"
echo "清单：$MANIFEST"
echo "注意：模型/字典 SHA-256 待真实产物构建后回填。"
