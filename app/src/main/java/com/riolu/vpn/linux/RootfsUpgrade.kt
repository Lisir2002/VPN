package com.riolu.vpn.linux

import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.TreeMap

/**
 * rootfs 升级时对用户记忆数据的保护。
 *
 * 新环境包解到暂存目录后，把旧环境里的 /var/lib/riolu（包含 PGDATA、日志和
 * 初始化标记）复制到新目录并逐文件校验；校验通过才替换正式目录，旧目录保留到
 * 记忆库迁移成功后再清理。升级失败时还能靠旧目录回滚，不破坏原有记忆数据。
 */
internal object RootfsUpgrade {

    const val DATA_DIR = "var/lib/riolu"
    const val PGDATA_DIR = "var/lib/riolu/pgdata"

    data class DataStats(
        val files: Int,
        val directories: Int,
        val bytes: Long,
    )

    class UpgradeException(message: String) : Exception(message)

    /** 读取旧环境 PGDATA 的主版本；还没初始化过返回 null */
    fun pgVersion(rootfsDir: File): Int? {
        val file = File(rootfsDir, "$PGDATA_DIR/PG_VERSION")
        if (!file.isFile) return null
        return runCatching { file.readText().trim().toIntOrNull() }.getOrNull()
    }

    /**
     * 检查旧数据目录能不能被内置的 PostgreSQL 直接挂载。
     * 主版本不一致时不做跨主版本升级，直接取消升级并保留原数据。
     */
    fun pgVersionError(oldRootfs: File, bundledMajor: Int): String? {
        val existing = pgVersion(oldRootfs) ?: return null
        if (existing == bundledMajor) return null
        return "记忆库数据版本 PostgreSQL $existing 与内置 PostgreSQL $bundledMajor 不一致，升级已取消，原环境与记忆数据未改动"
    }

    /**
     * 把旧环境的持久化数据复制到新 rootfs 的暂存目录并校验。
     * 旧环境没有数据目录时返回空统计；复制或校验失败抛出 [UpgradeException]。
     */
    fun preserveData(oldRootfs: File, stagingRootfs: File): DataStats {
        val source = File(oldRootfs, DATA_DIR)
        if (!source.exists()) return DataStats(0, 0, 0)
        val target = File(stagingRootfs, DATA_DIR)
        try {
            if (!target.isDirectory && !target.mkdirs()) {
                throw UpgradeException("无法创建记忆数据目录")
            }
            copyTree(source, target)
            return verifyCopy(source, target)
        } catch (error: UpgradeException) {
            throw error
        } catch (error: Throwable) {
            throw UpgradeException("备份记忆数据失败：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    private fun copyTree(source: File, target: File) {
        val sourcePath = source.toPath()
        val targetPath = target.toPath()
        Files.walkFileTree(
            sourcePath,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val relative = sourcePath.relativize(dir)
                    val out = targetPath.resolve(relative).toFile()
                    if (!out.isDirectory && !out.mkdirs()) {
                        throw UpgradeException("无法创建目录：" + relative)
                    }
                    val src = dir.toFile()
                    runCatching {
                        out.setReadable(src.canRead(), false)
                        out.setWritable(src.canWrite(), false)
                        out.setExecutable(src.canExecute(), false)
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val relative = sourcePath.relativize(file)
                    val out = targetPath.resolve(relative)
                    out.parent?.let { if (!Files.isDirectory(it)) Files.createDirectories(it) }
                    if (attrs.isSymbolicLink) {
                        val link = Files.readSymbolicLink(file)
                        Files.deleteIfExists(out)
                        Files.createSymbolicLink(out, link)
                    } else {
                        runCatching {
                            Files.copy(
                                file,
                                out,
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                java.nio.file.StandardCopyOption.COPY_ATTRIBUTES,
                            )
                        }.getOrElse {
                            Files.copy(file, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    /** 逐文件核对相对路径、类型、体积与 SHA-256，同时统计目录数量 */
    internal fun verifyCopy(source: File, target: File): DataStats {
        val expected = collectTree(source)
        val actual = collectTree(target)
        val missing = expected.keys.firstOrNull { it !in actual.keys }
        if (missing != null) {
            throw UpgradeException("记忆数据备份校验失败：缺少 $missing")
        }
        for ((relative, want) in expected) {
            val got = actual.getValue(relative)
            if (want.kind != got.kind) {
                throw UpgradeException("记忆数据备份校验失败：$relative 类型不一致")
            }
            if (want.kind == 'L') {
                if (want.link != got.link) {
                    throw UpgradeException("记忆数据备份校验失败：$relative 链接目标不一致")
                }
                continue
            }
            if (want.size != got.size) {
                throw UpgradeException("记忆数据备份校验失败：$relative 体积不一致")
            }
            if (want.sha256 != got.sha256) {
                throw UpgradeException("记忆数据备份校验失败：$relative 内容不一致")
            }
        }
        val directories = countDirectories(target)
        val files = expected.size
        val bytes = expected.values.sumOf { it.size }
        return DataStats(files, directories, bytes)
    }

    internal data class Entry(
        val kind: Char,
        val size: Long,
        val sha256: String,
        val link: String,
    )

    private fun collectTree(root: File): TreeMap<String, Entry> {
        val result = TreeMap<String, Entry>()
        val rootPath = root.toPath()
        Files.walkFileTree(
            rootPath,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val relative = rootPath.relativize(file).toString().replace(File.separatorChar, '/')
                    if (attrs.isSymbolicLink) {
                        val link = runCatching { Files.readSymbolicLink(file).toString() }.getOrDefault("")
                        result[relative] = Entry('L', 0L, "", link)
                    } else if (attrs.isRegularFile) {
                        result[relative] = Entry('F', attrs.size(), sha256(file.toFile()), "")
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return result
    }

    private fun countDirectories(root: File): Int {
        var count = 0
        Files.walkFileTree(
            root.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != root.toPath()) count += 1
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return count
    }

    /** 校验使用与安装包一致的 SHA-256 算法，避免依赖 Android 专属实现 */
    internal fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}