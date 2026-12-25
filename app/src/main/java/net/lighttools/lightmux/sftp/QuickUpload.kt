package net.lighttools.lightmux.sftp

/**
 * 终端快捷上传的纯逻辑：临时目录、文件名清洗、重名避让、粘贴文本转义拼接。
 *
 * **零 Android 依赖**——和 [SftpPath]、`Tmux` 一样，确保所有路径安全与防覆盖规则都能用单测兜住。
 */
object QuickUpload {

    /** 远端临时目录。 */
    const val REMOTE_DIR = "/tmp/lightmux"

    /**
     * 单段文件名按 UTF-8 字节截断的目标上限。
     *
     * POSIX 单段文件名上限是 255 **字节**而非字符：中文名 100 字就超 300 字节，
     * SFTP 服务端会直接拒写。这里留出余量，方便后续追加 `-1`、`-2` 这类防重名后缀。
     */
    const val MAX_NAME_BYTES = 200

    /** POSIX 单段文件名硬上限，防重名后缀拼接后也不许越界。 */
    const val POSIX_MAX_NAME_BYTES = 255

    private const val MAX_EXTENSION_CHARS = 16

    /** 需要整体保留的常见复合扩展名（按小写匹配）。 */
    private val COMPOUND_EXTENSIONS = listOf(
        ".tar.gz",
        ".tar.bz2",
        ".tar.xz",
        ".tar.zst",
    )

    private val WHITESPACE = Regex("""\s+""")

    /** 清洗远端文件名：剥掉目录前缀与控制字符、压平空白、保留扩展名、按 UTF-8 字节限长。 */
    fun sanitizeFileName(raw: String?, fallback: String): String {
        val safeFallback = fallback.trim().ifEmpty { "upload" }
            .replace(Regex("""[/\\\u0000-\u001F\u007F]"""), "_")
            .ifBlank { "upload" }
        val base = extractBaseName(raw)
        if (base.isEmpty() || base == "." || base == "..") {
            return truncateToBytes(safeFallback, MAX_NAME_BYTES)
        }

        val cleaned = buildString(base.length) {
            for (ch in base) {
                when {
                    ch == '\u0000' -> Unit
                    ch == '\r' || ch == '\n' || ch == '\t' -> append(' ')
                    ch.code < 0x20 || ch.code == 0x7F -> append('_')
                    ch == '/' || ch == '\\' -> append('_')
                    else -> append(ch)
                }
            }
        }.replace(WHITESPACE, " ").trim()

        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") {
            return truncateToBytes(safeFallback, MAX_NAME_BYTES)
        }

        val (stem, ext) = splitExtension(cleaned)
        val trimmedStem = stem.trim()
        if (trimmedStem.isEmpty()) {
            return if (ext.isNotEmpty() && ext.toByteArray(Charsets.UTF_8).size < MAX_NAME_BYTES) {
                val stemFallback = truncateToBytes(
                    safeFallback,
                    MAX_NAME_BYTES - ext.toByteArray(Charsets.UTF_8).size,
                ).ifEmpty { "file" }
                "$stemFallback$ext"
            } else {
                truncateToBytes(safeFallback, MAX_NAME_BYTES)
            }
        }

        val result = truncateWithExtension(trimmedStem, ext, MAX_NAME_BYTES)
        return if (SftpPath.isValidName(result)) result else truncateToBytes(safeFallback, MAX_NAME_BYTES)
    }

    /**
     * 拆分 `(主体, 扩展名)`。
     *
     * 点开头且没有第二个点的隐藏文件（如 `.env`、`.bashrc`）整体算主体；
     * 常见 `.tar.*` 复合扩展名整体保留，重名避让时生成 `backup-1.tar.gz` 而不是 `backup.tar-1.gz`。
     */
    fun splitExtension(name: String): Pair<String, String> {
        val lower = name.lowercase()
        for (compound in COMPOUND_EXTENSIONS) {
            if (lower == compound) return name to ""
            if (lower.endsWith(compound) && name.length > compound.length) {
                val splitAt = name.length - compound.length
                return name.substring(0, splitAt) to name.substring(splitAt)
            }
        }
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return name to ""
        val ext = name.substring(dot)
        if (ext.length > MAX_EXTENSION_CHARS || ext.length == 1 || ext.any { it.isWhitespace() }) {
            return name to ""
        }
        return name.substring(0, dot) to ext
    }

    /**
     * 在不与 [existing] 冲突的前提下生成可读文件名（优先原名，重名依次尝试 `name-1.ext`、`name-2.ext`）。
     *
     * 使用 `-N` 而非 ` (N)`：避免额外引入空格与括号，原本无需引号的路径粘贴进终端仍干净。
     */
    fun uniqueName(desired: String, existing: Set<String>): String {
        val safeDesired = if (SftpPath.isValidName(desired)) desired else "upload"
        if (safeDesired !in existing) return safeDesired
        val (stem, ext) = splitExtension(safeDesired)
        var counter = 1
        while (true) {
            val suffix = "-$counter"
            val candidate = truncateWithExtension(stem, "$suffix$ext", POSIX_MAX_NAME_BYTES)
            if (candidate !in existing) return candidate
            counter++
        }
    }

    /** 在远端临时目录下拼出最终绝对路径。 */
    fun remotePath(name: String, remoteDir: String = REMOTE_DIR): String =
        SftpPath.join(remoteDir, name)

    /**
     * 将上传成功的远端路径转义成可直接粘贴到 shell 命令行的文本。
     *
     * 复用 [SftpPath.shellQuote] 防止空格与 `$`、`(`、`;` 等字符被 shell 拆分或执行；
     * 多文件以单个空格分隔，**绝不附加回车**。
     */
    fun formatPasteText(remotePaths: List<String>): String =
        remotePaths.filter { it.isNotEmpty() }.joinToString(" ") { SftpPath.shellQuote(it) }

    /** 只取末段文件名，防止第三方 provider 在 DISPLAY_NAME 里塞入 `a/b/c.png` 或反斜杠路径。 */
    private fun extractBaseName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.split('/', '\\').lastOrNull { it.isNotBlank() }?.trim().orEmpty()
    }

    private fun truncateWithExtension(stem: String, suffixAndExt: String, maxBytes: Int): String {
        val tailBytes = suffixAndExt.toByteArray(Charsets.UTF_8).size
        val stemBudget = maxBytes - tailBytes
        if (stemBudget <= 0) return truncateToBytes(suffixAndExt, maxBytes)
        val truncatedStem = truncateToBytes(stem, stemBudget).trimEnd()
        val finalStem = truncatedStem.ifEmpty { truncateToBytes(stem, stemBudget) }
        return "$finalStem$suffixAndExt"
    }

    /** 按 UTF-8 字节上限安全截断，绝不拆开多字节字符或 UTF-16 代理对。 */
    internal fun truncateToBytes(text: String, maxBytes: Int): String {
        if (maxBytes <= 0 || text.isEmpty()) return ""
        val result = StringBuilder(text.length)
        var used = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            val byteCount = utf8ByteCount(codePoint)
            if (used + byteCount > maxBytes) break
            result.appendCodePoint(codePoint)
            used += byteCount
            index += charCount
        }
        return result.toString()
    }

    private fun utf8ByteCount(codePoint: Int): Int = when {
        codePoint <= 0x7F -> 1
        codePoint <= 0x7FF -> 2
        codePoint <= 0xFFFF -> 3
        else -> 4
    }
}
