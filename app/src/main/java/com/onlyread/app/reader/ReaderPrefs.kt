package com.onlyread.app.reader

import android.content.Context

/**
 * M2 全局阅读偏好：主题（白/纸/夜），SharedPreferences 存储；
 * 排版参数（字号/行距/字族）按书存 books 表（决策 #17），见 BooksDb.saveTypography。
 */
object ReaderPrefs {
    private const val FILE = "reader_prefs"
    const val THEME_WHITE = 0
    const val THEME_PAPER = 1
    const val THEME_NIGHT = 2

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // M3.10：schema 版本——升级默认排版参数用（只迁移一次）
    // 0.4.53：schema 4——旧默认上下边距 30 迁到 5（仅当仍是旧默认值，尊重用户自定义）
    private const val SCHEMA = 4

    /** 一次性迁移到新默认：字号 22 / 行距 1.5 / 边距 10,10,5,5 / 注释 20（主题与自定义字体保留）。
     *  在 App.onCreate 调用，须先于任何偏好读取。
     *  - 全新安装 / 未迁移（schema < 2）：写入全套默认值，字号 22；
     *  - 旧版已迁移（schema = 2）且字号仍是旧默认 20：仅把字号提到 22；
     *  - 用户手动设置过的其它字号 / 边距 / 行距一律保留，不重置。 */
    fun migrateIfNeeded(c: Context) {
        val p = sp(c)
        val old = p.getInt("schema", 0)
        if (old >= SCHEMA) return
        val e = p.edit()
        if (old < 2) {
            e.putInt("font_px", 22)
                .putLong("line_h", 1.5.toRawBits())
                .putInt("margin_l", 10)
                .putInt("margin_r", 10)
                .putInt("margin_t", 5)
                .putInt("margin_b", 5)
                .putInt("fn_font", 20)
        } else if (p.getInt("font_px", 22) == 20) {
            e.putInt("font_px", 22)
        }
        // 0.4.53：schema 2/3 用户若上下边距仍是旧默认 30，迁到新默认 5；自定义值保留。
        if (p.getInt("margin_t", 5) == 30) e.putInt("margin_t", 5)
        if (p.getInt("margin_b", 5) == 30) e.putInt("margin_b", 5)
        e.putInt("schema", SCHEMA).apply()
    }

    fun theme(c: Context): Int = sp(c).getInt("theme", THEME_PAPER)
    fun setTheme(c: Context, t: Int) = sp(c).edit().putInt("theme", t).apply()

    // M2.2：页边距（CSS px，上下左右独立）；0.4.53 起默认 10/10/5/5
    fun marginL(c: Context): Int = sp(c).getInt("margin_l", 10)
    fun marginR(c: Context): Int = sp(c).getInt("margin_r", 10)
    fun marginT(c: Context): Int = sp(c).getInt("margin_t", 5)
    fun marginB(c: Context): Int = sp(c).getInt("margin_b", 5)
    fun setMargins(c: Context, l: Int, r: Int, t: Int, b: Int) =
        sp(c).edit().putInt("margin_l", l).putInt("margin_r", r)
            .putInt("margin_t", t).putInt("margin_b", b).apply()

    // M2.2：全局排版（所有书共享；0/0/''=书内默认）
    // M3.10：默认字号 22px
    fun fontSize(c: Context): Int = sp(c).getInt("font_px", 22)
    fun setFontSize(c: Context, v: Int) = sp(c).edit().putInt("font_px", v).apply()

    // M3.8：异体字展开开关（默认开；外部 variants.json 表为空时展开无效果）
    fun variantsOn(c: Context): Boolean = sp(c).getBoolean("variants_on", true)
    fun setVariantsOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("variants_on", v).apply()

    // M3：默认行距 1.5（原来 0=书内默认）
    fun lineHeight(c: Context): Double = Double.fromBits(sp(c).getLong("line_h", 1.5.toRawBits()))
    fun setLineHeight(c: Context, v: Double) = sp(c).edit().putLong("line_h", v.toRawBits()).apply()
    fun fontFamily(c: Context): String = sp(c).getString("font_family", "") ?: ""
    fun setFontFamily(c: Context, v: String) = sp(c).edit().putString("font_family", v).apply()

    // M2.2：注释（弹注）字号；M3 默认 20
    fun fnFont(c: Context): Int = sp(c).getInt("fn_font", 20)
    fun setFnFont(c: Context, v: Int) = sp(c).edit().putInt("fn_font", v).apply()

    // M2.2：自定义 TTF 字体（原文件直引，不复制）
    fun fontPath(c: Context): String = sp(c).getString("font_path", "") ?: ""
    fun setFontPath(c: Context, p: String) = sp(c).edit().putString("font_path", p).apply()

    // 0.4.41：上次成功导入的文件夹路径——点击「导入」时文件浏览器默认进入此处
    fun lastImportDir(c: Context): String = sp(c).getString("last_import_dir", "") ?: ""
    fun setLastImportDir(c: Context, dir: String) =
        sp(c).edit().putString("last_import_dir", dir).apply()
}
