#!/usr/bin/env bash
#
# OCR 运行时冒烟校验。
#
# 在给定运行时目录上执行一次受控任务，校验输出 JSON 包含引擎、模型版本、耗时、
# 行块与失败项字段，并至少识别出一个行块；不把损坏或加密文件误判为无文本。
# 样本目录规范见 docs/ocr-benchmark.md。需在能执行 arm64 二进制的环境运行
# （真机或带 qemu 的环境）。
#
# 用法：
#   scripts/ocr/smoke-ocr.sh --runtime dist/ocr/riolu-ocr-1.0.0-aarch64 --samples samples/ocr
set -euo pipefail

RUNTIME_DIR=""
SAMPLES_DIR=""

while [ "$#" -gt 0 ]; do
  case "$1" in
    --runtime) RUNTIME_DIR="${2:-}"; shift 2 ;;
    --samples) SAMPLES_DIR="${2:-}"; shift 2 ;;
    *) echo "未知参数：$1" >&2; exit 2 ;;
  esac
done

if [ -z "$RUNTIME_DIR" ] || [ ! -d "$RUNTIME_DIR" ]; then
  echo "缺少有效的 --runtime 运行时目录" >&2
  exit 2
fi
if [ -z "$SAMPLES_DIR" ] || [ ! -d "$SAMPLES_DIR" ]; then
  echo "缺少有效的 --samples 样本目录" >&2
  exit 2
fi

RUNTIME_BIN="$RUNTIME_DIR/bin/ocr-runtime"
if [ ! -x "$RUNTIME_BIN" ]; then
  echo "OCR 入口不可执行：$RUNTIME_BIN" >&2
  exit 2
fi

TASK_FILE="$(mktemp "${TMPDIR:-/tmp}/ocr-smoke.XXXXXX.json")"
cleanup() { rm -f "$TASK_FILE"; }
trap cleanup EXIT

SAMPLES_DIR="$SAMPLES_DIR" TASK_FILE="$TASK_FILE" python3 - <<'PY'
import glob, json, os

samples = sorted(
    glob.glob(os.path.join(os.environ["SAMPLES_DIR"], "*.png")) +
    glob.glob(os.path.join(os.environ["SAMPLES_DIR"], "*.jpg"))
)
if not samples:
    raise SystemExit("样本目录没有 png/jpg 图片")
task = {
    "inputs": samples,
    "limits": {
        "maxThreads": 2,
        "maxMemoryMb": 512,
        "timeoutMs": 60000,
        "maxPages": 20,
        "concurrency": 1,
    },
    "tempDir": os.path.join(os.environ.get("TMPDIR", "/tmp"), "ocr-smoke"),
    "cancelled": False,
}
with open(os.environ["TASK_FILE"], "w", encoding="utf-8") as handle:
    json.dump(task, handle, ensure_ascii=False)
PY

# 进程参数走 argv；任务内容走任务文件，避免 shell 字符串拼接。
OUTPUT="$("$RUNTIME_BIN" --task "$TASK_FILE" --workdir "$RUNTIME_DIR" 2>/dev/null || true)"

if [ -z "$OUTPUT" ]; then
  echo "冒烟失败：运行时未输出 JSON" >&2
  exit 1
fi

OUTPUT="$OUTPUT" python3 - <<'PY'
import json, os, sys

raw = os.environ.get("OUTPUT", "").strip()
try:
    result = json.loads(raw)
except json.JSONDecodeError:
    print("冒烟失败：输出不是合法 JSON", file=sys.stderr)
    sys.exit(1)
for field in ("engine", "modelVersion", "elapsedMs", "blocks", "failures", "status"):
    if field not in result:
        print(f"冒烟失败：缺少字段 {field}", file=sys.stderr)
        sys.exit(1)
if result.get("status") not in ("Ready", "Partial"):
    print(
        "冒烟失败：状态为 " + str(result.get("status")) +
        "，原因：" + "; ".join(result.get("failures") or []),
        file=sys.stderr,
    )
    sys.exit(1)
blocks = result.get("blocks")
if not isinstance(blocks, list) or not blocks:
    print("冒烟失败：未识别到任何行块", file=sys.stderr)
    sys.exit(1)
print(
    "OCR 冒烟校验通过：" + str(len(blocks)) + " 个行块，状态 " + str(result["status"]) +
    "，引擎 " + str(result.get("engine"))
)
PY
