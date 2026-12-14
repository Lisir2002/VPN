# 精灵VPN

安卓端 VPN 客户端，Kotlin + Jetpack Compose，内核使用 mihomo。

- 包名：`com.riolu.vpn`
- 只构建 `arm64-v8a`
- 内核本体不进安装包，首次使用时按版本清单下载并校验
- 应用自身也按发布页更新，走同一套线路选择

## 目录

| 路径 | 内容 |
| --- | --- |
| `app/` | 应用工程（界面、数据、内核接入） |
| `fonts-baked/` | 已裁剪的字体子集，`app/src/main/res/font` 里的字体由它生成 |
| `kernel.json` | 内核版本清单，客户端检查更新时读取 |
| `CHANGELOG.md` | 发版说明，打 tag 时取对应段落作为发布页正文 |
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

## 权限

除联网与前台服务外，分应用代理需要列出设备上全部已装应用，清单里声明了读取应用列表的权限。
该权限随安装生效、不需要单独授权，只在打开分应用代理时读取一次，不做其它用途。

## 发版

先在 `app/build.gradle.kts` 里把版本号改好，再到 `CHANGELOG.md` 补一段说明，然后推 tag：

```bash
git tag v0.0.1-rc3
git push origin v0.0.1-rc3
```

Actions 会核对 tag 与 `versionName` 是否一致，构建正式签名包，并把 `CHANGELOG.md` 里对应段落写进 Release。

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
