# 第三方组件与许可声明

本应用分发或运行时使用下列第三方组件。各组件的许可全文与版权声明见 `licenses/` 目录或对应上游仓库。

## 代理内核

| 组件 | 来源 | 许可 | 分发形式 |
| --- | --- | --- | --- |
| mihomo | https://github.com/MetaCubeX/mihomo | GNU GPL v3.0（`licenses/GPL-3.0.txt`） | `app/libs/mihomo.aar`（gomobile 绑定层）；代理内核 `libgojni-arm64-v8a.so` 由发布页按内核清单在运行时下载 |

- mihomo 的对应源代码位于上游仓库对应版本标签：https://github.com/MetaCubeX/mihomo/tags 。本应用未修改 mihomo 内核；内核的构建参数与构建步骤见本仓库 `docs/kernel-build.md`，如发布产物未记录所用上游提交，可在本仓库 Issues 索取对应源码与构建信息。
- `kernel.json` 及其签名随仓库公开，列出内核产物的 SHA-256 与下载地址。
- 安装包 assets 下的 `licenses/` 内置本声明与各许可全文（`LICENSE`、`THIRD_PARTY_NOTICES.md`、`licenses/GPL-2.0.txt`、`licenses/GPL-3.0.txt`、`licenses/OFL-1.1.txt`）。

## 本地 Linux 环境

| 组件 | 来源 | 许可 | 分发形式 |
| --- | --- | --- | --- |
| PRoot | https://github.com/termux/proot | GNU GPL v2 或更高版本（licenses/GPL-2.0.txt） | app/src/main/jniLibs/arm64-v8a/libproot.so（aarch64，依赖名已改写） |
| PRoot loader | 同上 | 同上 | app/src/main/jniLibs/arm64-v8a/libproot-loader.so |
| libtalloc | https://www.samba.org/talloc | LGPL v3 或更高版本 | app/src/main/jniLibs/arm64-v8a/libtalloc.so |
| libandroid-shmem | https://github.com/termux/libandroid-shmem | BSD-3-Clause | app/src/main/jniLibs/arm64-v8a/libandroid-shmem.so |
| xterm.js | https://github.com/xtermjs/xterm.js | MIT | app/src/main/assets/xterm/xterm.js 与 xterm.css |

- 上述组件的源码与构建说明见各自上游仓库；PRoot 的改动只有依赖名改写一处，脚本在 scripts/patch-elf-needed.py。
- Linux 用户态（rootfs）不随包分发：首次使用时从 Alpine 官方镜像下载，校验 SHA-256 后解包使用，许可见 https://alpinelinux.org/legal/ 。

## 应用依赖库

| 组件 | 许可 |
| --- | --- |
| AndroidX / Jetpack Compose | Apache License 2.0 |
| OkHttp / Okio | Apache License 2.0 |
| BouncyCastle（bcprov-jdk18on） | MIT 风格许可（Bouncy Castle Licence） |
| PDFBox-Android（com.tom-roush:pdfbox-android） | Apache License 2.0 |
| haze（dev.chrisbanes.haze） | Apache License 2.0 |
| Kotlin / kotlinx.coroutines | Apache License 2.0 |

上述组件均通过 Maven（google() / mavenCentral()）引入，许可全文随包或见各上游仓库。

## 字体资源包

以下字体按 SIL Open Font License 1.1（全文见 `licenses/OFL-1.1.txt`）分发，按需下载，版权归各上游作者所有：

| 资源包 | 字体 | 上游项目 |
| --- | --- | --- |
| serif | 思源宋体 Noto Serif SC | https://github.com/notofonts/noto-cjk |
| kaiti | 霞鹜文楷 LXGW WenKai | https://github.com/lxgw/LxgwWenKai |
| smiley | 得意黑 Smiley Sans | https://github.com/atelier-anchor/smiley-sans |
| marker | 霞鹜漫黑 LXGW Marker Gothic | https://github.com/lxgw/LxgwMarkerGothic |

字体来源与授权说明另见 `fonts/LICENSES.md`。

## 本项目自身许可

本仓库自有代码采用 MIT License，见 `LICENSE`；第三方组件仍遵循其各自许可。

应用整体（含上述 GPL 与 LGPL 组件）以 GNU GPL v3 或更高版本分发：
MIT 许可的自有代码同样可以在 GPL v3 下分发，第三方组件按各自的许可条款执行。
