# 清单签名与验签（Ed25519）

清单（`kernel.json`、`version.json`、`fonts/fonts.json`）只带 SHA-256 摘要时，
摘要与清单同通道下发，镜像可以整套替换来绕过下载校验。
因此发布前对清单原文做 Ed25519 签名，客户端内置公钥，解析前验签，
验签不过直接拒绝使用该清单。镜像只当传输通道。

## 依赖

优先 Python `cryptography`：

```bash
pip3 install cryptography
```

没有 `cryptography` 时脚本自动回退到 `openssl` 命令行（需 OpenSSL 3.x）；
两者都没有会直接报错退出。

## 生成密钥对

```bash
python3 scripts/sign-manifest.py generate-key
```

- 私钥写入 `keys/manifest_ed25519.pem`（权限 0600）。`keys/` 已列入
  `.gitignore`，**私钥绝不提交进仓库**。
- 公钥写入 `keys/manifest_ed25519.pub`（base64 单行裸公钥），并打印可直接
  粘贴进 Kotlin 的常量。
- 脚本不覆盖已有私钥；重新生成前先手动移走旧密钥。

## 给清单签名

```bash
python3 scripts/sign-manifest.py sign kernel.json fonts/fonts.json
```

- 默认使用 `keys/manifest_ed25519.pem`，可用 `--key <私钥.pem>` 指定其他私钥。
- 每个清单旁生成 `<清单名>.sig`：base64 单行的 64 字节 Ed25519 签名。
- `version.json` 由发布流程（CI）在发版时生成到发布资产目录，不入库，
  发版时对它签名即可：
  `python3 scripts/sign-manifest.py sign /path/to/release-assets/version.json`。

## 发布时必须同时上传 .sig

客户端按「清单 URL + `.sig`」同线路下载签名，两者缺一不可：

| 清单 | 签名旁路文件 |
| --- | --- |
| `kernel.json` | `kernel.json.sig` |
| `version.json` | `version.json.sig` |
| `fonts/fonts.json` | `fonts/fonts.json.sig` |

## 本地自查（可选）

```bash
python3 scripts/sign-manifest.py verify keys/manifest_ed25519.pub kernel.json kernel.json.sig
```

## 公钥状态与密钥轮换

**2026-12-15 已生成正式密钥并替换 App 公钥**：`ManifestVerifier.kt` 的
`MANIFEST_PUBLIC_KEY_BASE64` 现为正式发布公钥（私钥只留发布机，`keys/` 不入库），
仓库内清单的 `.sig` 已用正式私钥重签。日常发布无需再动公钥。

只有**轮换密钥**（私钥泄露、合规换钥等）时才替换公钥：

1. `generate-key` 生成新密钥对（先移走旧私钥），私钥离线妥善保管；
2. 把脚本打印的常量替换进 `MANIFEST_PUBLIC_KEY_BASE64`；
3. 用新私钥重签全部清单（含发版时的 `version.json`）并随包上传 `.sig`；
4. `git status` 确认没有 `keys/` 或任何私钥文件出现在变更里。

## 客户端行为

- `KernelUpdater`：下载 `kernel.json` 与 `.sig`，`ManifestVerifier` 验签通过才
  交给 `KernelPackage` 解析；失败则该线路判失败，全部失败时 `latest()` 失败回退。
- `AppUpdater`：`version.json` 同理。
- `FontCatalog`：`fonts/fonts.json` 同理。
- 验签使用下载的**原始字节**；失败记 `RioluLogger` 日志并走失败路径，
  不静默继续、不使用未通过验签的清单。
