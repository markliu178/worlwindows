package worlwindow.app.parser.mdx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 音标结构提取与“只有关联引用”词条的识别（卡片解析规则）。 */
class MdxArticleParserTest {

    // ------------------------------------------------------------------ 音标

    @Test
    fun `文字标签提取英式与美式音标`() {
        val entry = parse(
            html = """
                <div class="phonetic">英 [ˈæpəl] 美 [ˈæpəl]</div>
                <div class="definition">苹果</div>
            """.trimIndent(),
        )

        assertEquals("ˈæpəl", entry.phoneticUk)
        assertEquals("ˈæpəl", entry.phoneticUs)
        assertEquals(listOf("苹果"), entry.definitions)
        assertTrue(entry.definitions.none { it.contains("ˈæpəl") })
    }

    @Test
    fun `无标签双音标按先英后美提取`() {
        val entry = parse(
            html = """
                <span class="phon">/ɡrəʊn/</span><span class="phon">/ɡroʊn/</span>
                <div class="definition">呻吟</div>
            """.trimIndent(),
        )

        assertEquals("ɡrəʊn", entry.phoneticUk)
        assertEquals("ɡroʊn", entry.phoneticUs)
    }

    @Test
    fun `口音 class 区分音标`() {
        val entry = parse(
            html = """
                <span class="phon uk">/ɡrəʊn/</span><span class="phon us">/ɡroʊn/</span>
                <div class="definition">呻吟</div>
            """.trimIndent(),
        )

        assertEquals("ɡrəʊn", entry.phoneticUk)
        assertEquals("ɡroʊn", entry.phoneticUs)
    }

    @Test
    fun `缺失英式时从结构补齐`() {
        val entry = parse(
            html = """
                <span class="phon">/ɡrəʊn/</span><span class="phon">美 /ɡroʊn/</span>
                <div class="definition">呻吟</div>
            """.trimIndent(),
        )

        assertEquals("ɡrəʊn", entry.phoneticUk)
        assertEquals("ɡroʊn", entry.phoneticUs)
    }

    @Test
    fun `只有单个无标签音标时不强行归类`() {
        val entry = parse(
            html = """
                <span class="phon">/ɡrəʊn/</span>
                <div class="definition">呻吟</div>
            """.trimIndent(),
        )

        assertNull(entry.phoneticUk)
        assertNull(entry.phoneticUs)
    }

    @Test
    fun `uk 与 us 元素分别包裹音标`() {
        val entry = parse(
            html = """
                <span class="uk">/ɡrəʊn/</span><span class="us">/ɡroʊn/</span>
                <div class="definition">呻吟</div>
            """.trimIndent(),
        )

        assertEquals("ɡrəʊn", entry.phoneticUk)
        assertEquals("ɡroʊn", entry.phoneticUs)
    }

    @Test
    fun `共享音标在口音标记较远时仍归入两侧`() {
        val html = buildString {
            append("""<span class="uk">uk</span>""")
            append("x".repeat(600))
            append("""<span class="us">us</span>""")
            append("""<span class="pron">/<span class="ipa">ˈdæm.ɪ.dʒɪŋ</span>/</span>""")
            append("""<div class="definition">有害的</div>""")
        }

        val entry = parse(html)

        assertEquals("ˈdæm.ɪ.dʒɪŋ", entry.phoneticUk)
        assertEquals("ˈdæm.ɪ.dʒɪŋ", entry.phoneticUs)
    }

    @Test
    fun `英文例句与中文翻译混合行拆为英文例句`() {
        val entry = parse(
            html = """
                <div class="definition">使对抗，使对立</div>
                <div class="definition">It's a very delicate situation and I've no wish to antagonize him. 这是一种很棘手的局面，而我无意使他和我反目成仇。</div>
            """.trimIndent(),
        )

        assertEquals(listOf("使对抗，使对立"), entry.definitions)
        assertTrue(
            entry.examples.any {
                it == "It's a very delicate situation and I've no wish to antagonize him."
            },
        )
        assertTrue(entry.examples.none { it.contains("棘手") })
    }

    @Test
    fun `共享书写音标同时归入英式与美式`() {
        val html = """
            <link href="CECSD_01.03.12.css" rel="stylesheet" type="text/css"/><script src="CECSD_01.03.12.js" type="text/javascript"/></script><div class="entry-body"><div class="di english-chinese-simplified entry-body__el entry-body__el--smalltop clrd js-share-holder" itemprop="text"><div class="di-head normal-entry"><h2 class="di-title cdo-section-title-hw">damaging</h2><span class="di-info"><span class="posgram ico-bg"><span title="A word that describes a noun or pronoun." class="pos">adjective</span></span> <span class="uk"><span class="region">uk</span> <a title="damaging: listen to British English pronunciation" href="sound://uk_pron/epd31619.mp3" class="uk_pron"><img src="uk_pron.png"></a></span> <span class="us"><span class="region">us</span> <a title="damaging: listen to American pronunciation" href="sound://us_pron/uscld2s036.mp3" class="us_pron"><img src="us_pron.png"></a></span> <span title="Written pronunciation" class="pron">/<span class="ipa">ˈdæm.ɪ.dʒɪŋ</span>/</span></span> </div><div class="di-body normal-entry-body"><div class="pos-body"><div class="sense-block"><span class="sense-body"><div class="def-block pad-indent" data-wordlist-entryId="damaging" data-wordlist-senseId="damaging-1-1"><p class="def-head semi-flush"><span class="def-info"><span class="freq">›</span></span> <b class="def"><span class="x-h">causing harm</span> </b></p><span class="def-body"><span class="trans" lang="zh-Hant">有害的，产生危害的</span> <div class="examp emphasized"> <span title="Example" class="eg">Many <span class="x-h">chemicals</span> have a damaging <span class="b"><span class="x-h">effect</span></span> on the <span class="x-h">environment</span>.</span> <span class="trans" lang="zh-Hant">许多化工产品都对环境有害。</span> </div><div class="examp emphasized"> <span title="Example" class="eg">These are very damaging <span class="x-h">allegations</span>.</span> <span class="trans" lang="zh-Hant">这些指控极具负面影响。</span> </div></span> </div></span> </div></div></div></div></div>
        """.trimIndent()

        val entry = parse(html)

        // 一个书写音标 + uk/us 两套发音音频：两侧显示同一音标。
        assertEquals("ˈdæm.ɪ.dʒɪŋ", entry.phoneticUk)
        assertEquals("ˈdæm.ɪ.dʒɪŋ", entry.phoneticUs)
        assertTrue(entry.definitions.any { it.contains("有害的") })
        // examp 例句块被剥离，例句的中文翻译不再混进释义。
        assertTrue(entry.definitions.none { it.contains("许多化工产品") || it.contains("这些指控") })
        assertTrue(entry.examples.any { it.contains("Many chemicals") })
        // 例句中文翻译不保留。
        assertTrue(entry.examples.none { it.contains("许多化工产品") })
        assertTrue(entry.partOfSpeech.orEmpty().contains("adjective"))
    }

    @Test
    fun `分层释义合并为主解释与次级解释`() {
        val entry = parse(
            html = """
                <div class="def-block">
                  <p class="def-head"><span class="trans">缓慢流动</span></p>
                  <span class="def-body">
                    <span class="x">to (cause a liquid to) flow very slowly in small amounts</span>
                    <span class="trans">(使)滴下，(使)慢慢流淌</span>
                  </span>
                </div>
                <div class="def-block">
                  <p class="def-head"><span class="trans">从口中</span></p>
                  <span class="def-body"><span class="trans">(使)流口水，(使)垂涎</span></span>
                </div>
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                "缓慢流动[(使)滴下，(使)慢慢流淌]",
                "从口中[(使)流口水，(使)垂涎]",
            ),
            entry.definitions,
        )
    }

    @Test
    fun `释义清洗去掉词性语法与音标`() {
        val entry = parse(
            html = """
                <div class="def">verb [ I or T ] (FLOW SLOWLY)缓慢流动 uk us /'drɪb.l/</div>
                <div class="def">(使) 滴下，(使) 慢慢流淌</div>
            """.trimIndent(),
        )

        assertEquals(listOf("缓慢流动", "(使) 滴下，(使) 慢慢流淌"), entry.definitions)
    }

    // -------------------------------------------------------------- 关联引用

    @Test
    fun `@@@LINK 重定向目标`() {
        assertEquals("ironic", MdxArticleParser.redirectTarget("<div>@@@LINK=ironic</div>"))
    }

    @Test
    fun `分行 refer to 合并为关联目标`() {
        assertEquals(
            "ironic",
            MdxArticleParser.referenceTarget("ironically", listOf("Refer to", "ironic"), ""),
        )
        // 头词与词性行不应阻断引用识别。
        assertEquals(
            "ironic",
            MdxArticleParser.referenceTarget(
                "ironically",
                listOf("Refer to", "ironic", "ironically", "adv."),
                "",
            ),
        )
    }

    @Test
    fun `refer to 关联目标`() {
        val target = MdxArticleParser.referenceTarget(
            word = "aimlessly",
            definitions = listOf("Refer to aimless"),
            html = """<div>Refer to <a href="entry://aimless">aimless</a></div>""",
        )

        assertEquals("aimless", target)
    }

    @Test
    fun `参见 关联目标`() {
        val target = MdxArticleParser.referenceTarget(
            word = "aimlessly",
            definitions = listOf("参见 aimless"),
            html = "",
        )

        assertEquals("aimless", target)
    }

    @Test
    fun `链接式关联目标`() {
        val target = MdxArticleParser.referenceTarget(
            word = "aimlessly",
            definitions = listOf("aimless"),
            html = """<a href="entry://aimless">aimless</a>""",
        )

        assertEquals("aimless", target)
    }

    @Test
    fun `链接目标做 URL 解码`() {
        val target = MdxArticleParser.referenceTarget(
            word = "x",
            definitions = emptyList(),
            html = """<a href="entry://ice%20cream">ice cream</a>""",
        )

        assertEquals("ice cream", target)
    }

    @Test
    fun `正常释义不视为关联`() {
        assertNull(
            MdxArticleParser.referenceTarget(
                word = "apple",
                definitions = listOf("苹果"),
                html = """<div class="definition">苹果</div>""",
            ),
        )
    }

    @Test
    fun `带实质释义的 see also 不跟随`() {
        assertNull(
            MdxArticleParser.referenceTarget(
                word = "big",
                definitions = listOf("大的", "See also large"),
                html = "",
            ),
        )
    }

    @Test
    fun `see 后接冠词不误判`() {
        assertNull(
            MdxArticleParser.referenceTarget(
                word = "light",
                definitions = listOf("see the light"),
                html = "",
            ),
        )
    }

    @Test
    fun `自引用不跟随`() {
        assertNull(
            MdxArticleParser.referenceTarget(
                word = "aimless",
                definitions = listOf("Refer to aimless"),
                html = "",
            ),
        )
    }

    private fun parse(html: String) = MdxArticleParser.parse(
        word = "test",
        rawHtml = html,
        articleOffset = 0,
        articleLength = html.length,
    )
}
