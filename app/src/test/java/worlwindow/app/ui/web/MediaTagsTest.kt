package worlwindow.app.ui.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTagsTest {

    @Test
    fun `audio 回退内容中的图片改回 sound 链接`() {
        val html = """<audio src="audio/x.mp3"><img src="x.png"></audio>"""
        assertEquals(
            """<a href="sound://audio/x.mp3"><img src="x.png"></a>""",
            rewriteMediaTags(html),
        )
    }

    @Test
    fun `audio 没有回退图片时补内联喇叭`() {
        val result = rewriteMediaTags("""<audio src="a.mp3">listen</audio>""")
        assertTrue(result, result.startsWith("""<a href="sound://a.mp3">listen<span"""))
        assertTrue(result.contains("ww-speaker-fallback"))
        assertFalse(result.contains("<audio"))
    }

    @Test
    fun `已带协议的音频源保持原样`() {
        val html = """<audio src="https://example.com/a.mp3"><img src="x.png"></audio>"""
        assertEquals(html, rewriteMediaTags(html))
    }

    @Test
    fun `sound 协议音频源不重复加前缀`() {
        assertEquals(
            """<a href="sound://a.mp3"><img src="x.png"></a>""",
            rewriteMediaTags("""<audio src="sound://a.mp3"><img src="x.png"></audio>"""),
        )
    }

    @Test
    fun `video 补 controls 且不重复添加`() {
        assertEquals("""<video src="v.mp4" controls>""", rewriteMediaTags("""<video src="v.mp4">"""))
        assertEquals(
            """<video src="v.mp4" controls>""",
            rewriteMediaTags("""<video src="v.mp4" controls>"""),
        )
    }

    @Test
    fun `普通 HTML 不受影响`() {
        val html = """<div class="entry"><b>word</b></div>"""
        assertEquals(html, rewriteMediaTags(html))
    }

    @Test
    fun `onerror 只写短函数调用，不内嵌标记`() {
        val result = rewriteMediaTags("""<a href="sound://x"><img src="img/spkr_r.png"></a>""")
        assertTrue(result.contains("onerror=\"window.__wwSpeakerError"))
        assertFalse(result.contains("<svg"))
    }

    @Test
    fun `普通图片与已有 onerror 的图片不改动`() {
        assertEquals("""<img src="logo.png">""", rewriteMediaTags("""<img src="logo.png">"""))
        val existing = """<img src="spkr.png" onerror="custom()">"""
        assertEquals(existing, rewriteMediaTags(existing))
    }

    @Test
    fun `发音链接只产生一个图标，不残留半截标签`() {
        val html = """<a href="sound://hwd/bre/1/ld41recapitulate.mp3"><img src="img/spkr_r.png"></a>"""
        val result = prepareSpeakerIcons(html)
        assertEquals(1, Regex("ww-speaker-fallback").findAll(result).count())
        assertTrue(result.contains("href=\"sound://hwd/bre/1/ld41recapitulate.mp3\""))
        assertFalse(result.contains("<img"))
        assertFalse(result.contains("');\">"))
        assertTrue(result.contains("#0072cf"))
    }

    @Test
    fun `美式发音使用红色`() {
        val html = """<a href="sound://hwd/ame/c/recapitulate.mp3"><img src="img/spkr_b.png"></a>"""
        assertTrue(prepareSpeakerIcons(html).contains("#de002d"))
    }

    @Test
    fun `空发音链接补一个图标并抑制词典自带伪元素`() {
        val uk = prepareSpeakerIcons("""<a class="sound pron-uk" href="sound://x"></a>""")
        assertEquals(1, Regex("ww-speaker-fallback").findAll(uk).count())
        assertTrue(uk.contains("ww-speaker-filled"))
        assertTrue(uk.contains("#0072cf"))

        val us = prepareSpeakerIcons("""<a class="sound pron-us" href="sound://x"></a>""")
        assertEquals(1, Regex("ww-speaker-fallback").findAll(us).count())
        assertTrue(us.contains("#de002d"))
    }

    @Test
    fun `属性值里的尖括号不会截断标签`() {
        val html = """<a href="sound://x"><img src="img/spkr_r.png" title="a > b"></a>"""
        val result = prepareSpeakerIcons(html)
        assertEquals(1, Regex("ww-speaker-fallback").findAll(result).count())
        assertFalse(result.contains("b\">"))
        assertFalse(result.contains("<img"))
    }

    @Test
    fun `链接外普通图片不动`() {
        assertEquals("""<img src="logo.png">""", prepareSpeakerIcons("""<img src="logo.png">"""))
    }

    @Test
    fun `脚本内容不被改写`() {
        val html = """<script>var x = '<a href="sound://x"><img src="spkr.png"></a>';</script>"""
        assertEquals(html, prepareSpeakerIcons(html))
    }

    @Test
    fun `深色模式英式喇叭使用反色后的橙色`() {
        val html = """<a href="sound://hwd/bre/1/ld41recapitulate.mp3"><img src="img/spkr_r.png"></a>"""
        val result = prepareSpeakerIcons(html, darkMode = true)
        assertTrue(result.contains(UK_DARK_COLOR))
        assertFalse(result.contains(UK_COLOR))
    }

    @Test
    fun `深色模式美式喇叭使用反色后的青绿色`() {
        val html = """<a href="sound://hwd/ame/c/recapitulate.mp3"><img src="img/spkr_b.png"></a>"""
        val result = prepareSpeakerIcons(html, darkMode = true)
        assertTrue(result.contains(US_DARK_COLOR))
        assertFalse(result.contains(US_COLOR))
    }

    @Test
    fun `深色模式 audio 回退补橙色喇叭`() {
        val result = rewriteMediaTags("""<audio src="a.mp3">listen</audio>""", darkMode = true)
        assertTrue(result.contains(UK_DARK_COLOR))
    }
}
