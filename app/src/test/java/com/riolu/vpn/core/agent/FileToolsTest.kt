package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileToolsTest {

    @Test
    fun glob匹配支持通配符递归与花括号() {
        assertTrue(ContainerGlob.matches("*.kt", "Main.kt"))
        assertTrue(ContainerGlob.matches("*.kt", "src/main/Main.kt"))
        assertFalse(ContainerGlob.matches("*.kt", "src/main/Main.java"))
        assertTrue(ContainerGlob.matches("src/**/*.ts", "src/a.ts"))
        assertTrue(ContainerGlob.matches("src/**/*.ts", "src/deep/nested/a.ts"))
        assertFalse(ContainerGlob.matches("src/**/*.ts", "lib/a.ts"))
        assertTrue(ContainerGlob.matches("*.{json,yaml}", "config.yaml"))
        assertTrue(ContainerGlob.matches("*.{json,yaml}", "dir/config.json"))
        assertFalse(ContainerGlob.matches("*.{json,yaml}", "config.toml"))
        assertTrue(ContainerGlob.matches("file?.txt", "file1.txt"))
        assertTrue(ContainerGlob.matches("[ab]?.log", "a1.log"))
        assertFalse(ContainerGlob.matches("[ab]?.log", "c1.log"))
    }

    @Test
    fun 解析补丁支持新增修改移动与删除() {
        val patch = """
            *** Begin Patch
            *** Add File: note.md
            +# 标题
            +第一行
            *** Update File: src/a.kt
            *** Move to: src/b.kt
            @@ fun foo()
                 val x = 1
            -    println("old")
            +    println("new")
            *** Delete File: old.txt
            *** End Patch
        """.trimIndent()
        val parsed = ContainerPatch.parse(patch)
        assertEquals(null, parsed.error)
        assertEquals(3, parsed.ops.size)
        val add = parsed.ops[0] as FilePatchOp.Add
        assertEquals("note.md", add.rawPath)
        assertEquals("# 标题\n第一行\n", add.content)
        val update = parsed.ops[1] as FilePatchOp.Update
        assertEquals("src/a.kt", update.rawPath)
        assertEquals("src/b.kt", update.moveTo)
        assertEquals("fun foo()", update.hunks.first().anchor)
        assertTrue(parsed.ops[2] is FilePatchOp.Delete)

        val applied = ContainerPatch.applyUpdate("fun foo() {\n    val x = 1\n    println(\"old\")\n}\n", update)
        assertEquals(null, applied.error)
        assertEquals("fun foo() {\n    val x = 1\n    println(\"new\")\n}\n", applied.content)
    }

    @Test
    fun 应用补丁支持多个修改块并保留末尾换行() {
        val update = FilePatchOp.Update(
            rawPath = "a.txt",
            moveTo = null,
            hunks = listOf(
                FilePatchHunk(null, listOf(
                    FilePatchChange(' ', "b"),
                    FilePatchChange('-', "c"),
                    FilePatchChange('+', "C"),
                )),
                FilePatchHunk(null, listOf(
                    FilePatchChange(' ', "e"),
                    FilePatchChange('-', "f"),
                    FilePatchChange('+', "F"),
                )),
            ),
        )
        val applied = ContainerPatch.applyUpdate("a\nb\nc\nd\ne\nf\n", update)
        assertEquals(null, applied.error)
        assertEquals("a\nb\nC\nd\ne\nF\n", applied.content)
    }

    @Test
    fun 补丁无法匹配或格式错误时返回明确错误() {
        val missing = FilePatchOp.Update(
            rawPath = "a.txt",
            moveTo = null,
            hunks = listOf(FilePatchHunk(null, listOf(FilePatchChange('-', "not-found")))),
        )
        val failed = ContainerPatch.applyUpdate("abc\n", missing)
        assertNotNull(failed.error)
        assertTrue(failed.error!!.contains("无法匹配"))

        assertNotNull(ContainerPatch.parse("*** Update File: a.txt\n-a\n+b").error)
        assertNotNull(ContainerPatch.parse("*** Begin Patch\nbad line\n*** End Patch").error)
        assertNotNull(ContainerPatch.parse("*** Begin Patch\n*** End Patch").error)
        assertNotNull(ContainerPatch.parse("*** Begin Patch\n*** Add File: a.txt\nnot-plus\n*** End Patch").error)
    }

    @Test
    fun 补丁移动与删除解析后的路径不丢信息() {
        val parsed = ContainerPatch.parse(
            "*** Begin Patch\n*** Update File: a.txt\n*** Move to: b.txt\n*** End Patch",
        )
        assertEquals(null, parsed.error)
        val update = parsed.ops.single() as FilePatchOp.Update
        assertEquals("b.txt", update.moveTo)
        assertTrue(update.hunks.isEmpty())
    }

    @Test
    fun 新文件工具命令构造符合容器环境() {
        val read = ContainerFiles.readRangeCommand("/root/a b.txt", 101, 300)
        assertTrue(read.contains("__RIOLU_TOTAL__"))
        assertTrue(read.contains("sed -n '101,300p'"))
        assertTrue(read.contains("'/root/a b.txt'"))
        val find = ContainerFiles.findStatCommand("/root", 5, "file", includeHidden = false)
        assertTrue(find.contains("-name .git"))
        assertTrue(find.contains("-name node_modules"))
        assertTrue(find.contains("-name '.*'"))
        assertTrue(find.contains("-type f"))
        val findHidden = ContainerFiles.findStatCommand("/root", 5, "any", includeHidden = true)
        assertFalse(findHidden.contains("-name '.*'"))
        val stat = ContainerFiles.statCommand("/root/a.txt")
        assertTrue(stat.contains("%F|%s|%Y|%a|%N"))
        val chmod = ContainerFiles.chmodCommand("/root/run.sh", "755", recursive = true)
        assertTrue(chmod.contains("/bin/chmod -R -- '755' '/root/run.sh'"))
        val patchRead = ContainerFiles.patchReadCommand("/root/a.kt")
        assertTrue(patchRead.contains(ContainerFiles.PATCH_MAX_BYTES.toString()))
        val exportRead = ContainerFiles.exportReadCommand("/root/a.bin")
        assertTrue(exportRead.contains(ContainerFiles.EXPORT_MAX_BYTES.toString()))
    }

    @Test
    fun 校验权限模式白名单() {
        assertTrue(ContainerFiles.isValidChmodMode("755"))
        assertTrue(ContainerFiles.isValidChmodMode("0644"))
        assertTrue(ContainerFiles.isValidChmodMode("u+x"))
        assertTrue(ContainerFiles.isValidChmodMode("+x"))
        assertTrue(ContainerFiles.isValidChmodMode("u=rw,go=r"))
        assertFalse(ContainerFiles.isValidChmodMode(""))
        assertFalse(ContainerFiles.isValidChmodMode("999"))
        assertFalse(ContainerFiles.isValidChmodMode("755; rm -rf /"))
        assertFalse(ContainerFiles.isValidChmodMode("u+x\n"))
    }
}
