#!/usr/bin/env python3
"""清单离线签名工具（Ed25519）。

清单（kernel.json / version.json / fonts/fonts.json）只带 SHA-256 摘要时，
摘要与清单同通道下发，镜像可以整套替换来绕过下载校验。
这里对清单原文做 Ed25519 签名，输出旁路文件 <name>.sig（base64 单行），
客户端内置公钥，拿到清单后先验签再解析；镜像只当传输通道。

用法：
  python3 scripts/sign-manifest.py generate-key [--out keys]   # 生成密钥对，私钥仅存本机
  python3 scripts/sign-manifest.py sign <manifest.json> [more.json ...] [--key 私钥.pem]
  python3 scripts/sign-manifest.py pubkey <private.pem>  # 打印公钥与 Kotlin 常量
  python3 scripts/sign-manifest.py verify <public.txt> <manifest.json> <sig>

公钥文件是 base64 单行的 32 字节裸公钥；.sig 是 base64 单行的 64 字节签名。
依赖：优先 Python cryptography，缺失时回退 openssl 命令行（OpenSSL 3.x）。
"""

import argparse
import base64
import subprocess
import sys
from pathlib import Path

try:
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric.ed25519 import (
        Ed25519PrivateKey,
        Ed25519PublicKey,
    )

    HAS_CRYPTOGRAPHY = True
except ImportError:
    HAS_CRYPTOGRAPHY = False

# Ed25519 的 SPKI DER 公钥头：302a300506032b6570032100 || 32 字节裸公钥
SPKI_PREFIX = bytes.fromhex("302a300506032b6570032100")

SIG_SUFFIX = ".sig"


def die(message: str) -> "None":
    print(f"错误：{message}", file=sys.stderr)
    raise SystemExit(1)


def load_private_pem(path: Path) -> bytes:
    if not path.is_file():
        die(f"私钥不存在：{path}")
    return path.read_bytes()


def raw_public_from_pem(private_pem: bytes) -> bytes:
    """从私钥 PEM 取出 32 字节裸公钥。"""
    if HAS_CRYPTOGRAPHY:
        key = serialization.load_pem_private_key(private_pem, password=None)
        return key.public_key().public_bytes(
            serialization.Encoding.Raw,
            serialization.PublicFormat.Raw,
        )
    with tempfile_private(private_pem) as pem_path:
        der = run_openssl(["pkey", "-in", str(pem_path), "-pubout", "-outform", "DER"])
    if len(der) != 44 or not der.startswith(SPKI_PREFIX):
        die("无法从私钥解析 Ed25519 公钥")
    return der[-32:]


class tempfile_private:
    """openssl 回退路径：把私钥临时落盘再调用命令行。"""

    def __init__(self, pem: bytes):
        self.pem = pem
        self.path = None

    def __enter__(self) -> Path:
        import tempfile

        handle = tempfile.NamedTemporaryFile(suffix=".pem", delete=False)
        handle.write(self.pem)
        handle.close()
        self.path = Path(handle.name)
        self.path.chmod(0o600)
        return self.path

    def __exit__(self, *exc) -> None:
        if self.path is not None:
            self.path.unlink(missing_ok=True)


def run_openssl(args: "list[str]") -> bytes:
    try:
        result = subprocess.run(
            ["openssl", *args],
            check=True,
            capture_output=True,
        )
    except FileNotFoundError:
        die("既没有安装 Python cryptography，也没有 openssl 命令行")
    except subprocess.CalledProcessError as error:
        die(f"openssl 调用失败：{error.stderr.decode(errors='replace').strip()}")
    return result.stdout


def sign_raw(private_pem: bytes, payload: bytes) -> bytes:
    """对原文做 Ed25519 签名，返回 64 字节裸签名。"""
    if HAS_CRYPTOGRAPHY:
        key = serialization.load_pem_private_key(private_pem, password=None)
        return key.sign(payload)
    with tempfile_private(private_pem) as pem_path:
        import tempfile

        msg = tempfile.NamedTemporaryFile(suffix=".json", delete=False)
        msg.write(payload)
        msg.close()
        sig_path = Path(msg.name + ".sig")
        try:
            run_openssl(
                [
                    "pkeyutl",
                    "-sign",
                    "-inkey",
                    str(pem_path),
                    "-rawin",
                    "-in",
                    msg.name,
                    "-out",
                    str(sig_path),
                ]
            )
            return sig_path.read_bytes()
        finally:
            Path(msg.name).unlink(missing_ok=True)
            sig_path.unlink(missing_ok=True)


def verify_raw(public_raw: bytes, payload: bytes, signature: bytes) -> bool:
    """验签：公钥是 32 字节裸公钥，签名是 64 字节。"""
    if len(public_raw) != 32:
        return False
    if len(signature) != 64:
        return False
    if HAS_CRYPTOGRAPHY:
        try:
            key = Ed25519PublicKey.from_public_bytes(public_raw)
            key.verify(signature, payload)
            return True
        except Exception:
            return False
    spki = SPKI_PREFIX + public_raw
    der_b64 = base64.b64encode(spki).decode()
    pem = (
        "-----BEGIN PUBLIC KEY-----\n"
        + "\n".join(der_b64[i : i + 64] for i in range(0, len(der_b64), 64))
        + "\n-----END PUBLIC KEY-----\n"
    )
    import tempfile

    with tempfile.TemporaryDirectory() as tmp:
        tmpdir = Path(tmp)
        (tmpdir / "pub.pem").write_text(pem)
        (tmpdir / "msg.json").write_bytes(payload)
        (tmpdir / "msg.sig").write_bytes(signature)
        result = subprocess.run(
            [
                "openssl",
                "pkeyutl",
                "-verify",
                "-pubin",
                "-inkey",
                str(tmpdir / "pub.pem"),
                "-rawin",
                "-in",
                str(tmpdir / "msg.json"),
                "-sigfile",
                str(tmpdir / "msg.sig"),
            ],
            capture_output=True,
        )
        return result.returncode == 0


def cmd_keygen(out_dir: Path) -> None:
    """生成演示/发布密钥对。私钥只落本机，公钥打印为 Kotlin 常量。"""
    out_dir.mkdir(parents=True, exist_ok=True)
    private_path = out_dir / "manifest_ed25519.pem"
    public_path = out_dir / "manifest_ed25519.pub"
    if private_path.exists():
        die(f"{private_path} 已存在，先手动移走再生成新密钥")
    if HAS_CRYPTOGRAPHY:
        key = Ed25519PrivateKey.generate()
        private_pem = key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        )
    else:
        private_pem = run_openssl(["genpkey", "-algorithm", "ed25519"])
    private_path.write_bytes(private_pem)
    private_path.chmod(0o600)
    public_raw = raw_public_from_pem(private_pem)
    public_b64 = base64.b64encode(public_raw).decode()
    public_path.write_text(public_b64 + "\n")
    print(f"私钥：{private_path}（0600，绝不入库）")
    print(f"公钥：{public_path}")
    print("把下面这行替换进 app/src/main/java/com/riolu/vpn/vpn/ManifestVerifier.kt：")
    print(f'    const val MANIFEST_PUBLIC_KEY_BASE64: String = "{public_b64}"')


def cmd_pubkey(private_path: Path) -> None:
    private_pem = load_private_pem(private_path)
    public_b64 = base64.b64encode(raw_public_from_pem(private_pem)).decode()
    print(public_b64)
    print("Kotlin 常量：")
    print(f'    const val MANIFEST_PUBLIC_KEY_BASE64: String = "{public_b64}"')


def cmd_sign(private_path: Path, manifests: "list[Path]") -> None:
    private_pem = load_private_pem(private_path)
    for manifest in manifests:
        if not manifest.is_file():
            die(f"清单不存在：{manifest}")
        payload = manifest.read_bytes()
        signature = sign_raw(private_pem, payload)
        sig_path = Path(str(manifest) + SIG_SUFFIX)
        sig_path.write_text(base64.b64encode(signature).decode() + "\n")
        print(f"已签名：{manifest} -> {sig_path.name}")


def cmd_verify(public_path: Path, manifest: Path, sig_path: Path) -> None:
    if not manifest.is_file():
        die(f"清单不存在：{manifest}")
    if not sig_path.is_file():
        die(f"签名不存在：{sig_path}")
    token = public_path.read_text().strip()
    if public_path.is_file() and not token.startswith("-----"):
        public_raw = base64.b64decode(token)
    else:
        die(f"公钥文件须是 base64 单行裸公钥：{public_path}")
    try:
        signature = base64.b64decode(sig_path.read_text().strip(), validate=True)
    except Exception:
        die(f"签名文件不是合法 base64：{sig_path}")
    ok = verify_raw(public_raw, manifest.read_bytes(), signature)
    if ok:
        print(f"验签通过：{manifest}")
    else:
        die(f"验签失败：{manifest}")


def main() -> int:
    parser = argparse.ArgumentParser(description="清单 Ed25519 签名工具")
    sub = parser.add_subparsers(dest="command", required=True)

    p_keygen = sub.add_parser(
        "generate-key",
        aliases=["keygen"],
        help="生成密钥对（私钥仅存本机）",
    )
    p_keygen.add_argument("--out", default="keys", help="输出目录，默认 keys/")

    p_sign = sub.add_parser("sign", help="给清单签名，输出 <name>.sig")
    p_sign.add_argument("manifests", nargs="+", type=Path, help="清单 JSON 文件")
    p_sign.add_argument(
        "--key",
        type=Path,
        default=Path("keys/manifest_ed25519.pem"),
        help="私钥 PEM，默认 keys/manifest_ed25519.pem",
    )

    p_pubkey = sub.add_parser("pubkey", help="打印公钥与 Kotlin 常量")
    p_pubkey.add_argument("private", type=Path)

    p_verify = sub.add_parser("verify", help="校验清单签名")
    p_verify.add_argument("public", type=Path, help="base64 裸公钥文件")
    p_verify.add_argument("manifest", type=Path)
    p_verify.add_argument("sig", type=Path)

    args = parser.parse_args()
    if args.command in ("generate-key", "keygen"):
        cmd_keygen(Path(args.out))
    elif args.command == "sign":
        cmd_sign(args.key, args.manifests)
    elif args.command == "pubkey":
        cmd_pubkey(args.private)
    elif args.command == "verify":
        cmd_verify(args.public, args.manifest, args.sig)
    return 0


if __name__ == "__main__":
    sys.exit(main())
