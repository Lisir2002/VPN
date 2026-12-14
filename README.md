# 精灵VPN

安卓端 VPN 客户端，Kotlin + Jetpack Compose，内核使用 mihomo。

- 包名：`com.riolu.vpn`
- 只构建 `arm64-v8a`
- 内核本体不进安装包，首次使用时按版本清单下载并校验
- 安装包里只有系统字体，宋体等字体做成资源包放发布页，需要时按需下载
- 应用自身也按发布页更新，走同一套线路选择

## 目录

| 路径 | 内容 |
| --- | --- |
| `app/` | 应用工程（界面、数据、内核接入） |
| `fonts.json` | 字体资源包清单（包体、体积、摘要），与 `FontPacks.kt` 保持一致 |
| `scripts/pack-fonts.sh` | 打包字体资源包并打印体积与摘要 |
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

## 字体资源包

安装包只带系统字体。宋体这类需要完整字形的字体打成资源包，放在发布页的 `v0.0.1-fonts` 标签下，
应用内「外观 → 字体」点选时提示体积并下载，下完校验摘要、解压到私有目录，之后按文件取字；随时可删。

发布或更新资源包：

```bash
# 原始字形放在 fonts-original/，不入库
./scripts/pack-fonts.sh serif          # 输出 build/fontpack/serif.zip 与体积、摘要

gh release upload v0.0.1-fonts build/fontpack/serif.zip fonts.json -R Lisir2002/VPN --clobber
```

体积或摘要变了要同步改三处：`FontPacks.kt` 的 `sizeBytes` 与 `sha256`、`fonts.json`、以及上面这条上传命令的文件。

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
