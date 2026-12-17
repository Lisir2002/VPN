# Linux 环境 rootfs 构建与维护

Linux 环境使用的 Alpine rootfs 由项目自己构建、校验和发布，内置 PostgreSQL 19、pgvector、curl 与 busybox 等运行时组件，安装后不再依赖首次 `apk add` 联网装包。

## 目录与产物

| 路径 | 作用 |
| --- | --- |
| `scripts/rootfs/packages.txt` | 固定全部 Alpine 软件包与精确版本，注释行以 `#` 开头 |
| `scripts/rootfs/Dockerfile` | 固定基础镜像摘要，安装包并校验 PostgreSQL 19、pgvector、curl、busybox 与初始化目录 |
| `scripts/rootfs/build-rootfs.sh` | 构建/导出 rootfs，归一化压缩包并生成 SHA-256、文件清单与清单 JSON |
| `.github/workflows/rootfs.yml` | 云端构建 arm64 rootfs，发布 `rootfs-v<version>` Release |
| `app/src/main/assets/linux-env.json` | App 内置清单：rootfs 版本、地址、SHA-256、体积、代理线路与运行时库摘要 |

每个 `rootfs-v<version>` Release 包含：

- `riolu-rootfs-<version>-aarch64.tar.gz`：规范化后的 rootfs 压缩包
- `riolu-rootfs-<version>-aarch64.tar.gz.sha256`：压缩包 SHA-256
- `riolu-rootfs-<version>-aarch64.files.txt`：按路径排序的文件清单（路径、类型、权限、体积）
- `riolu-rootfs-manifest.json`：版本、Alpine 版本、架构、SHA-256、体积、文件数、PostgreSQL/pgvector 版本与全部包版本映射

rootfs 内同时写入 `/etc/riolu-rootfs-release`，记录版本、Alpine、架构与 PostgreSQL/pgvector 版本。

## 构建与发布

云端构建（推荐）：

```bash
gh workflow run rootfs.yml -R Lisir2002/VPN --ref main -f version=1.0.0
```

也可以推送 `rootfs-v1.0.0` 标签触发构建。工作流会启用 arm64 仿真，用固定镜像摘要构建 47 个固定版本包，执行版本与文件存在性检查，导出的压缩包经过时间戳、属主和 gzip 头归一化，重复构建结果稳定。

本地验证（不需要 Docker 或 arm64 机器）：

```bash
# 先在本地 x86_64 Alpine rootfs 中安装 packages.txt 里的包，再复用同一套打包逻辑
bash scripts/rootfs/build-rootfs.sh --version 1.0.0 --arch x86_64 --from-dir /path/to/rootfs --out dist
```

本地验证用于检查打包脚本、清单与确定性输出；正式 arm64 产物由云端工作流构建并校验 ELF 架构。

## App 接入

`app/src/main/assets/linux-env.json` 的 `rootfs` 字段包含：

- `version`：rootfs 版本，预置成功后会写入 rootfs 的 `/var/lib/riolu/.runtime`
- `alpine`、`postgres`、`pgvector`：界面展示与兼容性说明
- `url`、`sha256`、`size`：GitHub 直连地址与校验信息
- `mirrors`：GitHub 前缀代理线路；设置里关闭公共下载镜像时只使用直连地址

产物更新后把真实的 SHA-256、体积与 URL 回填到清单；应用更新逻辑会忽略 `rootfs-*` 标签，避免环境包发布被误判为应用新版本。

## 预置、升级与数据保护

- 首次安装：下载校验后解包到暂存目录，检查内置 PostgreSQL 与 pgvector 文件；预置前先在 rootfs 的 `passwd`/`group` 补齐运行 uid，准备 `/var/lib/riolu` 与 PGDATA 目录权限；组件齐全时只在本机执行 `initdb`、配置、启动、建库建表与 schema 迁移，不默认调用 `apk add`。
- 旧环境包：缺少内置组件时保留镜像与官方源安装兜底；仍失败时把退出码、超时标记、缺失组件、软件源与 `apk.log` / `initdb.log` / `postgres.log` 尾部写入错误详情，不会出现空白报错。
- 升级 rootfs：替换前校验旧 PGDATA 主版本，把 `/var/lib/riolu`（含 `pgdata` 与记忆数据）复制进新 rootfs 暂存目录并逐文件校验路径、类型、体积与 SHA-256；旧环境目录暂存用于回滚。
- 幂等与回滚：初始化或迁移失败时删除新环境并恢复旧环境与旧预置标记；成功后才清理备份。数据库已运行时跳过启动，升级后 `.runtime` 与清单版本不一致会重新执行幂等迁移。
