package com.onlyread.app.reader

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * ReaderHtml 纯函数单元测试（JUnit 4，JVM，无 Android 依赖）。
 *
 * 覆盖三类与本次修复直接相关的逻辑：
 *  1) 可见文本抽取 / 命中片段 —— 全文搜索结果的正确性与展示；
 *  2) 章节注释块标记 —— 只隐藏标准注释容器（aside / epub:type=footnote 系）、
 *     保留 EPUB2 裸注释可见、保留 data-srch0（搜索跳转定位的前提）；
 *  3) 页码换算公式 —— 与 JS 侧同公式，验证“搜索跳转页码偏移”修复的几何正确性。
 */
class ReaderHtmlTest {

    // ————— 1. 可见文本抽取 —————

    @Test
    fun extractVisibleText_stripsTagsAndDecodesEntities() {
        val html = "Hello <b>brave</b> &amp; <i>world</i> &nbsp; end"
        val text = ReaderHtml.extractVisibleText(html)
        assertEquals("Hello brave & world end", text)
        assertFalse("不应残留标签", text.contains("<"))
    }

    @Test
    fun extractVisibleText_joinsInlineTagsSeamlessly() {
        // 跨 <u>/<span> 的词组应可连续命中
        val html = "<p>阅<u>读</u>软<span>件</span>测试</p>"
        val text = ReaderHtml.extractVisibleText(html)
        assertTrue(text.contains("阅读软件测试"))
    }

    @Test
    fun extractVisibleText_blockTagsBecomeNewlines() {
        val html = "<div>第一章</div><div>第二章</div>"
        val text = ReaderHtml.extractVisibleText(html)
        // 块级标签折叠为空白，但不拼接成“第一章第二章”
        assertFalse(text.contains("第一章第二章"))
        assertTrue(text.contains("第一章"))
        assertTrue(text.contains("第二章"))
    }

    @Test
    fun extractVisibleText_plainTextReturnsAsIs() {
        assertEquals("纯文本无标签", ReaderHtml.extractVisibleText("纯文本无标签"))
    }

    // ————— 2. 命中片段 —————

    @Test
    fun buildSnippet_noEllipsisWhenInsideBounds() {
        val text = "0123456789" // length 10
        val snip = ReaderHtml.buildSnippet(text, 4..4)
        assertEquals("0123456789", snip)
    }

    @Test
    fun buildSnippet_leadingEllipsisWhenMatchNearEnd() {
        val text = "abcdefghijklmnopqrstuvwxyz" // 26 chars
        // match 在索引 24，context=24 → 起点 = max(0, 24-24)=0? 用更小的 context 触发前导省略号
        val snip = ReaderHtml.buildSnippet(text, 24..24, context = 4)
        assertTrue("应在命中前出现前导省略号", snip.startsWith("…"))
        assertTrue(snip.contains("y"))
    }

    @Test
    fun buildSnippet_trailingEllipsisWhenNearStart() {
        val text = "abcdefghijklmnopqrstuvwxyz"
        val snip = ReaderHtml.buildSnippet(text, 1..1, context = 4)
        assertTrue("应在命中后出现尾部省略号", snip.endsWith("…"))
    }

    // ————— 3. 章节注释块标记 —————

    @Test
    fun markChapter_hidesFootnoteAside() {
        val html = "<html><body><p>正文</p><aside epub:type=\"footnote\"><p>注</p></aside></body></html>"
        val marked = ReaderHtml.markChapterForReader(html, "chap1.xhtml")
        assertTrue("脚注 aside 应被标记隐藏", marked.contains("data-fnhide"))
        assertTrue(marked.contains("<aside"))
    }

    @Test
    fun markChapter_preservesSrch0Marker() {
        // 搜索命中块注入的 data-srch0 必须保留，JS 才能定位命中页（页码偏移修复的前提）
        val html = "<html><body><p data-srch0>命中关键词内容</p></body></html>"
        val marked = ReaderHtml.markChapterForReader(html, "chap1.xhtml")
        assertTrue("data-srch0 必须保留", marked.contains("data-srch0"))
    }

    @Test
    fun markChapter_keepsPlainEpub2NoteVisible() {
        // 0.4.26：EPUB2 裸注释（标记无 noteref、目标无 epub:type / 非 aside）保持可见，
        // 点击标记由 __goFrag 直接翻页跳转，不再隐藏后弹注。
        val html = "<html><body><a href=\"#fn1\">1</a><p id=\"fn1\">注释内容</p></body></html>"
        val marked = ReaderHtml.markChapterForReader(html, "chap1.xhtml")
        assertFalse("EPUB2 裸注释目标不得被隐藏", marked.contains("data-fnhide"))
        assertTrue("目标 id 必须保留以便直接跳转定位", marked.contains("id=\"fn1\""))
    }

    @Test
    fun markChapter_hidesOnlyTypedFootnoteContainers() {
        // 0.4.42：只有显式 epub:type=footnote 系的容器隐藏并弹注；裸 <aside> 保持可见
        val html = "<html><body><p>正文</p>" +
            "<aside id=\"fn2\"><p>注A</p></aside>" +
            "<div epub:type=\"footnote\" id=\"fn3\">注B</div>" +
            "<aside epub:type=\"endnote\"><p>注C</p></aside></body></html>"
        val marked = ReaderHtml.markChapterForReader(html, "chap1.xhtml")
        assertEquals(
            "仅两个带 epub:type 的容器应带 data-fnhide",
            2, Regex("data-fnhide").findAll(marked).count()
        )
        assertTrue("裸 aside 必须保持在版面中", marked.contains("<aside id=\"fn2\"><p>注A</p></aside>"))
    }

    @Test
    fun markChapter_keepsBareAsideWithBackrefVisible() {
        // 用户样本 Chapter8-6.xhtml：无 epub:type 的 <aside> 承载注释，
        // 正文 <a href="#footnote1" id="note1"> 与注释内 <a href="#note1" id="footnote1"> 双向互指。
        // 旧版无差别隐藏整块 → 点标记既不弹注也不跳转；新版须整块可见、id 保留。
        val html = "<p>焦湖庙祝<sup><a href=\"#footnote1\" id=\"note1\">[1]</a></sup>有柏枕。</p>" +
            "<aside><p><a href=\"#note1\" id=\"footnote1\">[1]</a>庙祝：庙中管香火的人。</p></aside>"
        val marked = ReaderHtml.markChapterForReader(html, "Chapter8-6.xhtml")
        assertFalse("裸 aside 不得被隐藏", marked.contains("data-fnhide"))
        assertTrue("回指 id 必须保留以便就地跳转", marked.contains("id=\"footnote1\""))
        assertTrue("注释文字必须在版面中", marked.contains("庙祝：庙中管香火的人。"))
    }

    @Test
    fun markChapter_doesNotHideNoteref() {
        // EPUB3 标准 noteref（引用标记，本身含 "note" 子串）不得被误隐藏
        val html = "<html><body><a epub:type=\"noteref\" id=\"n1\" href=\"#fn1\">1</a></body></html>"
        val marked = ReaderHtml.markChapterForReader(html, "chap1.xhtml")
        assertFalse("noteref 引用标记不得被隐藏", marked.contains("data-fnhide"))
    }

    // ————— 3b. head 注入（0.4.43 闪退回归）—————

    @Test
    fun injectHead_treatsDollarAndBackslashInJsAsLiteral() {
        // 0.4.42 的 INIT_JS 新增 /(^|\s)note(\s|$)/，其中的 `$` 被旧实现
        // Regex.replaceFirst(regex, String) 当成正则组引用，抛 Illegal group reference，
        // 表现为「导入后打开书籍必崩」。lambda 重载必须逐字节原样写入。
        val js = "var re=/(^|\\s)note(\\s|\$)/; var s='\$1';"
        val headCss = "<style>p{color:red}</style><script>$js</script>"
        val html = "<html><head><title>书</title></head><body>正文</body></html>"
        val out = ReaderHtml.injectHead(html, headCss)
        assertTrue("含 \$ 的 JS 必须原样保留", out.contains(js))
        assertTrue("注入位置必须在 </head> 之前", out.indexOf(headCss) < out.indexOf("</head>"))
        assertTrue("正文不得丢失", out.contains("<body>正文</body>"))
    }

    @Test
    fun injectHead_prependsWhenNoHeadTag() {
        val out = ReaderHtml.injectHead("<html><body>正文</body></html>", "<style>x</style>")
        assertTrue("无 head 时应前置注入", out.startsWith("<style>x</style>"))
        assertTrue(out.contains("<body>正文</body>"))
    }

    // ————— 4. 页码换算公式（与 JS 同公式）—————

    @Test
    fun pageFromContentLeft_floorFormula() {
        val M = 16.0
        val W = 400.0
        assertEquals(0, ReaderHtml.pageFromContentLeft(M, W, M))          // 左缘=边距 → 第 0 页
        assertEquals(0, ReaderHtml.pageFromContentLeft(M + W - 1, W, M))  // 仍属第 0 页
        assertEquals(1, ReaderHtml.pageFromContentLeft(M + W, W, M))      // 跨过一页宽 → 第 1 页
        assertEquals(2, ReaderHtml.pageFromContentLeft(M + 2 * W, W, M))  // 第 2 页
    }

    @Test
    fun pageFromContentLeft_clampsNegativeToZero() {
        val M = 16.0
        val W = 400.0
        // 内容坐标小于边距 → 不应出现负页码
        assertEquals(0, ReaderHtml.pageFromContentLeft(M - 5.0, W, M))
    }

    @Test
    fun pageFromContentLeft_guardsZeroWidth() {
        assertEquals(0, ReaderHtml.pageFromContentLeft(100.0, 0.0, 16.0))
    }

    @Test
    fun pageFromContentLeftVertical_floorFormula() {
        // 0.4.46 竖排：步长=净宽 colW=W-2M=368（不再是全宽 W）。
        // 第一列贴右缘(W-M) → 第 0 页；列向左延伸(contentLeft 变负) → 页码递增
        val M = 16.0
        val W = 400.0
        val colW = W - 2 * M // 368
        assertEquals(0, ReaderHtml.pageFromContentLeftVertical(W - M, W, M))       // 第一列贴右 → 第 0 页
        assertEquals(0, ReaderHtml.pageFromContentLeftVertical(W - M - 50, W, M))  // 第 0 页中部
        assertEquals(1, ReaderHtml.pageFromContentLeftVertical(-M, W, M))          // 跨一列 → 第 1 页
        assertEquals(1, ReaderHtml.pageFromContentLeftVertical(-M - 100, W, M))    // 第 1 页中部
        assertEquals(2, ReaderHtml.pageFromContentLeftVertical(-M - W, W, M))      // 第 2 页
        assertEquals(3, ReaderHtml.pageFromContentLeftVertical(-M - 2 * W, W, M))  // 第 3 页
        // 关键回归：净宽步长下，恰好跨过一页净宽即进入下一页。
        // x=(W-M)-colW=M → 第 1 页；旧公式(除数 W=400)会把 368/400 算成第 0 页（边距不生效的根源）。
        assertEquals(1, ReaderHtml.pageFromContentLeftVertical(W - M - colW, W, M))
        assertEquals(2, ReaderHtml.pageFromContentLeftVertical(W - M - 2 * colW, W, M))
    }

    @Test
    fun hasMath_detectsMathML() {
        assertTrue(ReaderHtml.hasMath("<p>前</p><math xmlns=\"http://www.w3.org/1998/Math/MathML\"><mi>x</mi></math>"))
        assertTrue(ReaderHtml.hasMath("<m:math><m:mi>x</m:mi></m:math>"))
        assertTrue(ReaderHtml.hasMath("<MATH display=\"block\"></MATH>"))
        assertFalse(ReaderHtml.hasMath("<p>普通文本，没有公式</p>"))
        assertFalse(ReaderHtml.hasMath("<p>数学 math 字样但无标签</p>"))
    }

    @Test
    fun pageFromContentLeftVertical_integerColumnStep() {
        // 0.4.47 竖排"半行"修复：步长=N×列宽(line-height) 而非净宽，切点恒在列边界。
        // W=400,M=16,LH=35.2 → N=floor(368/35.2)=10, step=352, 首列右缘=384。
        val M = 16.0
        val W = 400.0
        val LH = 35.2
        val step = 10 * LH // 352
        val right = W - M  // 384 首列右缘
        assertEquals(0, ReaderHtml.pageFromContentLeftVertical(right, W, M, step))
        assertEquals(0, ReaderHtml.pageFromContentLeftVertical(right - step + 1, W, M, step)) // 页0末列仍在页0
        assertEquals(1, ReaderHtml.pageFromContentLeftVertical(right - step, W, M, step))     // 恰好跨一页
        assertEquals(1, ReaderHtml.pageFromContentLeftVertical(right - 2 * step + 1, W, M, step))
        assertEquals(2, ReaderHtml.pageFromContentLeftVertical(right - 2 * step, W, M, step))
        assertEquals(3, ReaderHtml.pageFromContentLeftVertical(right - 3 * step, W, M, step))
    }

    @Test
    fun pageFromContentLeftVertical_clampsAndGuards() {
        val M = 16.0
        val W = 400.0
        // 列在最右之外（contentLeft > W-M）不应出现负页码
        assertEquals(0, ReaderHtml.pageFromContentLeftVertical(W - M + 30, W, M))
        assertEquals(0, ReaderHtml.pageFromContentLeftVertical(W + 100, W, M))
        // 零宽保护
        assertEquals(0, ReaderHtml.pageFromContentLeftVertical(100.0, 0.0, M))
    }

    // ————— 5. 块扫描迭代序一致性（搜索 elemIndex 映射）—————

    @Test
    fun blockPattern_indexMatchesIterationOrder() {
        val html = "<p>甲</p><div>乙</div><li>丙</li><blockquote>丁</blockquote>"
        val matches = ReaderHtml.BLOCK_PATTERN.findAll(html).toList()
        assertEquals(4, matches.size)
        // 与 BookActivity 扫描同样的迭代序：第 2 个块（index=1）应为 div
        assertEquals("div", matches[1].groupValues[1])
        assertEquals("乙", matches[1].groupValues[3])
    }

    // ————— 6. 书内 CSS 字体提取与字体栈（M3.10 字体缺字回退） —————

    @Test
    fun bookFontFamilies_extractsFromStyleBlockAndAttr() {
        val html = """
            <html><head><style>
              p{font-family:"古籍宋", 'Kaiti SC', serif;}
              .rare{font-family: 異體字體 !important;}
            </style></head>
            <body><p style="font-family:'方正古体', sans-serif">正文</p></body></html>
        """.trimIndent()
        val fonts = ReaderHtml.bookFontFamilies(html, emptyList())
        assertTrue(fonts.contains("古籍宋"))
        assertTrue(fonts.contains("Kaiti SC"))
        assertTrue(fonts.contains("異體字體"))
        assertTrue(fonts.contains("方正古体"))
        assertFalse("通用族不进回退链", fonts.contains("serif"))
        assertFalse(fonts.contains("sans-serif"))
    }

    @Test
    fun bookFontFamilies_readsExternalCssAndCapsAt24() {
        val css = "body{font-family:'外部字体',serif;}"
        val many = (1..30).map { "字$it" }
        val css2 = "p{font-family:${many.joinToString(",")};}"
        val fonts = ReaderHtml.bookFontFamilies("<p></p>", listOf(css, css2))
        assertEquals("外部 CSS 字体名应被提取", "外部字体", fonts.first())
        assertEquals("最多 24 个", 24, fonts.size)
    }

    @Test
    fun bookFontFamilies_skipsCustomAndGeneric() {
        val html = "<style>p{font-family:'__Custom', 正常字体, serif;}</style>"
        assertEquals(listOf("正常字体"), ReaderHtml.bookFontFamilies(html, emptyList()))
    }

    @Test
    fun bookFontFamilies_filtersInjectionCharacters() {
        val html = "<style>p{font-family:'a}body{color:red', 正常字体;}</style>"
        val fonts = ReaderHtml.bookFontFamilies(html, emptyList())
        assertTrue(fonts.none { it.contains(";") || it.contains("}") || it.contains("{") })
    }

    @Test
    fun fontStackCss_ordersCustomBookFontsThenSystem() {
        val stack = ReaderHtml.fontStackCss("'__Custom'", listOf("古籍宋", "Kaiti SC"))
        assertEquals("'__Custom','古籍宋','Kaiti SC','Noto Sans CJK SC',sans-serif", stack)
    }

    @Test
    fun fontStackCss_withoutCustomStillHasFallback() {
        assertEquals("'Noto Sans CJK SC',sans-serif", ReaderHtml.fontStackCss(null, emptyList()))
    }

    // ————— 6b. 链尾通用族按字族区分（M3.13：衬线不得退化成黑体） —————

    @Test
    fun fontStackCss_serifTailUsesSerifGenericFamily() {
        val stack = ReaderHtml.fontStackCss(
            "Georgia,'Noto Serif CJK SC'", listOf("古籍宋"), "serif"
        )
        assertEquals(
            "Georgia,'Noto Serif CJK SC','古籍宋','Noto Serif CJK SC',serif",
            stack
        )
        assertTrue("链尾必须是 serif", stack.endsWith(",serif"))
        assertFalse("衬线栈中间不得出现黑体字体名", stack.contains("Noto Sans CJK SC"))
    }

    @Test
    fun fontStackCss_genericFamilyOnlyAtTail() {
        val stack = ReaderHtml.fontStackCss("'__Custom'", listOf("古籍宋", "Kaiti SC"), "serif")
        // 通用族只能出现在末尾，否则会截断前面书内字体的逐字符回退
        assertEquals(1, stack.split(",").count { it.trim() == "serif" })
        assertTrue(stack.endsWith(",serif"))
        assertTrue("书内字体仍在通用族之前", stack.indexOf("古籍宋") < stack.lastIndexOf("serif"))
    }

    @Test
    fun fontStackCss_defaultTailStaysSansSerif() {
        // 不传尾族时保持 M3.10/M3.12 行为，custom / 黑体不受影响
        assertEquals(
            "'__Custom','古籍宋','Noto Sans CJK SC',sans-serif",
            ReaderHtml.fontStackCss("'__Custom'", listOf("古籍宋"))
        )
    }

    // ————— 7. 书内 CSS 字体链前置（M3.11：自定义字体缺字回退到 CSS） —————

    @Test
    fun prependFontFamily_keepsBookFontChain() {
        val css = "p{font-family:'古籍宋',serif;}"
        assertEquals(
            "p{font-family:'__Custom','古籍宋',serif;}",
            ReaderHtml.prependFontFamily(css)
        )
    }

    @Test
    fun prependFontFamily_skipsFontFaceDefinition() {
        val css = "@font-face{font-family:'古籍宋';src:url('a.ttf');}" +
                "p{font-family:'古籍宋',serif;}"
        val out = ReaderHtml.prependFontFamily(css)
        assertTrue(
            "@font-face 内的字体定义不得被改写",
            out.startsWith("@font-face{font-family:'古籍宋';")
        )
        assertTrue(out.contains("p{font-family:'__Custom','古籍宋',serif;}"))
    }

    @Test
    fun prependFontFamily_skipsAlreadyCustomAndInherit() {
        val css = "p{font-family:'__Custom',serif;}q{font-family:inherit;}"
        assertEquals(css, ReaderHtml.prependFontFamily(css))
    }

    @Test
    fun prependFontFamily_preservesImportantAndOtherDeclarations() {
        val css = "body{color:red;font-family:宋体,serif !important;}"
        assertEquals(
            "body{color:red;font-family:'__Custom',宋体,serif !important;}",
            ReaderHtml.prependFontFamily(css)
        )
    }

    @Test
    fun prependFontFamily_ignoresCommentsAndNoDeclaration() {
        val css = "body{color:red;}/* font-family: 宋体; */"
        assertEquals(css, ReaderHtml.prependFontFamily(css))
    }

    @Test
    fun prependFontFamily_patchesMultipleRulesInOrder() {
        val css = "h1{font-family:KaiTi,serif;}p{font-family:FangSong,serif;}" +
                "@font-face{font-family:'Embed';src:url('e.ttf');}"
        val out = ReaderHtml.prependFontFamily(css)
        assertEquals(
            "h1{font-family:'__Custom',KaiTi,serif;}" +
                    "p{font-family:'__Custom',FangSong,serif;}" +
                    "@font-face{font-family:'Embed';src:url('e.ttf');}",
            out
        )
    }

    // ————— 8. M3.12：字体栈泛化（衬线/黑体与自定义字体同机制）与内联 CSS 改写 —————

    @Test
    fun prependFontFamily_acceptsCompositeStack() {
        val css = "p{font-family:'古籍宋',serif;}"
        val stack = "Georgia,'Noto Serif CJK SC','Source Han Serif SC'"
        assertEquals(
            "p{font-family:Georgia,'Noto Serif CJK SC','Source Han Serif SC','古籍宋',serif;}",
            ReaderHtml.prependFontFamily(css, stack)
        )
    }

    @Test
    fun prependFontFamily_compositeStackSkipsWhenFirstFontAlreadyPresent() {
        val css = "p{font-family:Georgia,宋体,serif;}"
        val stack = "Georgia,'Noto Serif CJK SC'"
        assertEquals(css, ReaderHtml.prependFontFamily(css, stack))
    }

    @Test
    fun prependFontFamilyInHtml_patchesStyleBlockAndAttribute() {
        val html = "<html><head><style>p{font-family:宋体,serif;}</style></head>" +
                "<body><p style=\"font-family:'古籍宋',serif\">正文</p></body></html>"
        val out = ReaderHtml.prependFontFamilyInHtml(html, "'__Custom'")
        assertTrue(out.contains("p{font-family:'__Custom',宋体,serif;}"))
        assertTrue(out.contains("style=\"font-family:'__Custom','古籍宋',serif\""))
        assertTrue("正文不得丢失", out.contains("正文"))
    }

    @Test
    fun prependFontFamilyInHtml_leavesNonFontStylesAndStructure() {
        val html = "<p style=\"color:red;margin:0\">正文</p><img src=\"a.png\">"
        assertEquals(html, ReaderHtml.prependFontFamilyInHtml(html, "'__Custom'"))
    }

    @Test
    fun prependFontFamilyInHtml_blankStackIsNoop() {
        val html = "<style>p{font-family:宋体;}</style>"
        assertEquals(html, ReaderHtml.prependFontFamilyInHtml(html, ""))
    }

    // ——— 0.4.29：单块多命中（古籍常用一个 <div> 承载整章正文）———

    /** 复现用户反馈：《姑妄言》第二十一卷整章一个 div、14 处「曹門」，旧逻辑只报 1 条。 */
    @Test
    fun plainRanges_reportsEveryHitInOneBlock() {
        val para = listOf(
            "有事則登牌守禦。三月二十三日未時。賊七騎飛奔曹門。貼偽告示二張於柵上。",
            "王知縣半夜遣人召李光聖為石所總社。統社兵各照汛地防守曹門至北門。",
            "磚石不能擊者。擊以柴加烘藥下燒之。自曹門至北門。環垣十餘里。",
            "俱縛手斬擲蓮花池。城在曹門北心字樓下掘一巨洞。",
            "每日人給麥一升。自曹門至北門十餘里。城凡鑿三十六處。",
            "闖賊復回聞李蓁老營打糧。惟曹門外只二十里。",
            "城中乏糧。豎大白旗於曹門上。大書。汴梁豪傑願從吾游者立此旗下。",
            "週圍俱步賊。每夜發喊鳴更。曹門將官夜刎賊營。",
            "馬賊俱在大堤上。曹門將官夜刎賊營。被賊斷雙手。",
            "曹門外南北隅有葦坡數十頃。",
            "賊於曹門外築高臺。",
            "守曹門者晝夜不懈。",
            "曹門至北門一帶俱有賊騎。",
            "是夜復攻曹門。"
        )
        val html = "<div class=\"chapter\">" + para.joinToString("") { "<p>$it</p>" } + "</div>"
        // 外层 div 会吞掉内部所有 <p>，整章只算 1 个块——这正是旧版只报 1 条的原因
        assertEquals("整章应被合成单个块", 1, ReaderHtml.BLOCK_PATTERN.findAll(html).count())
        val block = checkNotNull(ReaderHtml.BLOCK_PATTERN.find(html))
        val text = ReaderHtml.extractVisibleText(block.groupValues[3])
        val ranges = ReaderHtml.plainRanges(text, "曹門")
        assertEquals("单块内 14 处命中应全部返回", 14, ranges.size)
        for (i in ranges.indices) {
            if (i > 0) assertTrue("命中位置应递增", ranges[i].first > ranges[i - 1].last)
            assertTrue("每条片段都应包含命中词", ReaderHtml.buildSnippet(text, ranges[i]).contains("曹門"))
        }
        assertNotEquals(
            "第 1 条与第 14 条片段不应相同",
            ReaderHtml.buildSnippet(text, ranges[0]), ReaderHtml.buildSnippet(text, ranges[13])
        )
    }

    @Test
    fun plainRanges_noOverlapAndCaseInsensitive() {
        val ranges = ReaderHtml.plainRanges("aaAaaa", "aa")
        assertEquals(3, ranges.size)
        ranges.forEach { assertEquals(2, it.last - it.first + 1) }
        assertTrue(ranges.zipWithNext().all { (a, b) -> b.first > a.last })
    }

    @Test
    fun regexRanges_expandedVariantsFindsAllHits() {
        val text = (1..14).joinToString("。") { "第${it}處曹門與曹门並見" }
        val ranges = ReaderHtml.regexRanges(text, Regex("[曹曺][門门]", RegexOption.IGNORE_CASE))
        assertEquals("异体字展开后每处两种写法都应命中", 28, ranges.size)
    }

    @Test
    fun regexRanges_skipsEmptyMatches() {
        assertTrue("空匹配不应产生无意义结果", ReaderHtml.regexRanges("甲乙丙", Regex("x*")).isEmpty())
    }

    // ————— 4. 主题 CSS（0.4.34：「夜」不得屏蔽书内文字颜色）—————

    @Test
    fun themeCss_nightKeepsBookTextColors() {
        val night = ReaderHtml.themeCss("#000000", "#cccccc", "#8ab4f8", true)
        assertFalse("夜间不应注入 color:inherit（会把书内朱批/校注抹成主题色）",
            night.contains("color:inherit"))
        assertFalse("链接色不应带 !important，否则书内彩色链接被覆盖",
            Regex("body a\\{color:[^}]*!important").containsMatchIn(night))
        assertFalse("夜间不应保留针对正文元素的颜色覆盖选择器",
            night.contains("body p,") || night.contains("body span"))
    }

    @Test
    fun themeCss_allThemesShareSameColorRules() {
        val palettes = listOf(
            Triple("#ffffff", "#222222", "#1a73e8") to false,   // 白
            Triple("#f5ecd9", "#3b3226", "#8d5a2b") to false,   // 纸
            Triple("#000000", "#cccccc", "#8ab4f8") to true     // 夜
        )
        val bases = palettes.map { (p, night) ->
            ReaderHtml.themeCss(p.first, p.second, p.third, night)
                .substringBefore("mark.__srch")
                .replace(p.first, "BG").replace(p.second, "TEXT").replace(p.third, "LINK")
        }
        assertEquals("三个主题的颜色规则骨架必须完全一致（夜间不得特殊覆盖）", 1, bases.distinct().size)
        assertTrue(bases[0].contains("html{background-color:BG !important;color:TEXT !important;}"))
        assertTrue(bases[0].contains("body{color:TEXT !important;}"))
        assertTrue(bases[0].contains("body a{color:LINK;}"))
    }

    @Test
    fun themeCss_usesBackgroundColorSoBookBackgroundImageSurvives() {
        // 0.4.50：background 简写会把 background-image 重置为 none，屏蔽书内背景图；
        // 必须用 background-color，只设颜色不动图片。
        val css = ReaderHtml.themeCss("#ffffff", "#222222", "#1a73e8", false)
        assertTrue("必须用 background-color 而非 background 简写",
            css.contains("background-color:#ffffff !important"))
        assertFalse("不得出现会重置 background-image 的 background 简写",
            Regex("html,body\\{background:#").containsMatchIn(css))
    }

    @Test
    fun themeCss_bodyStaysTransparentSoHtmlBackgroundImageShows() {
        // 0.4.51：body 若设不透明 background-color 会铺满画布盖住 html 的背景图。
        // 主题底色只设 html（回退），body 只设文字色、不设背景色，让书内背景图透出。
        val css = ReaderHtml.themeCss("#ffffff", "#222222", "#1a73e8", false)
        assertTrue("底色只在 html 上",
            css.contains("html{background-color:#ffffff !important"))
        assertFalse("body 不得设不透明底色（会盖住 html 背景图）",
            Regex("body\\{[^}]*background(-color)?:").containsMatchIn(css))
        assertTrue("body 仅继承文字色",
            css.contains("body{color:#222222 !important;}"))
    }

    @Test
    fun themeCss_keepsNightSearchHighlight() {
        val night = ReaderHtml.themeCss("#000000", "#cccccc", "#8ab4f8", true)
        val day = ReaderHtml.themeCss("#ffffff", "#222222", "#1a73e8", false)
        assertTrue(night.contains("mark.__srch{background:#6b5900 !important;color:#fff !important;}"))
        assertTrue(day.contains("mark.__srch{background:#ffd54f !important;color:#111 !important;}"))
    }

    // ————— 5. 表格内容搜索（0.4.37：BLOCK_PATTERN 纳入 td/th/caption）—————

    @Test
    fun blockPattern_scansBareTableCells() {
        // 表格直接挂在 body 下、无 div/p 包裹——旧版整段文字不在任何块内，完全漏搜
        val html = "<html><body><table><tr><th>門人</th><td>曹門第一</td>" +
            "<td><span>曹</span>門第二</td></tr></table></body></html>"
        val blocks = ReaderHtml.BLOCK_PATTERN.findAll(html).toList()
        val texts = blocks.map { ReaderHtml.extractVisibleText(it.groupValues[3]) }
        assertTrue("应扫描到 th 单元格", texts.any { it.contains("門人") })
        assertTrue("应扫描到纯文本 td 单元格", texts.any { it.contains("曹門第一") })
        assertTrue("应扫描到跨行内标签的 td 单元格", texts.any { it.contains("曹門第二") })
    }

    @Test
    fun blockPattern_tableCellHitsAreCounted() {
        val html = "<table><tr><td>甲曹門乙</td></tr><tr><td>丙曹門丁曹門戊</td></tr></table>"
        var total = 0
        for (m in ReaderHtml.BLOCK_PATTERN.findAll(html)) {
            val text = ReaderHtml.extractVisibleText(m.groupValues[3])
            total += ReaderHtml.plainRanges(text, "曹門").size
        }
        assertEquals("两个单元格共三处命中都不应漏掉", 3, total)
    }

    // ————— 6. 竖排检测（0.4.45：弹注横排/竖排分支）—————

    @Test
    fun isVerticalWriting_detectsInlineStyleBlock() {
        val html = "<html><head><style>body{writing-mode: vertical-rl;}</style></head><body>竖排</body></html>"
        assertTrue(ReaderHtml.isVerticalWriting(html))
    }

    @Test
    fun isVerticalWriting_detectsStyleAttributeAndOldNames() {
        assertTrue(ReaderHtml.isVerticalWriting("<p style=\"writing-mode:vertical-lr\">甲</p>"))
        assertTrue(ReaderHtml.isVerticalWriting("<style>body{writing-mode:tb-rl}</style>"))
    }

    @Test
    fun isVerticalWriting_detectsExternalCssAndRejectsHorizontal() {
        assertTrue(ReaderHtml.isVerticalWriting("<body>甲</body>", listOf("p{writing-mode: vertical-rl !important}")))
        assertFalse(ReaderHtml.isVerticalWriting("<style>body{writing-mode:horizontal-tb}</style><body>甲</body>"))
        assertFalse(ReaderHtml.isVerticalWriting("<body style=\"font-size:22px\">甲</body>"))
    }

    // ————— 7. 竖排重构（0.4.53，Hoshi-Reader 式 CSS 多列 + scrollTop 翻页）—————

    @Test
    fun verticalRefactor_usesHoshiScrollPaging() {
        // 竖排改由浏览器多列引擎精确切列：writing-mode:vertical-rl + column-width=页高 PS，
        // #__wrap 自身为滚动容器，翻页=scrollTop=page*PS。列边界落在 PS 整数倍，天然无半列。
        assertTrue("竖排须设 writing-mode:vertical-rl",
            BookActivity.VERTICAL_SCROLL_ACTIVE.contains("writing-mode','vertical-rl"))
        assertTrue("列宽须=页高 PS（浏览器精确切列，不靠行高众数猜列宽）",
            BookActivity.VERTICAL_SCROLL_COLUMN.contains("column-width',pS"))
        assertTrue("翻页须用 scrollTop=page*PS",
            BookActivity.VERTICAL_SCROLL_PAGING == "__r.page*__r.pS")
    }

    // ————— 8. 竖排边距/进度修复（0.4.54）—————

    @Test
    fun verticalMargin_usesNetWidth() {
        // 竖排左边距失效根因：wrap 全宽 w + 左右 margin 总宽超出视口，vertical-rl
        // 的 block 轴从右向左使溢出撑到左侧，左侧文字贴边。修复用净宽=视口-左右边距。
        assertTrue("wrap 须用净宽 w-mL-mR",
            BookActivity.VERTICAL_NET_WIDTH.contains("w-mL-mR"))
    }

    @Test
    fun verticalProgress_usesPageAnchor() {
        // 竖排多列下元素 rect.top 无法映射页码（同列带多元素 top 相同），元素锚点恒为 0，
        // 导致进度恢复永远回退到章节开头。修复：__anchorOrd 竖排返回 -1，
        // Kotlin 侧自动走 Anchor.Page/Frac 页码定位；横向不受影响。
        assertTrue("竖排 __anchorOrd 须返回 -1 走页码定位",
            BookActivity.VERTICAL_ANCHOR_INVALID.contains("竖排改用纯页码定位"))
    }

    // ————— 9. 封面 SVG 单击触发翻页/目录（0.4.56）—————

    @Test
    fun coverSvgTap_notInInteractiveRegex() {
        // 封面/插图是 <svg><image/></svg>，点击命中链含 SVG。旧版 __isInteractive 把 SVG
        // 一刀切判为交互元素 → __hitTest 返回 noop → Kotlin 消费点击，单机不翻页不弹目录。
        // 修复：交互标签正则须剔除 SVG，使单击落到 none 分支（左右翻页/中间目录）。
        val re = BookActivity.SVG_TAP_WHITELIST_REGEX
        assertFalse("交互标签正则不得再含 SVG（否则封面点击被消费）",
            Regex("(^|\\|)SVG(\\||$)").containsMatchIn(re))
        assertTrue("表单/媒体等其余交互元素仍须保留",
            re.contains("SELECT") && re.contains("AUDIO") && re.contains("CANVAS"))
        // 公式 SVG 外层 mjx-container 仍在集合内 → 单击公式仍不翻页（行为不变）。
        assertTrue("mjx-container 须保留，确保公式单击不误翻页",
            re.contains("MJX-CONTAINER"))
    }

    // ————— 10. 竖排弹注超宽右滑修复（0.4.57）—————

    @Test
    fun verticalFnSwipe_usesOffsetWidth() {
        // 竖排列从右到左堆，width:100% 时内容向左溢出；部分 Android WebView 对
        // vertical-rl 元素的 scrollWidth 只返回容器宽（不计左溢出），旧 clamp 用
        // scrollWidth 算得 max=0，注释超宽后完全无法向右滑。
        // 修复：CSS 改 right:0 + width:max-content（元素宽=内容真实宽），滑动范围用 offsetWidth。
        assertTrue("#__fnv 须 right:0 + width:max-content（自身宽度=内容真实宽、首列贴右）",
            BookActivity.VERTICAL_FN_SWIPE_CSS.contains("right:0") &&
            BookActivity.VERTICAL_FN_SWIPE_CSS.contains("width:max-content"))
        assertTrue("滑动范围须用 offsetWidth-host.clientWidth（不用 scrollWidth）",
            BookActivity.VERTICAL_FN_SWIPE_RANGE.contains("offsetWidth-host.clientWidth"))
        assertFalse("不得再用 scrollWidth 算范围",
            BookActivity.VERTICAL_FN_SWIPE_RANGE.contains("scrollWidth"))
    }

    @Test
    fun verticalFnSwipe_bindsAfterDomReady() {
        // 真正根因（0.4.58）：横滑脚本拼在 <head> 的 popupCss 内，同步执行时 <body> 的
        // #__fnhost/#__fnv 尚未解析，getElementById 返回 null → if(!host||!v)return 直接退出，
        // touch handler 从未绑定，横滑始终失效。0.4.57 的 offsetWidth 改动没触及这一层。
        // 修复：用 DOMContentLoaded 包住初始化，待 body 就绪后再取元素绑定。
        assertTrue("横滑初始化须在 DOMContentLoaded 后执行（否则 head 阶段取不到 #__fnhost）",
            BookActivity.VERTICAL_FN_SWIPE_DOM_READY.contains("DOMContentLoaded"))
    }

    @Test
    fun footnoteScript_noSyntaxErrorFromLongPressTail() {
        // 致命根因（0.4.59）：弹注 <script> 里 longpress 看图块原 catch(x){}}}}} 多一个 }，
        // 整段脚本抛 SyntaxError: missing ) after argument list → 全部 JS（横滑/长按/跳转）
        // 从未执行。这解释了为何 0.4.57(offsetWidth)、0.4.58(DOMContentLoaded) 都无效——
        // 脚本根本没运行。正确为 4 个 }：catch body + if(tsvg) + else-if + setTimeout cb。
        val tail = BookActivity.FN_SCRIPT_LONGPRESS_TAIL
        assertTrue("longpress 尾部须以 catch(x){}}}} 收尾（4 个 }，不多不少）",
            tail.startsWith("catch(x){}}}},500);"))
        // 精确计数：从 catch(x) 到 ,500) 之间的 } 必须正好 4 个
        val between = tail.substringAfter("catch(x)").substringBefore(",500)")
        assertEquals("catch body + if(tsvg) + else-if + setTimeout cb = 4 个 }", 4, between.count { it == '}' })
        assertTrue("setTimeout 须以 ,500) 收尾", tail.contains(",500);"))
        assertTrue("addEventListener 须以 },true) 收尾", tail.contains("},true);"))
    }

    // ————— 11. 0.5.0：选区菜单下移 + 图片宽度上限 —————

    @Test
    fun selectionMenu_mainShiftsDown_fnpUnchanged() {
        // 阅读主界面选区菜单无论落在选区上方还是下方都整体下移 20dp；弹注弹窗菜单不变。
        assertEquals("主界面选区菜单下移量须为 20dp", 20, BookActivity.SEL_MENU_OFFSET_DP)
    }

    @Test
    fun selectionMenu_belowSelection_extraShift() {
        // 菜单位于选区下方时，在 20dp 基础上再下移 10dp；上方与弹注弹窗不叠加。
        assertEquals("菜单位于选区下方时须额外下移 10dp", 10, BookActivity.SEL_MENU_BELOW_EXTRA_DP)
    }

    @Test
    fun imageMaxWidth_backTo95vw() {
        // 0.5.1：正文与弹注图片/SVG 宽度上限由 100vw 改回 95vw。
        assertTrue("图片宽度上限须为 95vw（非 100vw）",
            BookActivity.IMG_MAX_WIDTH_CSS == "max-width:95vw")
    }

    @Test
    fun imageFallback_isLowSpecificityWhere() {
        // 0.5.2：正文图片尺寸为兜底——:where() 归零特异性，书内 CSS 优先；95vw / 100vh。
        val css = BookActivity.IMG_FALLBACK_CSS
        assertTrue("兜底规则须用 :where() 归零特异性", css.startsWith(":where(img,svg)"))
        assertTrue("兜底须含 max-width:95vw", css.contains("max-width:95vw"))
        assertTrue("兜底须含 max-height:100vh", css.contains("max-height:100vh"))
        assertFalse("兜底不得用 body img 抬高特异性", css.contains("body img"))
    }

    @Test
    fun verticalSelectionFreeze_usesHoshiPreventionCss() {
        // 0.5.3 终版：Hoshi 式预防——#__wrap overflow:visible（失去滚动框）+ 内联 top:-真实scrollTop。
        // visible 曾导致空白，根因是位移量用了 page*pS 而非真实 scrollTop（末页 clamp 偏差），
        // 修正位移量后 visible+top 视觉完全一致。真正生效靠内联样式，CSS 类仅作标记。
        val css = BookActivity.VERTICAL_SEL_FREEZE_CSS
        assertTrue("冻结须用 html 类", css.contains("html.${BookActivity.VERTICAL_SEL_FREEZE_CLASS}"))
        assertTrue("#__wrap 须 overflow:visible（失去滚动框，Blink autoscroll 无处可滚）",
            css.contains("#__wrap{overflow:visible !important"))
        assertTrue("不得给 html 加 overflow:clip（影响 WebView 视口）",
            !css.contains("selection{overflow:clip"))
        assertTrue("位移须用内联 top（数值，取真实 scrollTop），不用 CSS 变量/transform",
            BookActivity.VERTICAL_SEL_FREEZE_INLINE_TOP.contains("setProperty('top'") &&
                BookActivity.VERTICAL_SEL_FREEZE_INLINE_TOP.contains("(-real)"))
        assertTrue("类名须为 onlyread-paged-selection",
            BookActivity.VERTICAL_SEL_FREEZE_CLASS == "onlyread-paged-selection")
    }

    @Test
    fun verticalSelectionFreeze_clipsBleedFromAdjacentColumns() {
        // 0.5.3：overflow:visible 让 wrap 失去裁剪，相邻列内容会溢出到上下 margin 区。
        // 冻结激活时须在父级 body 收紧 clip-path:inset(上边距 0 下边距 0)，取消时移除。
        val srcFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/reader/BookActivity.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/reader/BookActivity.kt")
        ).firstOrNull { it.exists() }
        assertNotNull("须能定位 BookActivity 源码", srcFile)
        val src = srcFile!!.readText()
        assertTrue("冻结激活时须给 body 设 clip-path 裁剪（0.6.0 横竖统一，用 clip 变量）",
            src.contains("bd.style.setProperty('clip-path',clip,'important')"))
        assertTrue("竖排裁剪值须用上下边距 V/Bx（只裁上下不裁左右）",
            src.contains("(__r.V||0)+'px 0px '+(__r.Bx||0)+'px 0px)"))
        assertTrue("横排裁剪值须用左右边距 M/(G-M)（只裁左右不裁上下）",
            src.contains("'inset(0px '+Math.max(0,(__r.G||0)-__r.M)+'px 0px '+__r.M+'px)'"))
        assertTrue("取消选区时须移除 body clip-path",
            src.contains("document.body.style.removeProperty('clip-path')"))
    }

    @Test
    fun verticalSelectionFreeze_drivenBySelectionEdge() {
        // selectionchange 边沿驱动：拖把手期间 hasSelection 恒 true，不重复切换。
        assertTrue("须监听 selectionchange 边沿",
            BookActivity.VERTICAL_SEL_FREEZE_EDGE.contains("selectionchange"))
        assertTrue("须在激活时加冻结类",
            BookActivity.VERTICAL_SEL_FREEZE_ACTIVE.contains(BookActivity.VERTICAL_SEL_FREEZE_CLASS))
    }

    // ————— 12. 0.5.1：外部目录补缺失字体 + 竖排选区防跳回 —————

    @Test
    fun externalFont_onlyFontExtensionsAllowed() {
        assertTrue(ExternalFontResolver.isFontEntry("OEBPS/fonts/foo.ttf"))
        assertTrue(ExternalFontResolver.isFontEntry("styles/m.woff2"))
        assertTrue(ExternalFontResolver.isFontEntry("x.OTF"))
        assertFalse("非字体扩展名不得从外部目录映射",
            ExternalFontResolver.isFontEntry("images/cover.jpg"))
        assertFalse("无扩展名不得映射", ExternalFontResolver.isFontEntry("noext"))
    }

    @Test
    fun externalFont_resolvesByBaseNameAndExtensionFallback() {
        val dir = kotlin.io.path.createTempDirectory("onlyread_font").toFile()
        try {
            File(dir, "MyFont.ttf").writeText("x")
            // 精确同名（忽略大小写）
            assertNotNull(ExternalFontResolver.resolve(dir, "OEBPS/fonts/myfont.TTF"))
            // 同基名、书内写 woff2、目录只有 ttf
            assertNotNull(ExternalFontResolver.resolve(dir, "fonts/MyFont.woff2"))
            // 基名不同不命中
            assertNull(ExternalFontResolver.resolve(dir, "fonts/Other.ttf"))
            // 非字体路径即使目录有同名也不映射
            assertNull(ExternalFontResolver.resolve(dir, "images/MyFont.jpg"))
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun externalFont_noPathTraversal() {
        val dir = kotlin.io.path.createTempDirectory("onlyread_font").toFile()
        try {
            File(dir, "font.ttf").writeText("x")
            // basename 只取最后一段，../ 不得越出目录
            assertNotNull(ExternalFontResolver.resolve(dir, "../../fonts/font.ttf"))
            // 目录外文件不会被找到
            assertNull(ExternalFontResolver.resolve(dir, "../secret/other.ttf"))
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun verticalSelectionFreeze_isInstalled() {
        // 0.5.3：Hoshi 冻结脚本须随 INIT_JS 注入（拦截通道字体兜底同理）。
        assertTrue("字体兜底须经 ExternalFontResolver 判定",
            BookActivity.EXTERNAL_FONT_FALLBACK.contains("ExternalFontResolver"))
        assertTrue("冻结机制须存在且不再安装旧 scroll 守护",
            BookActivity.VERTICAL_SEL_FREEZE_CLASS.isNotBlank() &&
                !BookActivity.VERTICAL_SEL_FREEZE_CSS.contains("__selScrollGuard"))
        assertTrue("选区期间须有根滚动守护（不碰 wrap）",
            BookActivity.VERTICAL_SEL_ROOT_GUARD.contains("__selRootGuard"))
    }

    @Test
    fun verticalSelectionFreeze_usesRealScrollTopAsAnchor() {
        // 0.5.3 终版：位移量取冻结瞬间【真实 scrollTop】（Hoshi getPagePosition 核心），
        // 不用 page*pS 推算——后者与真实滚动位置有偏差会导致整页偏移/空白。
        val srcFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/reader/BookActivity.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/reader/BookActivity.kt")
        ).firstOrNull { it.exists() }
        assertNotNull("须能定位 BookActivity 源码", srcFile)
        val src = srcFile!!.readText()
        // 0.6.0：横竖统一——位移量读当前轴的真实 scroll（横 scrollLeft / 竖 scrollTop）
        assertTrue("位移量须读当前轴真实 scroll（横 scrollLeft / 竖 scrollTop）",
            src.contains("var real=vert?(el.scrollTop||0):(el.scrollLeft||0);"))
        assertTrue("冻结位置须存真实值而非 page*pageSize",
            src.contains("this.pos=real;"))
        assertTrue("测量重排冻结期须整段跳过（避免破坏 top 补偿）",
            src.contains("if(window.__selFreeze&&window.__selFreeze.active)return;"))
    }

    @Test
    fun wrapContainer_isCustomTagNotDiv() {
        // 0.5.4：分页容器必须用自定义标签而非裸 div，否则书内 `div p` 后代选择器
        // 会误命中全文 p，覆盖 body 的 font-family 继承（这本书的仿宋覆盖宋体问题）。
        val tag = BookActivity.WRAP_TAG
        assertTrue("容器标签不得是 div", tag.lowercase() != "div")
        assertTrue("自定义标签须含连字符（合法的 custom element）", tag.contains('-'))
        assertTrue("标签名须为 onlyread-body", tag == "onlyread-body")

        val srcFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/reader/BookActivity.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/reader/BookActivity.kt")
        ).firstOrNull { it.exists() }
        assertNotNull("须能定位 BookActivity 源码", srcFile)
        val src = srcFile!!.readText()
        assertTrue("createElement 须用自定义标签而非 div",
            src.contains("document.createElement('$tag')"))
        assertTrue("自定义标签默认 inline，注入 CSS 必须显式 display:block",
            src.contains("display:block !important;width:\${colW}px"))
    }

    // ————— 8. 0.6.0 统一分页引擎 + 防闪烁 + 存储权限兼容 —————
    @Test
    fun unifiedPagination_bothAxesUseScrollContext() {
        // 横排从 transform 改为 scrollLeft，与竖排 scrollTop 统一为一套 scroll 坐标系。
        val srcFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/reader/BookActivity.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/reader/BookActivity.kt")
        ).firstOrNull { it.exists() }
        assertNotNull("须能定位 BookActivity 源码", srcFile)
        val src = srcFile!!.readText()
        assertTrue("翻页须按轴写 scroll（横 scrollLeft / 竖 scrollTop）",
            src.contains(BookActivity.UNIFIED_SCROLL_AXIS))
        assertTrue("内容坐标换算须横竖同式（r.left - wrapLeft + scrollLeft）",
            src.contains(BookActivity.UNIFIED_PAGE_X))
        assertTrue("页码换算须统一为 floor(x/pageSize)",
            src.contains(BookActivity.UNIFIED_X_TO_PAGE))
        assertTrue("不得残留横排 transform 翻页",
            !src.contains("translateX('+(-__r.page"))
        assertTrue("总页数须横竖同式（scrollSize - pageSize）",
            src.contains("Math.floor(Math.max(0,size-__r.pageSize)/__r.pageSize)+1"))
    }

    @Test
    fun unifiedSelectionFreeze_hasCssVariablesForBothAxes() {
        // 0.6.0：位移量以 CSS 变量记录（横 x / 竖 y），wrap 内联位移按轴写 left/top。
        assertTrue("横排位移变量须存在", BookActivity.VERTICAL_SEL_FREEZE_VAR_X == "--onlyread-sel-x")
        assertTrue("竖排位移变量须存在", BookActivity.VERTICAL_SEL_FREEZE_VAR_Y == "--onlyread-sel-y")
        val srcFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/reader/BookActivity.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/reader/BookActivity.kt")
        ).firstOrNull { it.exists() }
        val src = srcFile!!.readText()
        assertTrue("横排冻结须写内联 left", src.contains(BookActivity.VERTICAL_SEL_FREEZE_INLINE_LEFT))
        assertTrue("竖排冻结须写内联 top", src.contains(BookActivity.VERTICAL_SEL_FREEZE_INLINE_TOP))
        assertTrue("冻结须设置 CSS 变量", src.contains("--onlyread-sel-x',(vert?0:-real)"))
    }

    @Test
    fun documentPreparation_preventsLayoutFlash() {
        // 0.6.1：document-start 以 visibility:hidden 隐藏 root（可测量、字体加载、不可见），
        // 隐藏态完成定位+收敛后才 resume，带看门狗兜底。
        assertTrue("防闪烁脚本须在 INIT_JS 之前注入",
            BookActivity.DOC_PREP_JS.contains("__onlyreadPrep"))
        assertTrue("隐藏 root 须用 visibility:hidden !important（保持可测量）",
            BookActivity.DOC_PREP_JS.contains(BookActivity.DOC_PREP_HIDE))
        assertTrue("不得用 display:none（隐藏态无法测量，字体不加载）",
            !BookActivity.DOC_PREP_JS.contains("'display','none'"))
        assertTrue("须暴露 resume 接口",
            BookActivity.DOC_PREP_JS.contains("resume:function"))
        assertTrue("须暴露 isHidden 供时序判定",
            BookActivity.DOC_PREP_JS.contains("isHidden:function"))
        // 0.6.2：隐藏期加载动画
        assertTrue("须注入加载覆盖层",
            BookActivity.DOC_PREP_JS.contains(BookActivity.LOADING_OVERLAY_ID))
        assertTrue("覆盖层须显式 visibility:visible 才能在 hidden root 下显示",
            BookActivity.DOC_PREP_JS.contains("visibility:visible !important"))
        assertTrue("须有旋转关键帧",
            BookActivity.DOC_PREP_JS.contains(BookActivity.LOADING_SPIN_KEYFRAMES))
        assertTrue("spinner 颜色须用 currentColor 自适应主题",
            BookActivity.DOC_PREP_JS.contains("border:3px solid currentColor"))
        assertTrue("resume 须先撤动画再恢复正文",
            BookActivity.DOC_PREP_JS.indexOf("hideLoading()") <
                BookActivity.DOC_PREP_JS.indexOf("root.style.removeProperty('visibility')"))
        val srcFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/reader/BookActivity.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/reader/BookActivity.kt")
        ).firstOrNull { it.exists() }
        val src = srcFile!!.readText()
        assertTrue("__initReader 须等字体就绪后 begin",
            src.contains("document.fonts.ready.then(begin)"))
        assertTrue("须有防白屏看门狗",
            src.contains("setTimeout(begin,${BookActivity.DOC_PREP_GUARD_MS})"))
        // 0.6.1 核心：先定位+收敛，最后才 resume，用户第一帧即最终页码
        assertTrue("须在隐藏态先做首次定位",
            src.contains("__initReaderImpl(W,G,Mx,anchor,Vx,Bx);"))
        assertTrue("隐藏态须反复 __recompute 收敛直到页码稳定",
            src.contains("__recompute();") && src.contains("if(t===last)stable++;"))
        assertTrue("resume 须在收敛循环内、页码稳定之后调用",
            src.contains("if(stable>=1||tries>=6)") &&
                src.contains("window.__onlyreadPrep&&window.__onlyreadPrep.resume();"))
    }

    @Test
    fun storagePermission_hasCompatLayer() {
        // 0.6.0：minSdk 26——API>=30 走 MANAGE_EXTERNAL_STORAGE，否则走传统运行时权限。
        val srcFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/util/StoragePermission.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/util/StoragePermission.kt")
        ).firstOrNull { it.exists() }
        assertNotNull("须能定位 StoragePermission 源码", srcFile)
        val sp = srcFile!!.readText()
        assertTrue("兼容层须按 API 30 分流", sp.contains("Build.VERSION.SDK_INT >= 30"))
        assertTrue("高版本须用 isExternalStorageManager", sp.contains("Environment.isExternalStorageManager()"))
        assertTrue("低版本须申请 READ_EXTERNAL_STORAGE", sp.contains("Manifest.permission.READ_EXTERNAL_STORAGE"))
        assertTrue("低版本须申请 WRITE_EXTERNAL_STORAGE", sp.contains("Manifest.permission.WRITE_EXTERNAL_STORAGE"))
        assertTrue("请求入口须统一", sp.contains("fun request("))

        // 上层 hasStoragePermission 接口不变，委托给兼容层
        val mainFile = listOf(
            java.io.File("src/main/java/com/onlyread/app/MainActivity.kt"),
            java.io.File("app/src/main/java/com/onlyread/app/MainActivity.kt")
        ).firstOrNull { it.exists() }
        val main = mainFile!!.readText()
        assertTrue("hasStoragePermission 须保留并委托兼容层",
            main.contains("private fun hasStoragePermission(): Boolean = StoragePermission.isGranted(this)"))
    }

    @Test
    fun minSdk_isAndroid8() {
        // 0.6.0：最低支持 Android 8.0（API 26）。
        val gradle = listOf(
            java.io.File("app/build.gradle.kts"),
            java.io.File("build.gradle.kts")
        ).firstOrNull { it.exists() }
        assertNotNull("须能定位 build.gradle.kts", gradle)
        assertTrue("minSdk 须降到 26", gradle!!.readText().contains("minSdk = 26"))
    }
}
