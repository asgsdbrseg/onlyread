package com.onlyread.app.reader

import java.io.File

/**
 * 0.5.1：EPUB 内 `@font-face` 声明了字体、但字体文件缺失于 zip 包时，
 * 按【同名文件】映射到外部可编辑目录 `<外部存储根>/onlyread/` 下的字体。
 *
 * 设计要点：
 * - 只取文件【基名】（basename），不拼接 zip 内的子路径——杜绝 `../` 目录穿越；
 * - 只允许字体扩展名（ttf/otf/woff/woff2），避免任意文件被书内 CSS 引用出来；
 * - 大小写不敏感匹配目录内的文件（Android 文件系统大小写敏感，书内引用常大小写不一致）；
 * - 同基名不同扩展名兜底（书内写 foo.woff2、目录只有 foo.ttf 时也能命中）。
 *
 * 纯 JVM 逻辑（仅依赖 java.io.File），便于单元测试；外部存储根由调用方注入。
 */
object ExternalFontResolver {

    private val FONT_EXTS = listOf("ttf", "otf", "woff", "woff2")

    /** zip 内的字体相对路径是否为允许的字体扩展名。 */
    fun isFontEntry(rel: String): Boolean {
        val ext = rel.substringAfterLast('.', "").lowercase()
        return ext in FONT_EXTS
    }

    /**
     * 在 [rootDir] 中查找与 [rel] 基名匹配的字体文件。
     * 先精确同名（忽略大小写），再同基名不同字体扩展名。找不到返回 null。
     * [rootDir] 传入前由调用方固定为外部 `onlyread` 目录，本函数不会向上/向外解析。
     */
    fun resolve(rootDir: File, rel: String): File? {
        if (!isFontEntry(rel)) return null
        val base = rel.substringAfterLast('/', rel).substringBeforeLast('.')
        if (base.isEmpty()) return null
        val files = rootDir.listFiles() ?: return null
        // ① 精确同基名 + 同扩展名（忽略大小写）
        val ext = rel.substringAfterLast('.').lowercase()
        files.firstOrNull {
            it.isFile && it.name.lowercase() == "$base.$ext".lowercase()
        }?.let { return it }
        // ② 同基名 + 任意字体扩展名（忽略大小写）
        files.firstOrNull {
            it.isFile && it.name.substringBeforeLast('.').equals(base, ignoreCase = true) &&
                it.extension.lowercase() in FONT_EXTS
        }?.let { return it }
        return null
    }
}
