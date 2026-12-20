#!/usr/bin/env python3
"""按 DT_NEEDED 递归收集 arm64 运行时所需的共享库。

用法：
  collect-libs.py --sysroot <Alpine sysroot> --out <lib 输出目录> --readelf <llvm-readelf> <入口二进制或库>...

从入口二进制与指定库出发，在 sysroot 的 /usr/lib 与 /lib 中解析依赖闭包，
把每个库以其 SONAME 命名复制到输出目录（保持所有依赖平铺在 lib/ 下）。
musl 的 libc/ld-musl 留在 rootfs，不随组件打包。
"""

import argparse
import os
import re
import shutil
import subprocess
import sys


def needed_libs(readelf, path):
    result = subprocess.run([readelf, "-d", path], capture_output=True, text=True)
    if result.returncode != 0:
        raise RuntimeError(f"无法读取动态段：{path}")
    return re.findall(r"Shared library: \[([^\]]+)\]", result.stdout)


def soname_of(readelf, path):
    result = subprocess.run([readelf, "-d", path], capture_output=True, text=True)
    match = re.search(r"Library soname: \[([^\]]+)\]", result.stdout)
    return match.group(1) if match else os.path.basename(path)


def build_index(sysroot):
    index = {}
    for base in (os.path.join(sysroot, "usr/lib"), os.path.join(sysroot, "lib")):
        if not os.path.isdir(base):
            continue
        for name in os.listdir(base):
            path = os.path.join(base, name)
            if os.path.islink(path):
                target = os.path.realpath(path)
                if os.path.isfile(target):
                    index[name] = target
            elif os.path.isfile(path) and name.endswith((".so", ".so.1", ".so.7", ".so.6")) or (
                os.path.isfile(path) and ".so." in name
            ):
                index[name] = path
    return index


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--sysroot", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--readelf", required=True)
    parser.add_argument("entries", nargs="+")
    args = parser.parse_args()

    os.makedirs(args.out, exist_ok=True)
    index = build_index(args.sysroot)
    seen = set()
    queue = list(args.entries)
    missing = []
    copied = {}
    while queue:
        path = queue.pop(0)
        if path in seen:
            continue
        if not os.path.isfile(path):
            missing.append((path, os.path.basename(path)))
            continue
        seen.add(path)
        for name in needed_libs(args.readelf, path):
            if name.startswith("libc.musl-") or name.startswith("ld-musl-"):
                continue
            candidate = index.get(name)
            if candidate is None:
                for base in (os.path.join(args.sysroot, "usr/lib"), os.path.join(args.sysroot, "lib")):
                    direct = os.path.join(base, name)
                    if os.path.isfile(direct):
                        candidate = os.path.realpath(direct)
                        break
            if candidate is None:
                missing.append((path, name))
                continue
            if candidate not in seen:
                queue.append(candidate)
            soname = soname_of(args.readelf, candidate)
            if soname.startswith("libc.musl-") or soname.startswith("ld-musl-"):
                continue
            copied.setdefault(soname, candidate)

    if missing:
        for owner, name in missing:
            print(f"缺少依赖：{name}（需要自 {owner}）", file=sys.stderr)
        return 1
    for soname, source in sorted(copied.items()):
        target = os.path.join(args.out, soname)
        if os.path.realpath(target) == os.path.realpath(source) if os.path.exists(target) else False:
            continue
        shutil.copy2(source, target)
        print(soname)
    return 0


if __name__ == "__main__":
    sys.exit(main())
