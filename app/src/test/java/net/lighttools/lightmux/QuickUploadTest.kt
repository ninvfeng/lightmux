package net.lighttools.lightmux

import net.lighttools.lightmux.sftp.QuickUpload
import net.lighttools.lightmux.sftp.SftpPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickUploadTest {

    @Test
    fun `远端临时目录是绝对路径且不含尾斜杠`() {
        assertEquals("/tmp/lightmux", QuickUpload.REMOTE_DIR)
        assertEquals("/tmp/lightmux/a.png", QuickUpload.remotePath("a.png"))
    }

    @Test
    fun `文件名清洗保留可读性与扩展名`() {
        assertEquals("report.pdf", QuickUpload.sanitizeFileName("report.pdf", "fallback"))
        assertEquals("我的 截图.png", QuickUpload.sanitizeFileName("我的 截图.png", "fallback"))
        assertEquals("archive.tar.gz", QuickUpload.sanitizeFileName("archive.tar.gz", "fallback"))
        assertEquals(".env", QuickUpload.sanitizeFileName(".env", "fallback"))
    }

    @Test
    fun `文件名清洗剥离目录前缀和控制字符`() {
        assertEquals("photo.jpg", QuickUpload.sanitizeFileName("DCIM/Camera/photo.jpg", "fallback"))
        assertEquals("notes.txt", QuickUpload.sanitizeFileName("""C:\temp\notes.txt""", "fallback"))
        assertEquals("a b c.txt", QuickUpload.sanitizeFileName("a\nb\tc\r.txt", "fallback"))
        assertEquals("ab.txt", QuickUpload.sanitizeFileName("a\u0000b.txt", "fallback"))
        assertEquals("a_b.txt", QuickUpload.sanitizeFileName("a\u0007b.txt", "fallback"))
        assertTrue(SftpPath.isValidName(QuickUpload.sanitizeFileName("a/b\u0000c\nd.png", "fallback")))
    }

    @Test
    fun `空名和点目录回退到 fallback`() {
        assertEquals("upload-1", QuickUpload.sanitizeFileName(null, "upload-1"))
        assertEquals("upload-1", QuickUpload.sanitizeFileName("   ", "upload-1"))
        assertEquals("upload-1", QuickUpload.sanitizeFileName(".", "upload-1"))
        assertEquals("upload-1", QuickUpload.sanitizeFileName("..", "upload-1"))
        assertEquals("upload-1", QuickUpload.sanitizeFileName("/", "upload-1"))
    }

    @Test
    fun `点开头的隐藏文件名原样保留`() {
        assertEquals(".png", QuickUpload.sanitizeFileName(".png", "upload-1"))
        assertEquals(".png", QuickUpload.sanitizeFileName(" .png ", "upload-1"))
        assertEquals(".env", QuickUpload.sanitizeFileName("/app/.env", "upload-1"))
    }

    @Test
    fun `超长中文文件名按 UTF-8 字节截断且保留扩展名`() {
        val raw = "日志".repeat(80) + ".tar.gz"
        val cleaned = QuickUpload.sanitizeFileName(raw, "fallback")
        assertTrue(cleaned.endsWith(".tar.gz"))
        assertTrue(cleaned.toByteArray(Charsets.UTF_8).size <= QuickUpload.MAX_NAME_BYTES)
        assertTrue(SftpPath.isValidName(cleaned))
    }

    @Test
    fun `重名避让依次追加序号并保留扩展名`() {
        assertEquals("img.png", QuickUpload.uniqueName("img.png", emptySet()))
        assertEquals("img-1.png", QuickUpload.uniqueName("img.png", setOf("img.png")))
        assertEquals("img-2.png", QuickUpload.uniqueName("img.png", setOf("img.png", "img-1.png")))
        assertEquals("backup-1.tar.gz", QuickUpload.uniqueName("backup.tar.gz", setOf("backup.tar.gz")))
        assertEquals("README-1", QuickUpload.uniqueName("README", setOf("README")))
        assertEquals(".env-1", QuickUpload.uniqueName(".env", setOf(".env")))
    }

    @Test
    fun `接近 255 字节上限的重名避让仍不越界`() {
        val stem = "中".repeat(83) // 249 bytes
        val desired = "$stem.log" // 253 bytes
        val renamed = QuickUpload.uniqueName(desired, setOf(desired))
        assertTrue(renamed.endsWith("-1.log"))
        assertTrue(renamed.toByteArray(Charsets.UTF_8).size <= QuickUpload.POSIX_MAX_NAME_BYTES)
        assertFalse(renamed == desired)
    }

    @Test
    fun `粘贴文本安全转义空格与特殊字符且不带回车`() {
        assertEquals(
            "/tmp/lightmux/a.png",
            QuickUpload.formatPasteText(listOf("/tmp/lightmux/a.png")),
        )
        assertEquals(
            "'/tmp/lightmux/my photo.png' '/tmp/lightmux/\$(id).txt' '/tmp/lightmux/it'\\''s.log'",
            QuickUpload.formatPasteText(
                listOf(
                    "/tmp/lightmux/my photo.png",
                    "/tmp/lightmux/\$(id).txt",
                    "/tmp/lightmux/it's.log",
                ),
            ),
        )
        val pasted = QuickUpload.formatPasteText(listOf("/tmp/lightmux/a.png", "/tmp/lightmux/b.png"))
        assertEquals("/tmp/lightmux/a.png /tmp/lightmux/b.png", pasted)
        assertFalse(pasted.contains('\n'))
        assertFalse(pasted.contains('\r'))
    }

    @Test
    fun `扩展名拆分规则`() {
        assertEquals("app" to ".js", QuickUpload.splitExtension("app.js"))
        assertEquals("data" to ".tar.gz", QuickUpload.splitExtension("data.tar.gz"))
        assertEquals("data" to ".TAR.XZ", QuickUpload.splitExtension("data.TAR.XZ"))
        assertEquals(".bashrc" to "", QuickUpload.splitExtension(".bashrc"))
        assertEquals(".tar.gz" to "", QuickUpload.splitExtension(".tar.gz"))
        assertEquals("noext" to "", QuickUpload.splitExtension("noext"))
        assertEquals("weird.name with space" to "", QuickUpload.splitExtension("weird.name with space"))
    }
}
