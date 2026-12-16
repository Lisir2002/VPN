#!/usr/bin/env bash
#
# 取本地 Linux 环境的运行时二进制。
#
# 应用要在 Android 上跑真正的 Linux 用户态，需要三样东西：
#   proot            —— 不用 root 就能把宿主变成 Linux 用户态
#   proot 的 loader  —— guest 程序由它装载，绕开 Android 的 W^X 限制
#   libtalloc、libandroid-shmem —— proot 的运行时依赖
#
# 这几个二进制没有官方 Android 构建，取自 Termux 的 aarch64 包：
# 它们本来就是给 Android 用的，只是名字按 Linux 的习惯排布，
# 放进 APK 时要改名成 lib*.so，安装器才会把它们放到设备上可执行的位置。
#
# 用法：bash scripts/fetch-linux-env.sh <输出目录>
# 依赖：curl、python3、ar（或 binutils 的 ar）、tar
set -euo pipefail

OUT="${1:-app/src/main/jniLibs/arm64-v8a}"
WORK="${TMPDIR:-/tmp}/linux-env-fetch"
POOL=https://packages.termux.dev/apt/termux-main/pool/main

mkdir -p "$WORK" "$OUT"

fetch() {
  local url="$1" file="$2" want="$3"
  local target="$WORK/$file"
  if [ -f "$target" ] && [ "$(sha256sum "$target" | cut -d' ' -f1)" = "$want" ]; then
    echo "已就绪 $file"
    return
  fi
  for i in 1 2 3 4 5; do
    if curl -sSL --http1.1 --retry 3 --retry-all-errors --max-time 120 -o "$target" "$url"; then
      break
    fi
    sleep 4
  done
  local got
  got="$(sha256sum "$target" | cut -d' ' -f1)"
  if [ "$got" != "$want" ]; then
    echo "校验不通过：$file" >&2
    exit 1
  fi
  echo "已下载 $file"
}

fetch "$POOL/p/proot/proot_5.1.107.105_aarch64.deb" \
      proot_5.1.107.105_aarch64.deb \
      da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439
fetch "$POOL/libt/libtalloc/libtalloc_2.5.0_aarch64.deb" \
      libtalloc_2.5.0_aarch64.deb \
      556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7
fetch "$POOL/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb" \
      libandroid-shmem_0.7_aarch64.deb \
      0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6

python3 - "$WORK" "$OUT" <<'PY'
import io, os, sys, tarfile

work, out = sys.argv[1], sys.argv[2]

def ar_members(path):
    data = open(path, 'rb').read()
    if data[:8] != b'!<arch>' + bytes([10]):
        raise SystemExit('不是 ar 归档：' + path)
    off, out_members = 8, []
    while off + 60 <= len(data):
        header = data[off:off+60]
        name = header[0:16].decode('ascii', 'replace').strip().rstrip('/')
        size = int(header[48:58].decode('ascii', 'replace').strip() or 0)
        off += 60
        out_members.append((name, data[off:off+size]))
        off += size + (size % 2)
    return out_members

wanted = {
    'proot_5.1.107.105_aarch64.deb': {
        'usr/bin/proot': 'libproot.so',
        'usr/libexec/proot/loader': 'libproot-loader.so',
    },
    'libtalloc_2.5.0_aarch64.deb': {
        'usr/lib/libtalloc.so.2.5.0': 'libtalloc.so',
    },
    'libandroid-shmem_0.7_aarch64.deb': {
        'usr/lib/libandroid-shmem.so': 'libandroid-shmem.so',
    },
}

for deb, mapping in wanted.items():
    path = os.path.join(work, deb)
    for name, blob in ar_members(path):
        if not name.startswith('data.tar'):
            continue
        mode = 'r:xz' if name.endswith('.xz') else ('r:gz' if name.endswith('.gz') else 'r:zst')
        tar = tarfile.open(fileobj=io.BytesIO(blob), mode=mode)
        for member in tar.getmembers():
            if not member.isfile():
                continue
            rel = member.name.split('files/')[-1]
            if rel not in mapping:
                continue
            target = os.path.join(out, mapping[rel])
            with open(target, 'wb') as handle:
                handle.write(tar.extractfile(member).read())
            os.chmod(target, 0o755)
            print('取出', mapping[rel])
PY

# proot 依赖的库名带版本号，改成我们随包的名字
python3 scripts/patch-elf-needed.py "$OUT/libproot.so" libtalloc.so.2=libtalloc.so

echo "完成："
ls -l "$OUT"
