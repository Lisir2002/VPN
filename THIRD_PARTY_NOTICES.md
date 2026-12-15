# 第三方组件与许可声明

本应用分发或运行时使用下列第三方组件。各组件的许可全文与版权声明见 `licenses/` 目录或对应上游仓库。

## 代理内核

| 组件 | 来源 | 许可 | 分发形式 |
| --- | --- | --- | --- |
| mihomo | https://github.com/MetaCubeX/mihomo | GNU GPL v3.0（`licenses/GPL-3.0.txt`） | `app/libs/mihomo.aar`（gomobile 绑定层）；代理内核 `libgojni-arm64-v8a.so` 由发布页按内核清单在运行时下载 |

- mihomo 的对应源代码位于上游仓库对应版本标签：https://github.com/MetaCubeX/mihomo/tags 。本应用未修改 mihomo 内核；内核的构建参数与所用上游提交记录在仓库内核构建说明中（若尚未提供，可在本仓库 Issues 索取）。
- `kernel.json` 及其签名随仓库公开，列出内核产物的 SHA-256 与下载地址。

## 应用依赖库

| 组件 | 许可 |
| --- | --- |
| AndroidX / Jetpack Compose | Apache License 2.0 |
| OkHttp / Okio | Apache License 2.0 |
| BouncyCastle（bcprov-jdk18on） | MIT 风格许可（Bouncy Castle Licence） |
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
