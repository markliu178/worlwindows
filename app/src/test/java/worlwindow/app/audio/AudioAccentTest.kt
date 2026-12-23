package worlwindow.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import worlwindow.app.data.settings.Accent

/** 口音标记识别与“英音优先”候选（只影响 TTS / OALDPE 例句命名）。 */
class AudioAccentTest {

    @Test
    fun `OALDPE 例句标记识别英式与美式`() {
        val british = AudioAccent.prefer("_go__uss_1.mp3", Accent.BRITISH)
        assertEquals("_go__gbs_1.mp3", british.first())
        // 美音仍作为回退保留。
        assertEquals(true, "_go__uss_1.mp3" in british)

        val american = AudioAccent.prefer("_go__uss_1.mp3", Accent.AMERICAN)
        assertEquals("_go__uss_1.mp3", american.first())
        assertEquals(true, "_go__gbs_1.mp3" in american)
    }

    @Test
    fun `预生成 TTS 按目标口音排序`() {
        val hash = "74b95ad0096f4a608f82bef2fbc34799a91e2d8eae9a8c52c2e5a561eb857acd"
        assertEquals(
            listOf("${hash}_uk.mp3", "${hash}_us.mp3"),
            AudioAccent.prefer("${hash}_us.mp3", Accent.BRITISH),
        )
        assertEquals(
            listOf("${hash}_us.mp3", "${hash}_uk.mp3"),
            AudioAccent.prefer("${hash}_us.mp3", Accent.AMERICAN),
        )
    }

    @Test
    fun `真人录音词典保持原样`() {
        val name = "exa/bre/5/ldoce5_exa001418.mp3"
        assertEquals(listOf(name), AudioAccent.prefer(name, Accent.BRITISH))
        assertEquals(listOf(name), AudioAccent.prefer(name, Accent.AMERICAN))
    }
}
