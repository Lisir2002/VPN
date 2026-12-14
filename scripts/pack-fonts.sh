#!/usr/bin/env bash
# 打包字体资源包并打印校验值。
#
# 原始字形放在 fonts-original/（不入库），打完把 zip 与 fonts.json 传到发布页的
# v0.0.1-fonts 标签下，客户端按 FontPacks.kt 里的地址与摘要取用。
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
src="$root/fonts-original"
out="$root/build/fontpack"
pack="${1:-serif}"

case "$pack" in
  serif)
    files=(noto_serif_sc_regular.otf noto_serif_sc_semibold.otf)
    ;;
  *)
    echo "未知字体包：$pack" >&2
    exit 1
    ;;
esac

mkdir -p "$out"
rm -f "$out/$pack.zip"
(
  cd "$src"
  zip -9 -q "$out/$pack.zip" "${files[@]}"
)

size=$(stat -c%s "$out/$pack.zip")
sha=$(sha256sum "$out/$pack.zip" | cut -d' ' -f1)
echo "包名：$pack.zip"
echo "体积：$size"
echo "摘要：$sha"
echo "记得把 FontPacks.kt 里的 sizeBytes 与 sha256 换成这两行，再传发布页"
