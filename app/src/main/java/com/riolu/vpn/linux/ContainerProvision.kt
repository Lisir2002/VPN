package com.riolu.vpn.linux

import java.io.File

/**
 * 容器初始化时预置 PostgreSQL 向量数据库所需的脚本。
 *
 * 第一次初始化会安装 postgresql19 与 postgresql-pgvector，并在 rootfs 的
 * /var/lib/riolu/pgdata 创建数据目录与记忆表；终端、工具和记忆功能共用同一个容器。
 */
internal object ContainerProvision {

    const val PGDATA = "/var/lib/riolu/pgdata"
    const val PGPORT = "54329"
    const val DATABASE = "riolu_memory"
    const val MARKER = "/var/lib/riolu/.provisioned"
    const val SCHEMA_VERSION = 1

    fun markerFile(rootfsDir: File): File = File(rootfsDir, MARKER.removePrefix("/"))

    /** 容器用户与软件包安装脚本：以 root 角色运行，给运行时 uid 建一条 guest 账号供 PostgreSQL 使用 */
    fun packageScript(runtimeUid: Int): String = """
        set -e
        grep -q ":x:$runtimeUid:" /etc/passwd 2>/dev/null || echo "riolu:x:$runtimeUid:$runtimeUid:Riolu Container:/root:/bin/sh" >> /etc/passwd
        grep -q ":x:$runtimeUid:" /etc/group 2>/dev/null || echo "riolu:x:$runtimeUid:" >> /etc/group
        mkdir -p /var/lib/riolu
        apk add --no-cache postgresql19 postgresql-pgvector >/var/lib/riolu/apk.log 2>&1 || {
          tail -n 30 /var/lib/riolu/apk.log
          exit 1
        }
    """.trimIndent()

    /** 数据库初始化脚本：以普通容器用户运行，初始化数据目录并建好向量表和索引 */
    fun databaseInitScript(): String = """
        set -e
        PGDATA="$PGDATA"
        mkdir -p /var/lib/riolu "$PGDATA"
        if [ ! -f "$PGDATA/PG_VERSION" ]; then
          /usr/bin/initdb -D "$PGDATA" -U postgres --auth=trust --encoding=UTF8 --locale=C >/var/lib/riolu/initdb.log 2>&1 || {
            tail -n 30 /var/lib/riolu/initdb.log
            exit 1
          }
        fi
        if ! grep -q "riolu-memory" "$PGDATA/postgresql.conf"; then
          printf '\n# riolu-memory\nlisten_addresses = %s\nport = $PGPORT\nunix_socket_directories = %s\nshared_buffers = 16MB\nmax_connections = 20\n' "''" "'/tmp'" >> "$PGDATA/postgresql.conf"
        fi
        /usr/bin/pg_ctl -D "$PGDATA" -l /var/lib/riolu/postgres.log -w start >/dev/null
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
CREATE INDEX IF NOT EXISTS riolu_memories_embedding_idx
  ON riolu_memories USING hnsw (embedding vector_cosine_ops);
SQL
        mkdir -p /var/lib/riolu
        echo "$SCHEMA_VERSION" > "$MARKER"
    """.trimIndent()

    /** 执行一次记忆库 SQL：启动数据库、跑查询或写入、关闭数据库 */
    fun queryScript(sql: String, tupleOnly: Boolean = false): String {
        val flags = if (tupleOnly) "-qAt -F '\t'" else "-q -P pager=off"
        return """
            set -e
            PGDATA="$PGDATA"
            /usr/bin/pg_ctl -D "${'$'}PGDATA" status >/dev/null 2>&1 && /usr/bin/pg_ctl -D "${'$'}PGDATA" -m fast -w stop >/dev/null 2>&1 || true
            /usr/bin/pg_ctl -D "${'$'}PGDATA" -l /var/lib/riolu/postgres.log -w start >/dev/null
            cleanup() {
              /usr/bin/pg_ctl -D "${'$'}PGDATA" -m fast -w stop >/dev/null 2>&1 || true
            }
            trap cleanup EXIT
            /usr/bin/psql -h /tmp -p $PGPORT -U postgres -d $DATABASE -v ON_ERROR_STOP=1 $flags ${shellQuote(sql)}
        """.trimIndent()
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
