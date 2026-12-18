#!/usr/bin/env bash
#
# OCR 运行时冒烟校验。
#
# 在给定运行时目录上执行一次受控任务，校验输出 JSON 包含引擎、模型版本、耗时、
# 行块与失败项字段；不把损坏或加密文件误判为无文本。样本目录规范见 docs/ocr-benchmark.md。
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

python3 - <<PY > "$TASK_FILE"
import json, os, glob
samples = sorted(glob.glob(os.path.join("${SAMPLES_DIR}", "*.png")) +
                 glob.glob(os.path.join("${SAMPLES_DIR}", "*.jpg")))
task = {
    "inputs": samples,
    "limits": {"maxThreads": 2, "maxMemoryMb": 512, "timeoutMs": 60000,
               "maxPages": 20, "concurrency": 1},
    "tempDir": os.environ.get("TMPDIR", "/tmp") + "/ocr-smoke",
}
print(json.dumps(task, ensure_ascii=False))
PY

# 进程参数走 argv；任务内容走任务文件，避免 shell 字符串拼接。
OUTPUT="$("$RUNTIME_BIN" --task "$TASK_FILE" --workdir "$RUNTIME_DIR" 2>/dev/null || true)"

if [ -z "$OUTPUT" ]; then
  echo "冒烟失败：运行时未输出 JSON（模型产物可能尚未打包）" >&2
  exit 1
fi

python3 - <<PY <<< "$OUTPUT"
import json, sys
raw = sys.stdin.read()
try:
    result = json.loads(raw)
except json.JSONDecodeError:
    print("冒烟失败：输出不是合法 JSON", file=sys.stderr)
    sys.exit(1)
for field in ("engine", "modelVersion", "elapsedMs", "blocks", "failures", "status"):
    if field not in result:
        print(f"冒烟失败：缺少字段 {field}", file=sys.stderr)
        sys.exit(1)
PY

echo "OCR 冒烟校验通过"
