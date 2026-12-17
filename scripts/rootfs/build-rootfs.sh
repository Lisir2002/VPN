#!/usr/bin/env bash
#
# 构建可由应用直接下载的 Linux 环境 rootfs。
#
# 正式产物由 GitHub Actions 在 arm64 容器里完成：基础镜像与包版本都固定，
# Dockerfile 里会实际执行 postgres/initdb 的版本检查；导出文件系统后统一
# 归一化时间戳、属主与压缩头，生成稳定的 tar.gz、SHA-256、文件清单和清单 JSON。
#
# 本地验证可以直接传入 --from-dir 复用一份已经准备好的 rootfs 目录，走同样的
# 清单与打包流程；这样不需要本地具备 arm64 运行环境。
#
# 用法：
#   scripts/rootfs/build-rootfs.sh --version 1.0.0 --out dist
#   scripts/rootfs/build-rootfs.sh --version 1.0.0 --from-dir /path/rootfs --arch x86_64 --out dist
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ALPINE_VERSION="3.25.1"
ARCH="aarch64"
VERSION=""
OUT_DIR="dist"
FROM_DIR=""
SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-1704067200}"
IMAGE_TAG=""
CONTAINER_ID=""

usage() {
  sed -n '2,18p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --version)
      VERSION="${2:-}"
      shift 2
      ;;
    --out)
      OUT_DIR="${2:-}"
      shift 2
      ;;
    --arch)
      ARCH="${2:-}"
      shift 2
      ;;
    --from-dir)
      FROM_DIR="${2:-}"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "未知参数：$1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [ -z "$VERSION" ]; then
  echo "必须通过 --version 指定 rootfs 版本号，例如 1.0.0" >&2
  exit 2
fi
if ! printf '%s' "$VERSION" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$'; then
  echo "rootfs 版本格式应为 x.y.z：$VERSION" >&2
  exit 2
fi
case "$ARCH" in
  aarch64) PLATFORM="linux/arm64"; FILE_ARCH_PATTERN='ARM aarch64' ;;
  x86_64) PLATFORM="linux/amd64"; FILE_ARCH_PATTERN='x86-64' ;;
  *)
    echo "不支持的架构：$ARCH" >&2
    exit 2
    ;;
esac

mkdir -p "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/riolu-rootfs-build.XXXXXX")"
cleanup() {
  if [ -n "$CONTAINER_ID" ]; then
    docker rm -f "$CONTAINER_ID" >/dev/null 2>&1 || true
  fi
  if [ -n "$IMAGE_TAG" ]; then
    docker image rm "$IMAGE_TAG" >/dev/null 2>&1 || true
  fi
  rm -rf "$WORK"
}
trap cleanup EXIT

ROOTFS="$WORK/rootfs"
mkdir -p "$ROOTFS"

if [ -n "$FROM_DIR" ]; then
  [ -d "$FROM_DIR" ] || { echo "rootfs 目录不存在：$FROM_DIR" >&2; exit 1; }
  cp -a "$FROM_DIR/." "$ROOTFS/"
else
  if ! command -v docker >/dev/null 2>&1; then
    echo "未找到 docker，无法构建 arm64 rootfs" >&2
    exit 1
  fi
  if ! docker buildx version >/dev/null 2>&1; then
    echo "当前 docker 不支持 buildx，请升级 Docker 或使用 --from-dir 做本地验证" >&2
    exit 1
  fi
  IMAGE_TAG="riolu-rootfs-build:${VERSION}-${ARCH}"
  echo "构建 rootfs 镜像（$PLATFORM）：$IMAGE_TAG"
  docker buildx build \
    --platform "$PLATFORM" \
    --build-arg "ROOTFS_VERSION=$VERSION" \
    -f "$SCRIPT_DIR/Dockerfile" \
    -t "$IMAGE_TAG" \
    --load \
    "$SCRIPT_DIR"
  # 镜像内已经执行过 postgres/initdb 版本检查；这里再取出完整文件系统。
  CONTAINER_ID="$(docker create --platform "$PLATFORM" "$IMAGE_TAG")"
  docker export "$CONTAINER_ID" -o "$WORK/rootfs.tar"
  tar -xf "$WORK/rootfs.tar" -C "$ROOTFS"
fi

# 容器运行时生成的本地配置不属于 rootfs，交给应用运行时按当前网络重新写入。
rm -rf "$ROOTFS/.dockerenv" "$ROOTFS/etc/hosts" \
  "$ROOTFS/etc/hostname" "$ROOTFS/etc/resolv.conf"

# 必要运行组件做一次硬校验，任何一项缺失都直接终止构建。
for required in \
  bin/busybox \
  usr/bin/curl \
  usr/libexec/postgresql/postgres \
  usr/libexec/postgresql/initdb \
  usr/libexec/postgresql/pg_ctl \
  usr/libexec/postgresql/psql \
  usr/share/postgresql19/extension/vector.control \
  usr/lib/postgresql19/vector.so; do
  if [ ! -e "$ROOTFS/$required" ]; then
    echo "rootfs 缺少必要组件：/$required" >&2
    exit 1
  fi
done

if command -v file >/dev/null 2>&1; then
  for binary in bin/busybox usr/bin/curl usr/libexec/postgresql/postgres usr/lib/postgresql19/vector.so; do
    if ! file -b "$ROOTFS/$binary" | grep -q "$FILE_ARCH_PATTERN"; then
      echo "组件架构不符合 $ARCH：/$binary（$(file -b "$ROOTFS/$binary")）" >&2
      exit 1
    fi
  done
fi

mkdir -p "$ROOTFS/var/lib/riolu" "$ROOTFS/etc"
chmod 0755 "$ROOTFS/var/lib/riolu"
cat > "$ROOTFS/etc/riolu-rootfs-release" <<EOF
version=$VERSION
alpine=$ALPINE_VERSION
arch=$ARCH
postgresql=19.0-r1
pgvector=0.8.7-r0
EOF

TAR_NAME="riolu-rootfs-${VERSION}-${ARCH}.tar.gz"
FILES_NAME="riolu-rootfs-${VERSION}-${ARCH}.files.txt"
MANIFEST_NAME="riolu-rootfs-manifest.json"

# 文件清单按路径排序，记录类型、权限与体积，用于排查包内差异。
(
  cd "$ROOTFS"
  find . -mindepth 1 -printf '%P\t%y\t%m\t%s\n' | LC_ALL=C sort
) > "$OUT_DIR/$FILES_NAME"
FILE_COUNT="$(wc -l < "$OUT_DIR/$FILES_NAME" | tr -d ' ')"
FILES_SHA256="$(sha256sum "$OUT_DIR/$FILES_NAME" | awk '{print $1}')"

# 固定时间戳、属主与压缩头，同一版本重复构建得到相同的压缩包。
(
  cd "$ROOTFS"
  tar --sort=name --format=gnu \
    --mtime="@$SOURCE_DATE_EPOCH" \
    --owner=0 --group=0 --numeric-owner \
    -cf - . | gzip -n -9
) > "$OUT_DIR/$TAR_NAME"
SHA256="$(sha256sum "$OUT_DIR/$TAR_NAME" | awk '{print $1}')"
SIZE="$(stat -c '%s' "$OUT_DIR/$TAR_NAME")"
printf '%s  %s\n' "$SHA256" "$TAR_NAME" > "$OUT_DIR/$TAR_NAME.sha256"

MANIFEST_PATH="$OUT_DIR/$MANIFEST_NAME" \
TAR_NAME="$TAR_NAME" \
FILES_NAME="$FILES_NAME" \
ARCH="$ARCH" \
ALPINE_VERSION="$ALPINE_VERSION" \
VERSION="$VERSION" \
SHA256="$SHA256" \
SIZE="$SIZE" \
FILE_COUNT="$FILE_COUNT" \
FILES_SHA256="$FILES_SHA256" \
ROOTFS="$ROOTFS" \
python3 - <<'PY'
import json, os

rootfs = os.environ["ROOTFS"]
packages = {}
installed = os.path.join(rootfs, "lib/apk/db/installed")
if os.path.exists(installed):
    name = version = None
    for raw in open(installed, encoding="utf-8", errors="replace"):
        line = raw.rstrip("\n")
        if line.startswith("P:"):
            name = line[2:]
        elif line.startswith("V:"):
            version = line[2:]
        elif not line and name and version:
            packages[name] = version
            name = version = None
    if name and version:
        packages[name] = version

manifest = {
    "schema": 1,
    "version": os.environ["VERSION"],
    "alpine": os.environ["ALPINE_VERSION"],
    "arch": os.environ["ARCH"],
    "file": os.environ["TAR_NAME"],
    "sha256": os.environ["SHA256"],
    "size": int(os.environ["SIZE"]),
    "files": int(os.environ["FILE_COUNT"]),
    "fileList": os.environ["FILES_NAME"],
    "fileListSha256": os.environ["FILES_SHA256"],
    "postgresql": "19.0-r1",
    "pgvector": "0.8.7-r0",
    "packages": dict(sorted(packages.items())),
}
with open(os.environ["MANIFEST_PATH"], "w", encoding="utf-8") as handle:
    json.dump(manifest, handle, ensure_ascii=False, indent=2, sort_keys=False)
    handle.write("\n")
PY

echo "rootfs 构建完成："
echo "  文件：$OUT_DIR/$TAR_NAME"
echo "  体积：$SIZE 字节"
echo "  SHA-256：$SHA256"
echo "  文件数：$FILE_COUNT"
echo "  清单：$OUT_DIR/$MANIFEST_NAME"