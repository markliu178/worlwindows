package worlwindow.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import worlwindow.app.data.settings.Accent

class AudioAccentTest {

    @Test
    fun `目录中的口音标记也参与识别`() {
        assertTrue(AudioAccent.matches("uk_pron/ukphone028.mp3", Accent.BRITISH))
        assertTrue(AudioAccent.matches("us_pron/usphone028.mp3", Accent.AMERICAN))
        assertFalse(AudioAccent.matches("us_pron/usphone028.mp3", Accent.BRITISH))
        assertFalse(AudioAccent.hasClassified("sound/photographic.mp3"))
        // 单词本身是标记词时不能误判（文件名首个词是单词）。
        assertFalse(AudioAccent.hasClassified("us.mp3"))
        assertFalse(AudioAccent.hasClassified("br.mp3"))
    }

    @Test
    fun `文件名中的口音后缀参与识别`() {
        assertTrue(AudioAccent.matches("apple_us.mp3", Accent.AMERICAN))
        assertTrue(AudioAccent.matches("sound/apple_uk.mp3", Accent.BRITISH))
        assertFalse(AudioAccent.matches("apple_uk.mp3", Accent.AMERICAN))
    }

    @Test
    fun `全局发音先头词后跳转目标词`() {
        assertEquals(
            listOf("ironically", "ironic"),
            AudioAccent.globalWordCandidates("ironically", "ironic"),
        )
        assertEquals(
            listOf("ironically"),
            AudioAccent.globalWordCandidates("ironically", "Ironically"),
        )
        assertEquals(
            listOf("ironic"),
            AudioAccent.globalWordCandidates(" ", "ironic"),
        )
    }

    @Test
    fun `目标口音优先其次无标记最后另一口音`() {
        val refs = listOf("a_us.mp3", "a.mp3", "a_uk.mp3")
        assertEquals(
            listOf("a_uk.mp3", "a.mp3", "a_us.mp3"),
            AudioAccent.order(refs, Accent.BRITISH),
        )
        assertEquals(
            listOf("a_us.mp3", "a.mp3", "a_uk.mp3"),
            AudioAccent.order(refs, Accent.AMERICAN),
        )
    }
}
