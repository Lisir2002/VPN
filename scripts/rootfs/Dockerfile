# 内置 PostgreSQL 与 pgvector 的 Linux 环境 rootfs。
#
# 基础镜像锁定为 Alpine 3.25.1 的多架构摘要，构建时指定 --platform linux/arm64；
# 软件包全部按 packages.txt 里的精确版本安装，构建阶段直接用 arm64 二进制执行
# 版本检查与扩展文件检查，避免出现架构不对或缺少扩展的包。
ARG BASE_IMAGE=alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e
FROM ${BASE_IMAGE}

ARG ROOTFS_VERSION=dev

COPY packages.txt /tmp/riolu-packages.txt

RUN set -eux; \
    apk add --no-cache \
      $(sed 's/#.*//' /tmp/riolu-packages.txt | xargs); \
    rm -f /tmp/riolu-packages.txt; \
    test -x /usr/libexec/postgresql/postgres; \
    test -x /usr/libexec/postgresql/initdb; \
    test -x /usr/libexec/postgresql/pg_ctl; \
    test -x /usr/libexec/postgresql/psql; \
    test -f /usr/share/postgresql19/extension/vector.control; \
    test -f /usr/lib/postgresql19/vector.so; \
    test -x /usr/bin/curl; \
    test -x /bin/busybox; \
    postgres --version | grep -q ' 19\.0'; \
    initdb --version | grep -q ' 19\.0'; \
    mkdir -p /var/lib/riolu; \
    chmod 0755 /var/lib/riolu; \
    printf 'rootfs=%s\nalpine=3.25.1\narch=aarch64\n' "$ROOTFS_VERSION" > /etc/riolu-build-info