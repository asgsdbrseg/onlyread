package com.onlyread.app.browser

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.onlyread.app.R
import com.onlyread.app.data.BookImporter
import com.onlyread.app.reader.ReaderPrefs
import com.onlyread.app.util.Logx
import com.onlyread.app.util.StoragePermission
import java.io.File

/**
 * 应用内轻量文件浏览器（FR-01 按需导入）：
 * 仅展示目录与 .epub 文件；点击 EPUB 即解析元数据/封面并登记绝对路径。
 */
class FileBrowserActivity : Activity() {

    private data class Row(val file: File, val isDir: Boolean)

    private val ui = Handler(Looper.getMainLooper())
    private val rows = ArrayList<Row>()
    private lateinit var adapter: FileAdapter
    private lateinit var tvPath: TextView
    private lateinit var emptyText: TextView
    private lateinit var listView: ListView
    private val PICK_EPUB = 4202 // EPUB 选择请求码

    // 0.4.50：返回上级后要定位居中的子目录名（仅 goUp 时设置，navigateTo 消费一次）
    private var pendingLocate: String? = null

    @Suppress("DEPRECATION")
    private var currentDir: File = File(Environment.getExternalStorageDirectory().absolutePath)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 0.6.0：兼容层判定（API>=30 特殊权限 / API<=29 传统运行时权限）
        if (!StoragePermission.isGranted(this)) {
            Toast.makeText(this, R.string.tip_no_permission, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContentView(R.layout.activity_file_browser)
        tvPath = findViewById(R.id.tvPath)
        emptyText = findViewById(R.id.tvEmpty)
        findViewById<View>(R.id.btnBack).setOnClickListener {
            // 0.4.50：记住当前目录名，返回上级后在列表里定位它（尽量居中）
            pendingLocate = currentDir.name
            if (!navigateTo(currentDir.parentFile)) finish()
        }
        // M2.2：系统文件选择器导入（免手动浏览目录）
        findViewById<View>(R.id.btnPick).setOnClickListener { pickEpub() }
        adapter = FileAdapter()
        listView = findViewById(R.id.list)
        listView.adapter = adapter
        // 0.4.41：优先恢复旋转前的目录；否则进入上次成功导入的文件夹（若仍有效）
        val restored = savedInstanceState?.getString("dir")
        val lastDir = ReaderPrefs.lastImportDir(this)
        val initial = restored?.takeIf { it.isNotEmpty() } ?: lastDir.takeIf { it.isNotEmpty() }
        if (initial != null) {
            val f = File(initial)
            if (f.isDirectory && f.canRead()) currentDir = f
        }
        navigateTo(currentDir)
    }

    /** M2.2：SAF 选择 EPUB → 解析真实路径后直引原文件（不复制）；解析不到即提示用户 */
    private fun pickEpub() {
        try {
            val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/epub+zip", "application/zip"))
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(Intent.createChooser(i, getString(R.string.import_pick)), PICK_EPUB)
        } catch (e: Exception) {
            Logx.w("FileBrowser", "启动文件选择器失败", e)
            Toast.makeText(this, R.string.pick_font_fail, Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_EPUB || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        // 严格直引原文件：解析不到真实路径即提示用户，绝不复制到私有目录
        val file = try {
            BookImporter.resolveFile(this, uri)
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: getString(R.string.import_need_local), Toast.LENGTH_LONG).show()
            return
        }
        importEpub(file)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("dir", currentDir.absolutePath)
    }

    private fun navigateTo(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory || !dir.canRead()) return false
        currentDir = dir
        tvPath.text = dir.absolutePath
        val files = dir.listFiles()
        val list = ArrayList<Row>()
        if (files != null) {
            files.filter { it.isDirectory && !it.name.startsWith(".") }
                .sortedBy { it.name.lowercase() }
                .forEach { list.add(Row(it, true)) }
            files.filter { it.isFile && !it.name.startsWith(".") && it.name.lowercase().endsWith(".epub") }
                .sortedBy { it.name.lowercase() }
                .forEach { list.add(Row(it, false)) }
        }
        rows.clear()
        rows.addAll(list)
        adapter.notifyDataSetChanged()
        emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        // 0.4.51：返回上级后把刚才的子目录项滚到屏幕中间。0.4.50 用
        // getView(0,null,list).measure(UNSPECIFIED,UNSPECIFIED) 取行高，无 LayoutParams 时
        // 常量成 0 → visible=0 → setSelectionFromTop(idx,0) 把该项顶到屏幕顶端（用户反馈
        // 「没在中间」）。改用 item_file.xml 的固定行高 52dp + 分隔线 1dp 精确换算像素，
        // 再把目标项顶端放在「列表高/2 − 行高/2」处实现真正居中；ListView 会自动钳制，
        // 当该项在列表顶端/底端附近、上方/下方不足以填满时自然贴边，符合预期。
        val locate = pendingLocate
        pendingLocate = null // 一次性消费
        if (locate != null && list.isNotEmpty()) {
            val idx = rows.indexOfFirst { it.isDir && it.file.name == locate }
            if (idx >= 0) {
                listView.post {
                    if (listView.height <= 0 || idx >= rows.size) return@post
                    val density = resources.displayMetrics.density
                    val itemH = (53 * density).toInt().coerceAtLeast(1) // 52dp 行 + 1dp divider
                    val topOffset = (listView.height / 2f - itemH / 2f).toInt().coerceAtLeast(0)
                    listView.setSelectionFromTop(idx, topOffset)
                }
            }
        }
        return true
    }

    /** 0.4.49：rememberDir=true 仅用于自建浏览器目录点击——记忆上次路径；
     *  SAF「系统文件浏览器」(pickEpub) 走默认 false，不记忆。 */
    private fun importEpub(file: File, rememberDir: Boolean = false) = runImport {
        BookImporter.importFile(this@FileBrowserActivity, file, rememberDir).message
    }

    /** 统一后台导入 + 结果回贴（目录点击 / SAF 选择共用）。 */
    private fun runImport(block: () -> String) {
        Toast.makeText(this, R.string.tip_importing, Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try {
                block()
            } catch (e: Exception) {
                "导入失败：${e.message}"
            }
            ui.post {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                // 导入结束即通知书架立即刷新（封面/最近在读顺序），不再单纯依赖
                // MainActivity.onResume。重复导入不自动 finish，用户按返回键退出时
                // 同样会把结果带回；导入失败则不触发刷新。
                if (!msg.startsWith("导入失败")) setResult(RESULT_OK)
                if (msg.startsWith("已导入")) finish()
            }
        }.start()
    }

    // 导入逻辑统一由 BookImporter 承担（文件浏览器 / SAF / 外部「打开方式」共用）

    private inner class FileAdapter : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView
                ?: LayoutInflater.from(this@FileBrowserActivity)
                    .inflate(R.layout.item_file, parent, false)
            val row = rows[position]
            v.findViewById<ImageView>(R.id.icon)
                .setImageResource(if (row.isDir) R.drawable.ic_folder else R.drawable.ic_file)
            v.findViewById<TextView>(R.id.name).text = row.file.name
            v.setOnClickListener {
                if (row.isDir) navigateTo(row.file) else importEpub(row.file, rememberDir = true)
            }
            return v
        }
    }
}
