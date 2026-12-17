package com.riolu.vpn.linux

import java.io.File

/**
 * 容器初始化时预置 PostgreSQL 向量数据库所需的脚本。
 *
 * rootfs 已内置 postgresql19 与 postgresql-pgvector，首次初始化只在本机创建
 * /var/lib/riolu/pgdata、启动数据库并建库建表；旧 rootfs 缺少组件时才走 apk
 * 兜底安装。终端、工具和记忆功能共用同一个容器。
 */
internal object ContainerProvision {

    const val DATA_DIR = "/var/lib/riolu"
    const val PGDATA = "/var/lib/riolu/pgdata"
    const val PGPORT = "54329"
    const val DATABASE = "riolu_memory"
    const val MARKER = "/var/lib/riolu/.provisioned"
    const val RUNTIME_MARKER = "/var/lib/riolu/.runtime"
    const val MIRROR_MARKER = "/var/lib/riolu/.apk-mirror"
    const val SHM_LIB = "/usr/lib/libriolu_shm.so"
    const val SCHEMA_VERSION = 4
    const val BUNDLED_PG_MAJOR = 19
    const val BUNDLED_POSTGRES = "19.0-r1"
    const val BUNDLED_PGVECTOR = "0.8.7-r0"
    /** 官方软件源，镜像安装失败时兜底重试 */
    const val OFFICIAL_REPOS = "https://dl-cdn.alpinelinux.org/alpine"

    fun markerFile(rootfsDir: File): File = File(rootfsDir, MARKER.removePrefix("/"))

    /** 读取根文件系统里已完成的表结构版本，旧版容器或未预置时为 0 */
    fun markerSchema(rootfsDir: File): Int {
        val file = markerFile(rootfsDir)
        if (!file.isFile) return 0
        return runCatching { file.readText().trim().toIntOrNull() ?: 0 }.getOrDefault(0)
    }

    fun runtimeMarkerFile(rootfsDir: File): File = File(rootfsDir, RUNTIME_MARKER.removePrefix("/"))

    /** 记录完成预置时的 rootfs 版本；升级 rootfs 后版本变化会触发重新迁移检查 */
    fun runtimeMarker(rootfsDir: File): String {
        val file = runtimeMarkerFile(rootfsDir)
        if (!file.isFile) return ""
        return runCatching { file.readText().trim() }.getOrDefault("")
    }

    /** 表结构已是当前版本，且预置记录对应当前 rootfs 版本 */
    fun isProvisioned(rootfsDir: File, runtimeVersion: String): Boolean =
        markerSchema(rootfsDir) == SCHEMA_VERSION &&
            runtimeVersion.isNotBlank() &&
            runtimeMarker(rootfsDir) == runtimeVersion

    /**
     * 检查 rootfs 里是否已经带有 PostgreSQL 与 pgvector 运行文件。
     *
     * 新环境包在构建时内置好组件，这里只查文件是否存在；旧环境包没有内置时会
     * 返回缺失列表，由调用方决定走兼容安装还是给出明确诊断。
     */
    fun missingBundledComponents(rootfsDir: File): List<String> = buildList {
        val required = listOf(
            "usr/libexec/postgresql/postgres",
            "usr/libexec/postgresql/initdb",
            "usr/libexec/postgresql/pg_ctl",
            "usr/libexec/postgresql/psql",
            "usr/lib/postgresql19/vector.so",
            "usr/share/postgresql19/extension/vector.control",
        )
        required.forEach { path ->
            if (!existsInRootfs(rootfsDir, path)) add("/$path")
        }
    }

    fun hasPostgresRuntime(rootfsDir: File): Boolean = missingBundledComponents(rootfsDir).isEmpty()

    private fun existsInRootfs(rootfsDir: File, relativePath: String): Boolean {
        val file = File(rootfsDir, relativePath)
        if (file.exists()) return true
        val path = file.toPath()
        if (!java.nio.file.Files.isSymbolicLink(path)) return false
        val target = runCatching { java.nio.file.Files.readSymbolicLink(path).toString() }.getOrNull() ?: return false
        if (target.startsWith("/")) {
            return File(rootfsDir, target.removePrefix("/")).exists()
        }
        return file.parentFile?.let { File(it, target).exists() } ?: false
    }

    /**
     * 安装用户态 SysV 共享内存兼容库。
     *
     * Android/proot 可能直接拒绝 shmget，而 PostgreSQL 即使主共享内存使用 mmap，
     * 仍需要一个很小的 SysV 段做进程发现，因此该库必须在 initdb 与 postgres 启动前就位。
     */
    fun installShim(rootfsDir: File, source: File): Boolean = runCatching {
        if (!source.isFile || source.length() == 0L) return false
        val target = File(rootfsDir, SHM_LIB.removePrefix("/"))
        target.parentFile?.mkdirs()
        source.inputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        target.setReadable(true, false)
        target.setExecutable(true, false)
        true
    }.getOrDefault(false)

    fun shmPreloadExport(): String = """
        if [ -f "$SHM_LIB" ]; then
          export LD_PRELOAD="$SHM_LIB${'$'}{LD_PRELOAD:+:${'$'}LD_PRELOAD}"
        fi
    """.trimIndent()

    /**
     * 把容器内的 apk 软件源切换成可用的国内镜像。
     *
     * 逐个探测镜像上的 APKINDEX，优先阿里云、腾讯云、清华、中科大与华为云，
     * 都不通时保留原有官方源。成功后写入标记，后续安装不再重复探测。
     */
    fun mirrorScript(): String = """
        set -e
        [ -f $MIRROR_MARKER ] && exit 0
        mkdir -p /var/lib/riolu /etc/apk
        VER="v$(cut -d. -f1,2 /etc/alpine-release 2>/dev/null || echo 3.25)"
        case "${'$'}VER" in
          v[0-9]*.[0-9]*) ;;
          *) VER="v3.25" ;;
        esac
        ARCH="$(apk --print-arch 2>/dev/null || uname -m)"
        [ -n "${'$'}ARCH" ] || ARCH="aarch64"
        CHOSEN=""
        for BASE in \
          https://mirrors.aliyun.com/alpine \
          https://mirrors.cloud.tencent.com/alpine \
          https://mirrors.tuna.tsinghua.edu.cn/alpine \
          https://mirrors.ustc.edu.cn/alpine \
          https://repo.huaweicloud.com/alpine \
          http://mirrors.aliyun.com/alpine \
          http://mirrors.cloud.tencent.com/alpine \
          http://mirrors.ustc.edu.cn/alpine \
          https://dl-cdn.alpinelinux.org/alpine; do
          if wget -q -T 5 -O /dev/null "${'$'}BASE/${'$'}VER/main/${'$'}ARCH/APKINDEX.tar.gz" 2>/dev/null && \
             wget -q -T 5 -O /dev/null "${'$'}BASE/${'$'}VER/community/${'$'}ARCH/APKINDEX.tar.gz" 2>/dev/null; then
            CHOSEN="${'$'}BASE"
            break
          fi
        done
        if [ -z "${'$'}CHOSEN" ]; then exit 0; fi
        printf '%s\n' "${'$'}CHOSEN/${'$'}VER/main" "${'$'}CHOSEN/${'$'}VER/community" > /etc/apk/repositories
        printf '%s %s\n' "${'$'}CHOSEN" "${'$'}VER" > $MIRROR_MARKER
    """.trimIndent()

    /** 切回 Alpine 官方源，镜像安装失败时兜底 */
    fun officialRepositoriesScript(): String = """
        mkdir -p /etc/apk /var/lib/riolu
        VER="v$(cut -d. -f1,2 /etc/alpine-release 2>/dev/null || echo 3.25)"
        case "${'$'}VER" in
          v[0-9]*.[0-9]*) ;;
          *) VER="v3.25" ;;
        esac
        printf '%s\n' "$OFFICIAL_REPOS/${'$'}VER/main" "$OFFICIAL_REPOS/${'$'}VER/community" > /etc/apk/repositories
        rm -f $MIRROR_MARKER
    """.trimIndent()

    private fun passwdEntry(runtimeUid: Int): String =
        "riolu:x:$runtimeUid:$runtimeUid:Riolu Container:/root:/bin/sh"

    private fun groupEntry(runtimeUid: Int): String = "riolu:x:$runtimeUid:"

    /**
     * 宿主 rootfs 内补运行时用户条目，并准备记忆库目录。
     *
     * 解包后的 rootfs 仍在应用数据目录内，直接写本机文件可保留后续会话与重试结果；
     * 返回值只表示本机文件写入是否成功，容器内权限映射由 [userSetupScript] 完成。
     */
    fun ensureContainerUser(rootfsDir: File, runtimeUid: Int): Boolean = runCatching {
        val etc = File(rootfsDir, "etc")
        etc.mkdirs()
        val passwd = File(etc, "passwd")
        val group = File(etc, "group")
        if (!passwd.isFile) passwd.writeText("root:x:0:0:root:/root:/bin/sh\n")
        if (!group.isFile) group.writeText("root:x:0:\n")
        appendIfMissing(passwd, passwdEntry(runtimeUid))
        appendIfMissing(group, groupEntry(runtimeUid))
        val dataDir = File(rootfsDir, DATA_DIR.removePrefix("/"))
        dataDir.mkdirs()
        dataDir.setReadable(true, false)
        dataDir.setExecutable(true, false)
        dataDir.setWritable(true, false)
        val pgData = File(rootfsDir, PGDATA.removePrefix("/"))
        pgData.mkdirs()
        pgData.setReadable(true, false)
        pgData.setExecutable(true, false)
        pgData.setWritable(true, false)
        true
    }.getOrDefault(false)

    /** 容器内是否已存在该运行时 uid 的用户条目 */
    fun hasContainerUser(rootfsDir: File, runtimeUid: Int): Boolean =
        hasContainerPasswd(rootfsDir, runtimeUid) && hasContainerGroup(rootfsDir, runtimeUid)

    fun hasContainerPasswd(rootfsDir: File, runtimeUid: Int): Boolean = runCatching {
        File(rootfsDir, "etc/passwd").let {
            it.isFile && it.readLines().any { line -> line.startsWith("riolu:x:$runtimeUid:") }
        }
    }.getOrDefault(false)

    fun hasContainerGroup(rootfsDir: File, runtimeUid: Int): Boolean = runCatching {
        File(rootfsDir, "etc/group").let {
            it.isFile && it.readLines().any { line -> line.startsWith("riolu:x:$runtimeUid:") }
        }
    }.getOrDefault(false)

    private fun appendIfMissing(file: File, line: String) {
        val existing = file.readText()
        if (existing.lines().any { it == line }) return
        val needsNewline = existing.isNotEmpty() && !existing.endsWith("\n")
        file.appendText(if (needsNewline) "\n$line\n" else "$line\n")
    }

    /**
     * 容器内用户与目录准备脚本：以 fakeRoot 运行，给运行时 uid 补 passwd/group 条目，
     * 并把记忆库目录归属到该 uid，避免 PostgreSQL 初始化时查不到当前用户。
     */
    fun userSetupScript(runtimeUid: Int): String = """
        set -e
        mkdir -p $DATA_DIR "$PGDATA"
        grep -q ":x:$runtimeUid:" /etc/passwd 2>/dev/null || echo '${passwdEntry(runtimeUid)}' >> /etc/passwd
        grep -q ":x:$runtimeUid:" /etc/group 2>/dev/null || echo '${groupEntry(runtimeUid)}' >> /etc/group
        chown -R $runtimeUid:$runtimeUid $DATA_DIR 2>/dev/null || true
        chmod 755 $DATA_DIR
        chmod 700 "$PGDATA"
    """.trimIndent()

    /**
     * 容器用户与软件包安装脚本：以 root 角色运行，先补齐用户条目与目录，再安装 PostgreSQL。
     *
     * 下载缓存保留在 /var/lib/riolu/apk-cache，网络缓慢或中途失败后重试不必从头下载；
     * apk 输出同时写入 apk.log 并回传会话，超时被杀时宿主仍能读取日志尾部定位原因。
     */
    fun packageScript(runtimeUid: Int): String = """
        ${userSetupScript(runtimeUid)}
        set -o pipefail
        mkdir -p $DATA_DIR/apk-cache
        : > $DATA_DIR/apk.log
        install_packages() {
          apk add --cache-dir $DATA_DIR/apk-cache --cache-packages --timeout 60 postgresql19 postgresql-pgvector curl 2>&1 | tee -a $DATA_DIR/apk.log
        }
        if ! install_packages; then
          sleep 2
          if ! install_packages; then
            echo "__APK_INSTALL_FAILED__"
            tail -n 40 $DATA_DIR/apk.log
            exit 1
          fi
        fi
    """.trimIndent()

    /** 数据库初始化与结构迁移脚本：以普通容器用户运行，重复执行不会丢数据 */
    fun databaseInitScript(runtimeVersion: String): String = """
        set -e
        PGDATA="$PGDATA"
        ${shmPreloadExport()}
        mkdir -p /var/lib/riolu "$PGDATA"
        PG_BIN=/usr/libexec/postgresql
        if [ -f "${'$'}PG_BIN/postgres" ] && [ ! -f "${'$'}PG_BIN/postgres.real" ]; then
          mv "${'$'}PG_BIN/postgres" "${'$'}PG_BIN/postgres.real"
        fi
        if [ -f "${'$'}PG_BIN/postgres.real" ]; then
          cat > "${'$'}PG_BIN/postgres.wrap" <<'WRAP'
#!/bin/sh
case "${'$'}1" in
  -V|--version) exec /usr/libexec/postgresql/postgres.real "${'$'}@" ;;
esac
FIRST="${'$'}1"
if [ "${'$'}#" -gt 0 ]; then shift; fi
exec /usr/libexec/postgresql/postgres.real "${'$'}FIRST" -c shared_memory_type=mmap -c dynamic_shared_memory_type=mmap "${'$'}@"
WRAP
          chmod 755 "${'$'}PG_BIN/postgres.wrap"
          mv "${'$'}PG_BIN/postgres.wrap" "${'$'}PG_BIN/postgres"
        fi
        if [ ! -f "$PGDATA/PG_VERSION" ]; then
          /usr/bin/initdb -D "$PGDATA" -U postgres --auth=trust --encoding=UTF8 --locale=C -c shared_memory_type=mmap -c dynamic_shared_memory_type=mmap >/var/lib/riolu/initdb.log 2>&1 || {
            tail -n 30 /var/lib/riolu/initdb.log
            exit 1
          }
        fi
        if ! grep -q "riolu-memory" "$PGDATA/postgresql.conf"; then
          printf '\n# riolu-memory\nlisten_addresses = %s\nport = $PGPORT\nunix_socket_directories = %s\nshared_buffers = 16MB\nmax_connections = 20\n' "''" "'/tmp'" >> "$PGDATA/postgresql.conf"
        fi
        if ! grep -Eq "^[[:space:]]*shared_memory_type[[:space:]]*=" "$PGDATA/postgresql.conf"; then
          printf '\n# riolu-shm\nshared_memory_type = mmap\n' >> "$PGDATA/postgresql.conf"
        fi
        if ! grep -Eq "^[[:space:]]*dynamic_shared_memory_type[[:space:]]*=" "$PGDATA/postgresql.conf"; then
          printf 'dynamic_shared_memory_type = mmap\n' >> "$PGDATA/postgresql.conf"
        fi
        if ! /usr/bin/pg_ctl -D "$PGDATA" status >/dev/null 2>&1; then
          /usr/bin/pg_ctl -D "$PGDATA" -l /var/lib/riolu/postgres.log -w start >/dev/null || {
            tail -n 30 /var/lib/riolu/postgres.log 2>/dev/null || true
            exit 1
          }
        fi
        cleanup() {
          /usr/bin/pg_ctl -D "$PGDATA" -m fast -w stop >/dev/null 2>&1 || true
        }
        trap cleanup EXIT
        /usr/bin/psql -h /tmp -p $PGPORT -U postgres -d postgres -v ON_ERROR_STOP=1 -c "CREATE DATABASE $DATABASE;" >/dev/null 2>&1 || true
        /usr/bin/psql -h /tmp -p $PGPORT -U postgres -d $DATABASE -v ON_ERROR_STOP=1 >/dev/null <<'SQL'
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE IF NOT EXISTS riolu_memories (
  id BIGSERIAL PRIMARY KEY,
  content TEXT NOT NULL,
  embedding vector(256) NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS kind TEXT NOT NULL DEFAULT 'fact';
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS importance REAL NOT NULL DEFAULT 0.5;
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS source TEXT NOT NULL DEFAULT '';
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS content_hash TEXT NOT NULL DEFAULT '';
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS access_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS last_accessed TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now();
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS active BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS workspace_id TEXT NOT NULL DEFAULT 'default';
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS scope TEXT NOT NULL DEFAULT 'workspace';
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS scope_key TEXT NOT NULL DEFAULT 'default';
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS parent_workspace_id TEXT;
ALTER TABLE riolu_memories ADD COLUMN IF NOT EXISTS promoted_from TEXT NOT NULL DEFAULT '';
UPDATE riolu_memories SET workspace_id = 'default' WHERE workspace_id IS NULL OR workspace_id = '';
UPDATE riolu_memories SET scope = 'workspace' WHERE scope IS NULL OR scope = '';
UPDATE riolu_memories SET scope_key = workspace_id WHERE scope = 'workspace' AND (scope_key IS NULL OR scope_key = '' OR scope_key = 'default');
UPDATE riolu_memories SET parent_workspace_id = workspace_id WHERE scope = 'conversation' AND (parent_workspace_id IS NULL OR parent_workspace_id = '');
UPDATE riolu_memories SET parent_workspace_id = NULL WHERE scope = 'workspace' AND parent_workspace_id = '';
CREATE INDEX IF NOT EXISTS riolu_memories_workspace_idx ON riolu_memories(workspace_id);
CREATE INDEX IF NOT EXISTS riolu_memories_scope_idx ON riolu_memories(scope, scope_key, active);
UPDATE riolu_memories SET content_hash = encode(sha256(convert_to(regexp_replace(lower(btrim(content, E' \t\r\n')), '\s+', ' ', 'g'), 'UTF8')), 'hex') WHERE content_hash = '';
DROP INDEX IF EXISTS riolu_memories_embedding_idx;
CREATE INDEX riolu_memories_embedding_idx
  ON riolu_memories USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 128);
CREATE INDEX IF NOT EXISTS riolu_memories_kind_idx ON riolu_memories(kind);
CREATE INDEX IF NOT EXISTS riolu_memories_hash_idx ON riolu_memories(content_hash);
CREATE TABLE IF NOT EXISTS riolu_memory_promotions (
  id BIGSERIAL PRIMARY KEY,
  content TEXT NOT NULL,
  kind TEXT NOT NULL DEFAULT 'fact',
  importance REAL NOT NULL DEFAULT 0.5,
  content_hash TEXT NOT NULL DEFAULT '',
  target_scope TEXT NOT NULL DEFAULT 'global',
  source_conversation_id TEXT NOT NULL DEFAULT '',
  source_memory_id BIGINT NOT NULL DEFAULT 0,
  promoted_from TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'pending',
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  decided_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS riolu_memory_promotions_status_idx ON riolu_memory_promotions(status, created_at);
SQL
        mkdir -p /var/lib/riolu
        echo "$SCHEMA_VERSION" > "$MARKER"
        printf '%s\n' ${shellQuote(runtimeVersion)} > $RUNTIME_MARKER
    """.trimIndent()

    /** 执行一次记忆库 SQL：启动数据库、跑查询或写入、关闭数据库 */
    fun queryScript(sql: String, tupleOnly: Boolean = false): String {
        val flags = if (tupleOnly) "-qAt -F '\t'" else "-q -P pager=off"
        return """
            set -e
            PGDATA="$PGDATA"
            ${shmPreloadExport()}
            /usr/bin/pg_ctl -D "${'$'}PGDATA" status >/dev/null 2>&1 && /usr/bin/pg_ctl -D "${'$'}PGDATA" -m fast -w stop >/dev/null 2>&1 || true
            /usr/bin/pg_ctl -D "${'$'}PGDATA" -l /var/lib/riolu/postgres.log -w start >/dev/null
            cleanup() {
              /usr/bin/pg_ctl -D "${'$'}PGDATA" -m fast -w stop >/dev/null 2>&1 || true
            }
            trap cleanup EXIT
            PGOPTIONS='-c hnsw.ef_search=80' /usr/bin/psql -h /tmp -p $PGPORT -U postgres -d $DATABASE -v ON_ERROR_STOP=1 $flags -c ${shellQuote(sql)}
        """.trimIndent()
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
