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
| `fonts/` | 字体资源包与清单 `fonts.json`，应用运行时按清单加载 |
| `scripts/fonts-manifest.py` | 按 `fonts/` 里的压缩包重写清单（体积、摘要自动算） |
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

## 界面约定

- 顶栏统一用 `ui/components/RioluTopBar.kt`：高度、左右留白、状态栏留白都在组件里，页面只传标题、副标题、返回动作与右侧按钮。
- 根布局不要再加 `statusBarsPadding`，状态栏由顶栏负责；主壳层的 `Scaffold` 关闭了系统栏内边距，底栏自己让出导航栏。
- 搜索一律挂在顶栏上：页面建一份 `rememberSearchState()`，传给 `RioluTopBar(search = ...)`，列表用 `search.query` 过滤。顶栏负责搜索按钮、展开与收起动画、清空关键词、返回键优先收起，页面不再自己画搜索框。
- 页面顺序固定为「顶栏 → 滚动内容」，需要悬浮按钮时叠在内容之上、底栏之下。
- 卡片不描边：`RioluCard` 与节点卡统一用 `cardFill(tokens)` 的竖向渐变（顶部抬亮 3.5%），靠卡面与背景的明度差分层。选中态需要标记时再加描边，未选中一律不加，避免深色底上出现一圈亮线。
- 底部只有一颗液态玻璃胶囊，定义在 `ui/components/GlassBottomBar.kt` 的 `GlassCapsule`：主界面底栏（`GlassBottomBar`）和子页面底部操作条（`GlassActionBar`）都是它，高度取 `GlassBarTokens.actionHeight`，材质、折射、边距、外投影只在这里定一次。
- 玻璃只采样页面内容：内容层挂 `hazeSource`，`GlassBarCanvas` 和胶囊都画在采样层外面，否则渐变色会被揉进材质里，折射看不出来。

## 字体资源包

安装包只带系统字体。其余字体打成压缩包放在仓库的 `fonts/` 目录，配一份 `fonts.json` 清单：
客户端启动时（以及打开主题页时）拉这份清单，按清单里的地址下载、按摘要校验、解压到私有目录后按文件取字。

**加一款字体只需要三步，不用改代码、不用重新发版：**

```bash
# 1. 把字体压缩包放进 fonts/（里面放 ttf/otf，OFL 等可再分发授权）
cp 某字体.zip fonts/newfont.zip

# 2. 重算清单：新包自动补一条，已登记的包保留名称与说明
python3 scripts/fonts-manifest.py

# 3. 手改 fonts/fonts.json 里新包的中文名与说明，然后提交
git add fonts && git commit -m "新增某某字体资源包" && git push
```

推送后用户打开「我的 → 主题 → 字体」就能看到新字体，点击下载即可，应用无需更新。
清单里的 `base` 指向仓库 `fonts/` 目录的原始地址，包也可以改成发布页直链（填 `url` 字段覆盖 `base + file`）。

字体授权一律记在 `fonts/LICENSES.md`，新增字体记得补一行。
早前发过的 `v0.0.1-fonts` 发布页是这套做法的前身，现在应用只读仓库目录，那个发布页可以不用管。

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
