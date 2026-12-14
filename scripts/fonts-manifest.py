#!/usr/bin/env python3
"""按 fonts/ 目录里的资源包重写清单。

用法：把字体 zip 放进 fonts/，然后跑 python3 scripts/fonts-manifest.py。
已登记的包保留名称、说明、预览与字重信息，只更新体积与摘要；
新出现的包自动补一条，字体文件与字重从 zip 里读，名称先用文件名，之后再手改。
"""

import hashlib
import json
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FONT_DIR = ROOT / "fonts"
MANIFEST = FONT_DIR / "fonts.json"
BASE = "https://raw.githubusercontent.com/Lisir2002/VPN/main/fonts/"

FONT_SUFFIXES = {".ttf", ".otf"}


def digest(path: Path) -> str:
    sha = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            sha.update(chunk)
    return sha.hexdigest()


def fonts_in(zip_path: Path) -> list:
    """压缩包里的字形文件，权重一律按常规登记，需要中粗再手改清单"""
    with zipfile.ZipFile(zip_path) as archive:
        names = [
            Path(name).name
            for name in archive.namelist()
            if Path(name).suffix.lower() in FONT_SUFFIXES
        ]
    return [{"file": name, "weight": 400} for name in sorted(names)]


def main() -> int:
    if not FONT_DIR.is_dir():
        print("没有 fonts/ 目录", file=sys.stderr)
        return 1

    old = {}
    if MANIFEST.is_file():
        for pack in json.loads(MANIFEST.read_text()).get("packs", []):
            old[pack.get("id")] = pack

    packs = []
    for zip_path in sorted(FONT_DIR.glob("*.zip")):
        pack_id = zip_path.stem
        previous = old.get(pack_id, {})
        files = previous.get("fonts") or fonts_in(zip_path)
        if not files:
            print(f"跳过 {zip_path.name}：里面没有 ttf/otf", file=sys.stderr)
            continue
        packs.append(
            {
                "id": pack_id,
                "name": previous.get("name", pack_id),
                "note": previous.get("note", ""),
                "file": zip_path.name,
                "size": zip_path.stat().st_size,
                "sha256": digest(zip_path),
                "fonts": files,
            }
        )

    manifest = {"version": 1, "base": BASE, "packs": packs}
    MANIFEST.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    for pack in packs:
        print(f"{pack['id']:10} {pack['size']:>10}  {pack['sha256']}")
    print(f"已写入 {MANIFEST.relative_to(ROOT)}，共 {len(packs)} 个资源包")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
