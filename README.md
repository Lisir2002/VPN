# 精灵VPN

安卓端 VPN 客户端，Kotlin + Jetpack Compose，内核使用 mihomo。

- 包名：`com.riolu.vpn`
- 只构建 `arm64-v8a`
- 内核本体不进安装包，首次使用时按版本清单下载并校验

## 目录

| 路径 | 内容 |
| --- | --- |
| `app/` | 应用工程（界面、数据、内核接入） |
| `fonts-baked/` | 已裁剪的字体子集，`app/src/main/res/font` 里的字体由它生成 |
| `kernel.json` | 内核版本清单，客户端检查更新时读取 |
| `.github/workflows/` | 打 tag 自动构建并发布 |

## 构建

需要 JDK 17 与 Android SDK（`compileSdk 37`）。

```bash
./gradlew :app:assembleRelease
```

签名凭据从工程根目录的 `keystore.properties` 读取，这个文件和 `keystore/` 都不入库：

```properties
storeFile=keystore/riolu-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

## 发版

推送 `v` 开头的 tag 即可，GitHub Actions 会构建正式签名包并挂到对应的 Release 上：

```bash
git tag v0.0.1-rc2
git push origin v0.0.1-rc2
```

Actions 用到的密钥在仓库的 Settings → Secrets and variables → Actions 里配置：

| 名称 | 内容 |
| --- | --- |
| `KEYSTORE_BASE64` | `riolu-release.jks` 的 base64 |
| `KEYSTORE_PASSWORD` | 密钥库口令 |
| `KEY_ALIAS` | 密钥别名 |
| `KEY_PASSWORD` | 密钥口令 |

## 内核发布

内核以 `v*-kernel` 形式的 tag 发布，压缩包挂在 Release 上，并把版本、地址、大小与校验值写进 `kernel.json`。
客户端下载时会先探测直连与几个公共代理线路，挑最先应答的一条，中途断线自动换线续传；内容一律按清单里的 SHA-256 核对。
